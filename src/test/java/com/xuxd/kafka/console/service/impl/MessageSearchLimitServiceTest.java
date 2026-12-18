package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.MessageFilter;
import com.xuxd.kafka.console.beans.MessageSearchLimits;
import com.xuxd.kafka.console.beans.MessageSearchResult;
import com.xuxd.kafka.console.beans.QueryMessage;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.enums.FilterType;
import com.xuxd.kafka.console.beans.vo.ConsumerRecordVO;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import kafka.console.MessageConsole;
import kafka.console.TopicConsole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageSearchLimitServiceTest {

    @Mock private MessageConsole messageConsole;
    @Mock private TopicConsole topicConsole;
    @InjectMocks private MessageServiceImpl service;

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
