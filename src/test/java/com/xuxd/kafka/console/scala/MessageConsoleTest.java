package com.xuxd.kafka.console.scala;

import com.xuxd.kafka.console.beans.MessageFilter;
import com.xuxd.kafka.console.beans.MessageSearchLimits;
import com.xuxd.kafka.console.beans.MessageSearchResult;
import com.xuxd.kafka.console.beans.enums.FilterType;
import com.xuxd.kafka.console.beans.vo.ConsumerRecordVO;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.MessageConsole;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListOffsetsOptions;
import org.apache.kafka.clients.admin.ListOffsetsResult;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.LeaderNotAvailableException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.common.record.TimestampType;
import org.apache.kafka.common.serialization.IntegerDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import scala.Function1;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MessageConsoleTest {
    private final Admin admin = mock();
    private final KafkaConsumer<byte[], byte[]> consumer = mock();
    private final AtomicInteger consumerInvocations = new AtomicInteger();

    private final MessageConsole console = new MessageConsole(new KafkaConfig()) {
        @Override
        public Object withAdminClientAndCatchError(Function1<Admin, Object> f, Function1<Exception, Object> eh) {
            try {
                return f.apply(admin);
            } catch (Exception ex) {
                return eh.apply(ex);
            }
        }

        @Override
        public Object withConsumerAndCatchError(Function1<KafkaConsumer<byte[], byte[]>, Object> read,
                                                Function1<Exception, Object> onError, Properties extra) {
            consumerInvocations.incrementAndGet();
            assertEquals("false", extra.getProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
            try {
                return read.apply(consumer);
            } catch (Exception ex) {
                return onError.apply(ex);
            }
        }
    };

    @BeforeEach
    void selectCluster() {
        ContextConfig context = new ContextConfig();
        context.setClusterInfoId(1L);
        context.setBootstrapServer("127.0.0.1:9092");
        context.setRequestTimeoutMs(5000);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach
    void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
        Thread.interrupted();
    }

    @Test
    void transactionMarkerAtLogEndDoesNotBlockOtherPartitions() {
        var marker = new TopicPartition("orders", 0);
        var data = new TopicPartition("orders", 1);
        var record = new ConsumerRecord<byte[], byte[]>("orders", 1, 0, null, null);
        when(consumer.beginningOffsets(anyCollection(), any(Duration.class)))
                .thenReturn(Map.of(marker, 0L, data, 0L));
        when(consumer.endOffsets(anyCollection(), any(Duration.class)))
                .thenReturn(Map.of(marker, 2L, data, 1L));
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(), Map.of(marker, new OffsetAndMetadata(2))))
                .thenReturn(new ConsumerRecords<>(Map.of(data, List.of(record)), Map.of(data, new OffsetAndMetadata(1))))
                .thenThrow(new AssertionError("Already reached the end of both partitions"));

        assertEquals(Map.of(data, record), console.searchBy(Map.of(marker, 1L, data, 0L)));
    }

    @Test
    void skippedOffsetDoesNotReturnAnUnrelatedLaterMessage() {
        var tp = new TopicPartition("orders", 0);
        var record = new ConsumerRecord<byte[], byte[]>("orders", 0, 2, null, null);
        when(consumer.beginningOffsets(anyCollection(), any(Duration.class))).thenReturn(Map.of(tp, 0L));
        when(consumer.endOffsets(anyCollection(), any(Duration.class))).thenReturn(Map.of(tp, 3L));
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, List.of(record)), Map.of(tp, new OffsetAndMetadata(3))));

        assertTrue(console.searchBy(Map.of(tp, 1L)).isEmpty());
    }

    @Test
    void singleBatchStopsPerRecordAtScanLimitAndEndOffsetWithoutOvershoot() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 20L));

        List<ConsumerRecord<byte[], byte[]>> batch = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            batch.add(record(tp, i, 1000L + i, ("k-" + i).getBytes(StandardCharsets.UTF_8), "v".getBytes(StandardCharsets.UTF_8)));
        }
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, batch), Map.of(tp, new OffsetAndMetadata(20))));

        var limits = new MessageSearchLimits(5, 5, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertEquals(5, result.getSearchNum());
        assertEquals(5, result.getRecords().size());
        assertTrue(result.isTruncated());
        assertEquals(Set.of(MessageSearchResult.REASON_SCAN_LIMIT), result.getTruncationReasons());
    }

    @Test
    void recordsAtOrPastPartitionEndOffsetAreNotScannedOrReturned() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 3L));

        List<ConsumerRecord<byte[], byte[]>> batch = List.of(
                record(tp, 0, 1000L, null, "a".getBytes(StandardCharsets.UTF_8)),
                record(tp, 1, 1001L, null, "b".getBytes(StandardCharsets.UTF_8)),
                record(tp, 2, 1002L, null, "c".getBytes(StandardCharsets.UTF_8)),
                record(tp, 3, 1003L, null, "past-end".getBytes(StandardCharsets.UTF_8)),
                record(tp, 4, 1004L, null, "past-end-2".getBytes(StandardCharsets.UTF_8))
        );
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, batch), Map.of(tp, new OffsetAndMetadata(5))));

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertFalse(result.isTruncated());
        assertEquals(3, result.getSearchNum());
        assertEquals(3, result.getRecords().size());
        assertEquals(List.of(0L, 1L, 2L), result.getRecords().stream().map(ConsumerRecordVO::getOffset).toList());
    }

    @Test
    void lowHitRateStopsAtScanLimitAndMarksTruncated() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 50L));

        List<ConsumerRecord<byte[], byte[]>> batch = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String body = (i == 3 || i == 7 || i == 25) ? "needle-" + i : "noise-" + i;
            batch.add(record(tp, i, 1000L + i, null, body.getBytes(StandardCharsets.UTF_8)));
        }
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, batch), Map.of(tp, new OffsetAndMetadata(50))));

        MessageFilter filter = new MessageFilter();
        filter.setFilterType(FilterType.BODY);
        filter.setDeserializer(new StringDeserializer());
        filter.setContainsValue(true);
        filter.setSearchContent("needle");

        var limits = new MessageSearchLimits(10, 5, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, filter);

        assertFalse(result.isFailed());
        assertEquals(10, result.getSearchNum());
        assertEquals(2, result.getRecords().size());
        assertTrue(result.isTruncated());
        assertTrue(result.getTruncationReasons().contains(MessageSearchResult.REASON_SCAN_LIMIT));
        assertTrue(result.buildTruncationMessage(limits).contains("最大扫描条数"));
    }

    @Test
    void returnLimitStopsWithoutExtraPollsAndDistinguishesCompleteVsTruncated() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 10L));

        List<ConsumerRecord<byte[], byte[]>> batch = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            batch.add(record(tp, i, 1000L + i, null, "v".getBytes(StandardCharsets.UTF_8)));
        }
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, batch), Map.of(tp, new OffsetAndMetadata(10))));

        var limits = new MessageSearchLimits(100, 4, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertEquals(4, result.getSearchNum());
        assertEquals(4, result.getRecords().size());
        assertTrue(result.isTruncated());
        assertEquals(Set.of(MessageSearchResult.REASON_RETURN_LIMIT), result.getTruncationReasons());
    }

    @Test
    void truncatesLargeUtf8KeyPreviewAndEnforcesIndependentByteBudget() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 5L));

        // 100 个中文字符 = 300 字节 UTF-8，按 256 字节截断应退回完整字符边界（255 字节 = 85 个汉字）。
        byte[] largeUtf8Key = "中".repeat(100).getBytes(StandardCharsets.UTF_8);
        byte[] largeBody = new byte[64 * 1024];
        RecordHeaders largeHeaders = new RecordHeaders();
        largeHeaders.add("big-header", new byte[64 * 1024]);

        List<ConsumerRecord<byte[], byte[]>> batch = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            batch.add(new ConsumerRecord<>("orders", 0, i, 1000L + i, TimestampType.CREATE_TIME,
                    largeUtf8Key.length, largeBody.length, largeUtf8Key, largeBody, largeHeaders, Optional.empty()));
        }
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, batch), Map.of(tp, new OffsetAndMetadata(5))));

        // 单条摘要约 64 + 6("orders") + 255 = 325 字节，设置 700 字节上限应只收集 2 条即触发 BYTE_LIMIT。
        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 700L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertEquals(2, result.getRecords().size());
        assertTrue(result.isTruncated());
        assertEquals(Set.of(MessageSearchResult.REASON_BYTE_LIMIT), result.getTruncationReasons());
        assertTrue(result.getResultBytes() <= 700L);

        ConsumerRecordVO first = result.getRecords().get(0);
        assertTrue(first.isKeyTruncated());
        assertEquals("中".repeat(85), first.getKeyPreview());
        assertTrue(first.getKeyPreview().getBytes(StandardCharsets.UTF_8).length <= 256);
        assertEquals(300, first.getKeySize());
        assertEquals(64 * 1024, first.getValueSize());
    }

    @Test
    void emptyPartitionsReturnCompleteEmptyWithoutCreatingConsumer() {
        var p0 = new TopicPartition("orders", 0);
        var p1 = new TopicPartition("orders", 1);
        stubOffsets(Map.of(p0, 5L, p1, 0L), Map.of(p0, 5L, p1, 0L));

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(p0, p1), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertFalse(result.isTruncated());
        assertEquals(0, result.getSearchNum());
        assertTrue(result.getRecords().isEmpty());
        assertEquals(0, consumerInvocations.get());
    }

    @Test
    void partialPartitionFailureReturnsHealthyDataWithFailedPartitionDetails() {
        var p0 = new TopicPartition("orders", 0);
        var p1 = new TopicPartition("orders", 1);
        var p2 = new TopicPartition("orders", 2);

        KafkaFutureImpl<ListOffsetsResult.ListOffsetsResultInfo> failedFuture = new KafkaFutureImpl<>();
        failedFuture.completeExceptionally(new LeaderNotAvailableException("no leader"));

        ListOffsetsResult startResult = new ListOffsetsResult(Map.of(
                p0, KafkaFuture.completedFuture(new ListOffsetsResult.ListOffsetsResultInfo(0L, 1000L, Optional.empty())),
                p1, failedFuture,
                p2, KafkaFuture.completedFuture(new ListOffsetsResult.ListOffsetsResultInfo(5L, 1000L, Optional.empty()))
        ));
        ListOffsetsResult endResult = new ListOffsetsResult(Map.of(
                p0, KafkaFuture.completedFuture(new ListOffsetsResult.ListOffsetsResultInfo(2L, 2000L, Optional.empty())),
                p2, KafkaFuture.completedFuture(new ListOffsetsResult.ListOffsetsResultInfo(5L, 2000L, Optional.empty()))
        ));
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenReturn(startResult, endResult);

        List<ConsumerRecord<byte[], byte[]>> p0Records = List.of(
                record(p0, 0, 1000L, null, "ok-0".getBytes(StandardCharsets.UTF_8)),
                record(p0, 1, 1001L, null, "ok-1".getBytes(StandardCharsets.UTF_8))
        );
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(p0, p0Records), Map.of(p0, new OffsetAndMetadata(2))));

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(p0, p1, p2), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertTrue(result.isTruncated());
        assertEquals(Set.of(MessageSearchResult.REASON_PARTIAL_PARTITION_FAILURE), result.getTruncationReasons());
        assertEquals(2, result.getRecords().size());
        assertEquals(1, result.getFailedPartitions().size());
        assertEquals(1, result.getFailedPartitions().get(0).partition());
        assertEquals("分区 Leader 不可用", result.getFailedPartitions().get(0).reason());
    }

    @Test
    void allPartitionsFailingAuthorizationReturnsExplicitFailure() {
        var p0 = new TopicPartition("secret", 0);
        KafkaFutureImpl<ListOffsetsResult.ListOffsetsResultInfo> denied = new KafkaFutureImpl<>();
        denied.completeExceptionally(new TopicAuthorizationException(Set.of("secret")));
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class)))
                .thenReturn(new ListOffsetsResult(Map.of(p0, denied)));

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(p0), 1000L, 2000L, limits, new MessageFilter());

        assertTrue(result.isFailed());
        assertEquals("Kafka 拒绝授权", result.getErrorMessage());
        assertEquals(0, consumerInvocations.get());
    }

    @Test
    void pollErrorAfterPartialCollectionReturnsPartialResultWhileImmediateErrorFails() {
        var tp = new TopicPartition("orders", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 10L));

        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(
                        Map.of(tp, List.of(record(tp, 0, 1000L, null, "ok".getBytes(StandardCharsets.UTF_8)))),
                        Map.of(tp, new OffsetAndMetadata(1))))
                .thenThrow(new KafkaException("broker disconnected"));

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult partial = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());
        assertFalse(partial.isFailed());
        assertTrue(partial.isTruncated());
        assertEquals(1, partial.getRecords().size());
        assertEquals(Set.of(MessageSearchResult.REASON_POLL_ERROR), partial.getTruncationReasons());

        reset(admin, consumer);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 10L));
        when(consumer.poll(any(Duration.class))).thenThrow(new TimeoutException("timed out"));

        MessageSearchResult failed = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());
        assertTrue(failed.isFailed());
        assertEquals("Kafka 请求超时", failed.getErrorMessage());
    }

    @Test
    void invalidNumericPayloadIsSkippedInsteadOfFailingTheWholeScan() {
        var tp = new TopicPartition("numbers", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 2L));

        byte[] badInt = new byte[]{1, 2, 3};
        byte[] goodInt = ByteBuffer.allocate(4).putInt(42).array();
        when(consumer.poll(any(Duration.class)))
                .thenReturn(new ConsumerRecords<>(Map.of(tp, List.of(
                        record(tp, 0, 1000L, null, badInt),
                        record(tp, 1, 1001L, null, goodInt)
                )), Map.of(tp, new OffsetAndMetadata(2))));

        MessageFilter filter = new MessageFilter();
        filter.setFilterType(FilterType.BODY);
        filter.setDeserializer(new IntegerDeserializer());
        filter.setSearchContent(42);

        var limits = new MessageSearchLimits(100, 100, 5000L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, filter);

        assertFalse(result.isFailed());
        assertFalse(result.isTruncated());
        assertEquals(2, result.getSearchNum());
        assertEquals(1, result.getRecords().size());
        assertEquals(1L, result.getRecords().get(0).getOffset());
    }

    @Test
    void sharedDeadlinePassesRemainingBudgetToPollAndStopsWithTimeout() {
        var tp = new TopicPartition("slow-topic", 0);
        stubOffsets(Map.of(tp, 0L), Map.of(tp, 100L));

        List<Duration> observedPollTimeouts = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        when(consumer.poll(any(Duration.class))).thenAnswer(inv -> {
            Duration timeout = inv.getArgument(0);
            observedPollTimeouts.add(timeout);
            int call = calls.incrementAndGet();
            Thread.sleep(60);
            if (call == 1) {
                return new ConsumerRecords<>(
                        Map.of(tp, List.of(record(tp, 0, 1000L, null, "first".getBytes(StandardCharsets.UTF_8)))),
                        Map.of(tp, new OffsetAndMetadata(1)));
            }
            return new ConsumerRecords<>(
                    Map.of(tp, List.of(record(tp, 1, 1001L, null, "second".getBytes(StandardCharsets.UTF_8)))),
                    Map.of(tp, new OffsetAndMetadata(2)));
        });

        var limits = new MessageSearchLimits(100, 100, 110L, 256, 1024 * 1024L);
        MessageSearchResult result = console.searchBy(List.of(tp), 1000L, 2000L, limits, new MessageFilter());

        assertFalse(result.isFailed());
        assertTrue(result.isTruncated());
        assertEquals(Set.of(MessageSearchResult.REASON_TIMEOUT), result.getTruncationReasons());
        assertFalse(result.getRecords().isEmpty());
        assertFalse(observedPollTimeouts.isEmpty());
        assertTrue(observedPollTimeouts.get(0).toMillis() <= 110L);
        if (observedPollTimeouts.size() > 1) {
            assertTrue(observedPollTimeouts.get(1).compareTo(observedPollTimeouts.get(0)) < 0);
        }
    }

    private void stubOffsets(Map<TopicPartition, Long> starts, Map<TopicPartition, Long> ends) {
        Map<TopicPartition, KafkaFuture<ListOffsetsResult.ListOffsetsResultInfo>> startMap = new HashMap<>();
        starts.forEach((tp, off) -> startMap.put(tp, KafkaFuture.completedFuture(
                new ListOffsetsResult.ListOffsetsResultInfo(off, 1000L, Optional.empty()))));

        Map<TopicPartition, KafkaFuture<ListOffsetsResult.ListOffsetsResultInfo>> endMap = new HashMap<>();
        ends.forEach((tp, off) -> endMap.put(tp, KafkaFuture.completedFuture(
                new ListOffsetsResult.ListOffsetsResultInfo(off, 2000L, Optional.empty()))));

        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class)))
                .thenReturn(new ListOffsetsResult(startMap), new ListOffsetsResult(endMap));
    }

    private ConsumerRecord<byte[], byte[]> record(TopicPartition tp, long offset, long timestamp, byte[] key, byte[] value) {
        int keyLen = key == null ? -1 : key.length;
        int valLen = value == null ? -1 : value.length;
        return new ConsumerRecord<>(tp.topic(), tp.partition(), offset, timestamp, TimestampType.CREATE_TIME,
                keyLen, valLen, key, value, new RecordHeaders(), Optional.empty());
    }
}
