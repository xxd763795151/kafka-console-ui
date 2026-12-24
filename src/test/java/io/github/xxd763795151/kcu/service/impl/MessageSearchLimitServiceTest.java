package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.MessageFilter;
import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import io.github.xxd763795151.kcu.beans.MessageSearchResult;
import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import io.github.xxd763795151.kcu.beans.dto.QueryMessageDTO;
import io.github.xxd763795151.kcu.beans.dto.QuerySendStatisticsDTO;
import io.github.xxd763795151.kcu.beans.vo.QuerySendStatisticsVO;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import io.github.xxd763795151.kcu.beans.vo.ConsumerRecordVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.client.MessageConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Date;
import java.util.Set;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageSearchLimitServiceTest {

    @Mock private MessageConsole messageConsole;
    @Mock private ClusterRoleRelationService clusterRoles;
    @Mock private TopicConsole topicConsole;
    @InjectMocks private MessageServiceImpl service;

    @Test void statisticsFilterPartitionsAndRejectIncompleteBounds() {
        var request = new QuerySendStatisticsDTO();
        request.setTopic("orders");
        request.setStartTime(new Date(1000));
        request.setEndTime(new Date(2000));
        request.setPartition(Set.of(1));
        var first = new TopicPartition("orders", 0);
        var other = new TopicPartition("orders", 1);
        when(topicConsole.getOffsetForTimestamp("orders", 1000))
                .thenReturn(Map.of(first, 2L, other, 3L), Map.of(first, 2L));
        when(topicConsole.getOffsetForTimestamp("orders", 2000)).thenReturn(Map.of(first, 10L, other, 5L));
        var result = assertInstanceOf(QuerySendStatisticsVO.class, service.sendStatisticsByTime(request).getData());
        assertEquals(Map.of(1, 2L), result.getDetail());
        assertEquals(2L, result.getTotal());
        assertEquals(ResponseData.FAILED_CODE, service.sendStatisticsByTime(request).getCode());
    }

    @BeforeEach
    void setUp() {
        ContextConfig context = new ContextConfig();
        context.setClusterInfoId(1L);
        context.setBootstrapServer("127.0.0.1:9092");
        context.setRequestTimeoutMs(5000);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach
    void tearDown() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test
    @SuppressWarnings("unchecked")
    void clampsOversizedFilterNumberAndPreservesShorterOrCappedTimeout() {
        MessageSearchResult searchResult = new MessageSearchResult();
        ConsumerRecordVO row = new ConsumerRecordVO();
        row.setTopic("orders");
        row.setPartition(0);
        row.setOffset(1L);
        row.setTimestamp(1500L);
        searchResult.setRecords(List.of(row));
        searchResult.setSearchNum(100_000);
        searchResult.setResultBytes(128L);
        searchResult.addTruncationReason(MessageSearchResult.REASON_SCAN_LIMIT);

        when(messageConsole.searchBy(anyCollection(), eq(1000L), eq(2000L), any(MessageSearchLimits.class), any(MessageFilter.class)))
                .thenReturn(searchResult);

        // 1. 超大传参 + 超长连接超时（30s -> 截断至 15s）
        ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().setProperty("request.timeout.ms", "30000");
        QueryMessage oversized = query(0, 1000L, 2000L, 9_999_999);
        ResponseData response = service.searchByTime(oversized);

        ArgumentCaptor<MessageSearchLimits> captor = ArgumentCaptor.forClass(MessageSearchLimits.class);
        verify(messageConsole).searchBy(anyCollection(), eq(1000L), eq(2000L), captor.capture(), any(MessageFilter.class));
        MessageSearchLimits applied = captor.getValue();
        assertEquals(MessageSearchLimits.MAX_SCAN_LIMIT, applied.scanLimit());
        assertEquals(MessageSearchLimits.MAX_RETURN_LIMIT, applied.returnLimit());
        assertEquals(MessageSearchLimits.MAX_QUERY_TIMEOUT_MS, applied.timeoutMs());
        assertEquals(MessageSearchLimits.KEY_PREVIEW_MAX_BYTES, applied.keyPreviewMaxBytes());

        assertEquals(0, response.getCode());
        Map<String, Object> data = (Map<String, Object>) response.getData();
        assertEquals(5000, data.get("maxNum"));
        assertEquals(100_000, data.get("scanLimit"));
        assertEquals(100_000, data.get("searchNum"));
        assertEquals(1, data.get("realNum"));
        assertEquals(true, data.get("truncated"));
        assertEquals(MessageSearchResult.REASON_SCAN_LIMIT, data.get("truncationReason"));
        assertThat(String.valueOf(data.get("truncationMessage"))).contains("最大扫描条数限制");

        // 2. 非法 <=0 传参默认 5,000 + 更短连接超时（2s -> 保留 2s）
        reset(messageConsole);
        when(messageConsole.searchBy(anyCollection(), eq(1000L), eq(2000L), any(MessageSearchLimits.class), any(MessageFilter.class)))
                .thenReturn(new MessageSearchResult());
        ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().setProperty("request.timeout.ms", "2000");

        service.searchByTime(query(0, 1000L, 2000L, 0));
        verify(messageConsole).searchBy(anyCollection(), eq(1000L), eq(2000L), captor.capture(), any(MessageFilter.class));
        assertEquals(5000, captor.getValue().scanLimit());
        assertEquals(5000, captor.getValue().returnLimit());
        assertEquals(2000L, captor.getValue().timeoutMs());
    }

    @Test
    void rejectsInvertedTimeRangeAndPropagatesSearchFailure() {
        ResponseData invalidRange = service.searchByTime(query(0, 5000L, 1000L, 100));
        assertEquals(ResponseData.FAILED_CODE, invalidRange.getCode());
        verifyNoInteractions(messageConsole);

        MessageSearchResult failed = new MessageSearchResult();
        failed.setFailed(true);
        failed.setErrorMessage("Kafka 拒绝授权");
        when(messageConsole.searchBy(anyCollection(), eq(1000L), eq(2000L), any(MessageSearchLimits.class), any(MessageFilter.class)))
                .thenReturn(failed);

        ResponseData errorResp = service.searchByTime(query(0, 1000L, 2000L, 100));
        assertEquals(ResponseData.FAILED_CODE, errorResp.getCode());
        assertEquals("Kafka 拒绝授权", errorResp.getMsg());
    }

    private MessageFilter capture(QueryMessage query) {
        when(messageConsole.searchBy(anyCollection(), anyLong(), anyLong(), any(), any()))
                .thenReturn(new MessageSearchResult());
        assertEquals(0, service.searchByTime(query).getCode());
        var captor = ArgumentCaptor.forClass(MessageFilter.class);
        verify(messageConsole).searchBy(anyCollection(), anyLong(), anyLong(), any(), captor.capture());
        return captor.getValue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Integer", "Long", "Float", "Double", "String"})
    void keyUsesOnlyKeyDeserializerAndIgnoresNullOrWrongType(String format) {
        var q = query(1, 0, 1, 100);
        q.setFilter(FilterType.KEY);
        q.setKeyDeserializer(format);
        q.setValueDeserializer("ByteArray");
        q.setValue("42");
        var filter = capture(q);
        var matching = switch (format) {
            case "Integer" -> ByteBuffer.allocate(4).putInt(42).array();
            case "Long" -> ByteBuffer.allocate(8).putLong(42).array();
            case "Float" -> ByteBuffer.allocate(4).putFloat(42).array();
            case "Double" -> ByteBuffer.allocate(8).putDouble(42).array();
            default -> "a42b".getBytes(StandardCharsets.UTF_8);
        };
        var result = new MessageSearchResult();
        assertTrue(filter.matches(new ConsumerRecord<>("orders", 1, 0, matching, null), result));
        for (var key : new byte[][] {null, new byte[0], {1, 2}, new byte[matching.length]}) {
            assertFalse(filter.matches(new ConsumerRecord<>("orders", 1, 1, key, matching), result));
        }
    }

    @Test
    void preservesDlqHeaderSpacesAndMatchesAnyOccurrence() {
        var dto = new QueryMessageDTO();
        dto.setTopic("orders");
        dto.setFilter("header");
        dto.setHeaderKey("__dlq.errors.group");
        dto.setHeaderValue(" group ");
        var filter = capture(dto.toQueryMessage());
        var record = new ConsumerRecord<byte[], byte[]>("orders", 0, 0, null, null);
        record.headers().add(dto.getHeaderKey(), null).add(dto.getHeaderKey(), "group".getBytes(StandardCharsets.UTF_8));
        assertFalse(filter.matches(record, new MessageSearchResult()));
        record.headers().add(dto.getHeaderKey(), dto.getHeaderValue().getBytes(StandardCharsets.UTF_8));
        assertTrue(filter.matches(record, new MessageSearchResult()));
    }

    @Test
    void regexPreservesSpacesUsesFindAndOnlySkipsOverlongBodies() {
        var dto = new QueryMessageDTO();
        dto.setTopic("orders");
        dto.setRegex(true);
        dto.setFilter("body");
        dto.setValue(" 订单[0-9]+ ");
        var filter = capture(dto.toQueryMessage());
        var compiled = filter.getPattern();
        var limits = MessageSearchLimits.forRequest(10, 5000);
        var result = new MessageSearchResult();
        for (String body : List.of("前 订单123 后", "订单123", " 订单12 " + "a".repeat(65536))) {
            result.scan(new ConsumerRecord<>("orders", 1, 0, null, body.getBytes(StandardCharsets.UTF_8)),
                    Long.MAX_VALUE, filter, limits);
        }
        assertSame(compiled, filter.getPattern());
        assertEquals(3, result.getSearchNum());
        assertEquals(1, result.getRecords().size());
        assertEquals(1, result.getRegexSkipped());
        assertEquals("REGEX_INPUT_LIMIT", result.primaryTruncationReason());
        assertThat(result.buildTruncationMessage(limits)).contains("64 KiB", "未执行正则");
    }

    @Test
    void nestedQuantifiersDoNotBacktrackOnLargeInput() {
        var q = query(1, 0, 1, 100);
        q.setFilter(FilterType.BODY);
        q.setRegex(true);
        q.setValue("^(a+)+$");
        var filter = capture(q);
        var body = "a".repeat(MessageSearchLimits.MAX_REGEX_INPUT_BYTES - 1) + "b";
        assertTimeout(java.time.Duration.ofSeconds(2), () ->
                assertFalse(filter.matches(new ConsumerRecord<>("orders", 1, 0, null,
                        body.getBytes(StandardCharsets.UTF_8)), new MessageSearchResult())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "[", "(?=x)", "(a)\\1", "tooLong"})
    void invalidRegexFailsBeforeAnyKafkaRequests(String pattern) {
        var q = query(-1, 0, 1, 100);
        q.setFilter(FilterType.BODY);
        q.setRegex(true);
        q.setValue("tooLong".equals(pattern) ? "a".repeat(257) : pattern);
        assertThat(service.searchByTime(q).getMsg()).contains("正则");
        verifyNoInteractions(messageConsole, topicConsole);
    }

    @Test
    void rejectsInvalidWindowAndUnsupportedModeBeforeEnumeratingPartitions() {
        var q = query(-1, 0, 1, 100);
        q.setLatest(true);
        for (int count : List.of(-1, 0, 1001)) {
            q.setLatestCount(count);
            assertEquals(ResponseData.FAILED_CODE, service.searchByTime(q).getCode());
        }
        q.setLatestCount(50);
        q.setPartitions(List.of(-1, 2));
        assertEquals(ResponseData.FAILED_CODE, service.searchByTime(q).getCode());
        q.setPartitions(null);
        q.setFilter(FilterType.KEY);
        q.setValue("abc");
        q.setRegex(true);
        assertEquals(ResponseData.FAILED_CODE, service.searchByTime(q).getCode());
        q.setFilter(FilterType.BODY);
        q.setValueDeserializer("Integer");
        assertEquals(ResponseData.FAILED_CODE, service.searchByTime(q).getCode());
        q.setRegex(false);
        assertEquals(ResponseData.FAILED_CODE, service.searchByTime(q).getCode());
        verifyNoInteractions(messageConsole, topicConsole);
    }

    @Test
    void defaultLatestCountAndSelectedPartitionsReachTheConsole() {
        var dto = new QueryMessageDTO();
        dto.setTopic("orders");
        dto.setLatest(true);
        dto.setPartitions(List.of(1, 2, 1));
        when(messageConsole.searchLatest(anyCollection(), anyInt(), any(), any())).thenReturn(new MessageSearchResult());
        var result = service.searchByTime(dto.toQueryMessage());
        assertEquals(50, ((Map<?, ?>) result.getData()).get("latestCount"));
        verify(messageConsole).searchLatest(eq(java.util.Set.of(new TopicPartition("orders", 1),
                new TopicPartition("orders", 2))), eq(50), any(), any());
        verify(clusterRoles).requireClusterAccess(1L);
    }

    private QueryMessage query(int partition, long start, long end, int filterNumber) {
        QueryMessage q = new QueryMessage();
        q.setTopic("orders");
        q.setPartition(partition);
        q.setStartTime(start);
        q.setEndTime(end);
        q.setFilter(FilterType.NONE);
        q.setFilterNumber(filterNumber);
        return q;
    }
}
