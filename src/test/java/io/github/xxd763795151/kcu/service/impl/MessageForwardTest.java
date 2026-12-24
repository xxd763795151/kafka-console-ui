package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.ForwardMessage;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.SendMessage;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.dto.ClusterInfoDTO;
import io.github.xxd763795151.kcu.beans.vo.ClusterInfoVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static io.github.xxd763795151.kcu.config.ContextConfigHolder.CONTEXT_CONFIG;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageForwardTest {
    @Mock private MessageConsole console;
    @Mock private ClusterInfoMapper clusters;
    @Mock private ClusterRoleRelationService roles;
    @InjectMocks private MessageServiceImpl service;

    private final TopicPartition tp = new TopicPartition("orders", 1);
    private final ConsumerRecord<byte[], byte[]> original =
            new ConsumerRecord<>(tp.topic(), tp.partition(), 5L, new byte[]{0, -1}, new byte[]{-2, 0});
    private final ForwardMessage request = new ForwardMessage();
    private final ClusterInfoDO target = new ClusterInfoDO();
    private final ContextConfig source = new ContextConfig();

    @BeforeEach
    void selectSource() {
        source.setClusterInfoId(11L);
        source.setClusterName("source");
        source.setBootstrapServer("source:9092");
        source.getProperties().setProperty("sasl.jaas.config", "source-secret");
        source.getProperties().setProperty("security.protocol", "SASL_PLAINTEXT");
        source.getProperties().setProperty("request.timeout.ms", "1500");
        CONTEXT_CONFIG.set(source);

        target.setId(12L);
        target.setClusterName("target");
        target.setAddress("target:9094");
        SendMessage message = new SendMessage();
        message.setTopic(tp.topic());
        message.setPartition(tp.partition());
        message.setOffset(original.offset());
        request.setMessage(message);
        request.setTargetClusterId(target.getId());
        original.headers().add("dup", null).add("dup", new byte[]{0, -1});
    }

    @AfterEach
    void clearSource() {
        CONTEXT_CONFIG.remove();
    }

    private void stubRead() {
        when(clusters.selectById(12L)).thenReturn(target);
        when(console.searchBy(Map.of(tp, 5L))).thenAnswer(call -> {
            assertSame(source, CONTEXT_CONFIG.get());
            return Map.of(tp, original);
        });
    }

    private void assertSourceRestored() {
        assertSame(source, CONTEXT_CONFIG.get());
        assertEquals(11L, source.getClusterInfoId());
        assertEquals("source", source.getClusterName());
        assertEquals("source:9092", source.getBootstrapServer());
        assertEquals(1500, source.getRequestTimeoutMs());
        assertEquals("source-secret", source.getProperties().getProperty("sasl.jaas.config"));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"  ", "null", "{}"})
    void emptyTargetSettingsNeverInheritSourceCredentials(String properties) {
        target.setProperties(properties);
        stubRead();
        when(console.sendSync(any())).thenAnswer(call -> {
            ContextConfig context = CONTEXT_CONFIG.get();
            assertNotSame(source, context);
            assertTrue(context.getProperties().isEmpty());
            assertEquals(ContextConfig.DEFAULT_REQUEST_TIMEOUT_MS, context.getRequestTimeoutMs());
            ProducerRecord<byte[], byte[]> sent = call.getArgument(0);
            assertEquals(tp.topic(), sent.topic());
            assertNull(sent.partition());
            return KafkaOperationResult.ok();
        });
        assertEquals(ResponseData.SUCCESS_CODE, service.forward(request).getCode());
        assertSourceRestored();
    }

    @Test
    void usesTargetAddressAndSettingsAndPreservesRawRecord() {
        var form = new ClusterInfoDTO();
        form.setProperties("""
                bootstrap.servers=other:9092
                bootstrap.controllers=controller:9093
                security.protocol=SASL_SSL
                sasl.jaas.config=target-secret-测试
                ssl.keystore.password=key-secret
                request.timeout.ms=3100
                """);
        target.setProperties(form.to().getProperties());
        request.setTargetTopic("copy");
        request.setSamePartition(true);
        stubRead();
        when(console.sendSync(any())).thenAnswer(call -> {
            ContextConfig context = CONTEXT_CONFIG.get();
            assertEquals(12L, context.getClusterInfoId());
            assertEquals("target", context.getClusterName());
            assertEquals(3100, context.getRequestTimeoutMs());
            var props = KafkaConsole.getProps();
            assertEquals("target:9094", props.getProperty("bootstrap.servers"));
            assertFalse(props.containsKey("bootstrap.controllers"));
            assertEquals("3100", props.getProperty("request.timeout.ms"));
            assertEquals("SASL_SSL", props.getProperty("security.protocol"));
            assertEquals("target-secret-测试", props.getProperty("sasl.jaas.config"));
            assertEquals("key-secret", props.getProperty("ssl.keystore.password"));
            ProducerRecord<byte[], byte[]> sent = call.getArgument(0);
            assertEquals("copy", sent.topic());
            assertEquals(1, sent.partition());
            assertArrayEquals(original.key(), sent.key());
            assertArrayEquals(original.value(), sent.value());
            assertArrayEquals(original.headers().toArray(), sent.headers().toArray());
            return KafkaOperationResult.ok();
        });

        assertEquals(ResponseData.SUCCESS_CODE, service.forward(request).getCode());
        var order = inOrder(roles, clusters, console);
        order.verify(roles).requireClusterAccess(11L);
        order.verify(roles).requireClusterAccess(12L);
        order.verify(clusters).selectById(12L);
        order.verify(console).searchBy(Map.of(tp, 5L));
        order.verify(console).sendSync(any());
        assertSourceRestored();
        for (Object value : new Object[]{form, target, ClusterInfoVO.from(target), ContextConfig.from(target)}) {
            assertFalse(value.toString().contains("secret"));
        }
    }

    @Test
    void missingTargetDoesNotReadSource() {
        assertEquals(ResponseData.FAILED_CODE, service.forward(request).getCode());
        verifyNoInteractions(console);
        assertSourceRestored();
    }

    @Test
    void missingSourceDoesNotSend() {
        when(clusters.selectById(12L)).thenReturn(target);
        when(console.searchBy(Map.of(tp, 5L))).thenReturn(Map.of());
        assertEquals(ResponseData.FAILED_CODE, service.forward(request).getCode());
        verify(console, never()).sendSync(any());
        assertSourceRestored();
    }

    @Test
    void restoresSourceOnBothFailedResultAndProducerException() {
        stubRead();
        when(console.sendSync(any())).thenReturn(new KafkaOperationResult(false, "private-error"))
                .thenThrow(new KafkaException("private-error"));
        ResponseData<?> failure = service.forward(request);
        assertEquals(ResponseData.FAILED_CODE, failure.getCode());
        assertFalse(failure.getMsg().contains("private-error"));
        assertSourceRestored();
        assertThrows(KafkaException.class, () -> service.forward(request));
        assertSourceRestored();
    }
}
