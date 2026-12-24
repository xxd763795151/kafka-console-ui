package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.SendMessage;
import io.github.xxd763795151.kcu.beans.vo.MessageDetailVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.service.MessageService;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** 仅在显式提供的独占测试 Topic 分区 1 追加测试数据，要求至少两个分区，无其他写入者。 */
@EnabledIfEnvironmentVariable(named = "KCU_F_TOPIC", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:delivery_it")
class MessageDeliveryIT {
    @Autowired MessageService messages;
    @Autowired MessageConsole console;

    @Test
    void replayEditAndTombstonePreserveBytes() throws Exception {
        String topic = System.getenv("KCU_F_TOPIC");
        String bootstrap = System.getenv("KCU_PLAIN_BOOTSTRAP");
        var context = new ContextConfig();
        context.setBootstrapServer(bootstrap);
        context.setClusterInfoId(1L);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
        try (var producer = new KafkaProducer<>(Map.of("bootstrap.servers", bootstrap),
                new ByteArraySerializer(), new ByteArraySerializer())) {
            var binary = new ProducerRecord<>(topic, 1, new byte[]{-1, 0}, new byte[]{-2, 0, 1});
            binary.headers().add("dup", null).add("dup", new byte[]{-128, 0});
            long first = producer.send(binary).get(10, TimeUnit.SECONDS).offset();
            var request = new SendMessage();
            request.setTopic(topic);
            request.setPartition(1);
            request.setOffset(first);
            request.setBody("不能用这个字符串替换原始字节");
            assertEquals(ResponseData.SUCCESS_CODE, messages.resend(request).getCode());
            check(binary, first + 1);

            String body = " {\"id\":9007199254740993, \"备注\":\"原文🌱\"}\r\n";
            var headers = new RecordHeaders().add("dup", null).add("dup", new byte[0])
                    .add("dup", "null".getBytes(UTF_8)).add("中文", "值🌱".getBytes(UTF_8));
            var original = new ProducerRecord<>(topic, 1, " 键 ".getBytes(UTF_8), body.getBytes(UTF_8), headers);
            long offset = producer.send(original).get(10, TimeUnit.SECONDS).offset();
            var query = new QueryMessage();
            query.setTopic(topic);
            query.setPartition(1);
            query.setOffset(offset);
            query.setIncludeConsumers(false);
            var detail = (MessageDetailVO) messages.searchDetail(query).getData();
            assertTrue(detail.isTextEditable());
            assertEquals(body, detail.getValue());
            request.setSync(true);
            request.setNum(1);
            request.setKey((String) detail.getKey());
            request.setBody(((String) detail.getValue()).replace("原文", "编辑"));
            request.setHeaders(detail.getHeaders().stream().map(h -> {
                var header = new SendMessage.Header();
                header.setHeaderKey(h.getKey());
                header.setHeaderValue(h.getValue());
                return header;
            }).toList());
            send(request);
            check(new ProducerRecord<>(topic, 1, original.key(), body.replace("原文", "编辑").getBytes(UTF_8), headers),
                    offset + 1);

            request.setTombstone(true);
            request.setBody(null);
            send(request);
            check(new ProducerRecord<>(topic, 1, original.key(), null, headers), offset + 2);

            request.setTombstone(false);
            request.setHeaders(List.of(new SendMessage.Header()));
            request.setKey("");
            request.setBody("");
            send(request);
            check(new ProducerRecord<>(topic, 1, new byte[0], new byte[0]), offset + 3);
            request.setKey(null);
            request.setBody("null");
            send(request);
            check(new ProducerRecord<>(topic, 1, null, "null".getBytes(UTF_8)), offset + 4);
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    private void send(SendMessage request) {
        var result = messages.sendWithHeader(request);
        assertEquals(ResponseData.SUCCESS_CODE, result.getCode(), result.getMsg());
    }

    private void check(ProducerRecord<byte[], byte[]> expected, long offset) {
        var tp = new TopicPartition(expected.topic(), expected.partition());
        var actual = console.searchBy(Map.of(tp, offset)).get(tp);
        assertNotNull(actual);
        assertEquals(expected.topic(), actual.topic());
        assertEquals(expected.partition(), actual.partition());
        assertEquals(offset, actual.offset());
        assertArrayEquals(expected.key(), actual.key());
        assertArrayEquals(expected.value(), actual.value());
        assertArrayEquals(expected.headers().toArray(), actual.headers().toArray());
    }
}
