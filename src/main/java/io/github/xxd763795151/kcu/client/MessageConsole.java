package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.MessageFilter;
import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import io.github.xxd763795151.kcu.beans.MessageSearchResult;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.IsolationLevel;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;
import org.apache.kafka.common.errors.LeaderNotAvailableException;
import org.apache.kafka.common.errors.NotLeaderOrFollowerException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.requests.ListOffsetsResponse;

import static io.github.xxd763795151.kcu.beans.MessageSearchResult.*;

public class MessageConsole extends KafkaConsole {
    private static final int DEFAULT_FETCH_MAX_BYTES = 10 * 1024 * 1024;

    public MessageConsole(KafkaConfig config) {
        super(config);
    }

    public MessageSearchResult searchBy(Collection<TopicPartition> partitions, long startTime, long endTime,
                                        MessageSearchLimits limits, MessageFilter filter) {
        return new Search(limits, filter, endTime, 0).run(partitions, startTime);
    }

    public MessageSearchResult searchLatest(Collection<TopicPartition> partitions, int count,
                                            MessageSearchLimits limits, MessageFilter filter) {
        if (count < 1 || count > MessageSearchLimits.MAX_LATEST_COUNT) {
            throw new IllegalArgumentException("Invalid latest count");
        }
        return new Search(limits, filter, Long.MAX_VALUE, count).run(partitions, 0L);
    }

    /** 每次查询独立持有窗口和预算。元数据、位点、轮询与回溯共用截止时间。 */
    private final class Search {
        private final MessageSearchLimits limits;
        private final MessageFilter filter;
        private final long endTime;
        private final int count;
        private final long deadline;
        private final MessageSearchResult result = new MessageSearchResult();
        private final Map<TopicPartition, Window> windows = new LinkedHashMap<>();
        private final Map<TopicPartition, String> failures = new LinkedHashMap<>();

        Search(MessageSearchLimits limits, MessageFilter filter, long endTime, int count) {
            this.limits = limits;
            this.filter = filter;
            this.endTime = endTime;
            this.count = count;
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.timeoutMs());
        }

        MessageSearchResult run(Collection<TopicPartition> partitions, long startTime) {
            if (partitions == null || partitions.isEmpty()) {
                return result;
            }
            withAdminClientAndCatchError(admin -> {
                resolveWindows(admin, partitions, startTime);
                return null;
            }, ex -> {
                result.setFailed(true);
                result.setErrorMessage(searchError(ex));
                return null;
            });
            if (result.isFailed()) {
                return result;
            }
            failures.forEach((tp, reason) -> result.getFailedPartitions().add(new FailedPartition(tp.partition(), reason)));
            if (windows.isEmpty()) {
                result.setFailed(true);
                result.setErrorMessage(failures.values().stream().findFirst().orElse("查询分区位点失败"));
                return result;
            }
            if (!failures.isEmpty()) {
                result.addTruncationReason(REASON_PARTIAL_PARTITION_FAILURE);
            }
            var pending = new LinkedHashMap<>(windows);
            pending.values().removeIf(Window::complete);
            if (!pending.isEmpty() && remaining(deadline).isZero()) {
                result.addTruncationReason(REASON_TIMEOUT);
            } else if (!pending.isEmpty()) {
                var props = consumerProperties(limits.scanLimit(), remainingMillis());
                if (count > 0) {
                    props.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none");
                }
                var context = ContextConfigHolder.CONTEXT_CONFIG.get();
                if (!context.getProperties().containsKey(ConsumerConfig.FETCH_MAX_BYTES_CONFIG)) {
                    props.setProperty(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, Integer.toString(DEFAULT_FETCH_MAX_BYTES));
                }
                withConsumerAndCatchError(consumer -> {
                    poll(consumer, pending);
                    return null;
                }, ex -> {
                    result.setErrorMessage(searchError(ex));
                    if (result.getSearchNum() == 0 && failures.isEmpty()) {
                        result.setFailed(true);
                    } else {
                        result.addTruncationReason(isTimeout(ex) ? REASON_TIMEOUT : REASON_POLL_ERROR);
                    }
                    return null;
                }, props);
            }
            if (count > 0) {
                windows.forEach((tp, w) -> result.getWindows().add(new PartitionWindow(tp.partition(), w.visible, w.status)));
                result.sortLatest();
            }
            return result;
        }

        private void resolveWindows(Admin admin, Collection<TopicPartition> partitions, long startTime) {
            List<TopicPartition> ordered;
            if (partitions.size() == 1 && partitions.iterator().next().partition() == -1) {
                var topic = partitions.iterator().next().topic();
                var options = new DescribeTopicsOptions().timeoutMs(remainingMillis());
                var descriptions = admin.describeTopics(Set.of(topic), options).topicNameValues();
                var description = KafkaAdminResults.await(descriptions.get(topic), remainingMillis());
                ordered = description.partitions().stream().map(p -> new TopicPartition(topic, p.partition()))
                        .sorted(Comparator.comparingInt(TopicPartition::partition)).toList();
            } else {
                ordered = partitions.stream().distinct().sorted(Comparator.comparing(TopicPartition::topic)
                        .thenComparingInt(TopicPartition::partition)).toList();
            }
            Map<TopicPartition, Long> starts;
            Map<TopicPartition, Long> ends;
            if (count > 0) {
                // 先固定末端，后续追加的消息不会进入本次查询。
                ends = resolveOffsets(admin, ordered, OffsetSpec.latest());
                starts = resolveOffsets(admin, ends.keySet(), OffsetSpec.earliest());
            } else {
                starts = resolveOffsets(admin, ordered, OffsetSpec.forTimestamp(startTime));
                ends = resolveOffsets(admin, starts.keySet(), OffsetSpec.forTimestamp(endTime));
            }
            for (var tp : ordered) {
                if (starts.containsKey(tp) && ends.containsKey(tp)) {
                    windows.put(tp, new Window(starts.get(tp), ends.get(tp), count));
                }
            }
        }

        private Map<TopicPartition, Long> resolveOffsets(Admin admin, Collection<TopicPartition> partitions, OffsetSpec spec) {
            Map<TopicPartition, Long> resolved = new LinkedHashMap<>();
            if (partitions.isEmpty()) {
                return resolved;
            }
            int left = remainingMillis();
            if (left == 0) {
                partitions.forEach(tp -> failures.put(tp, "Kafka 请求超时"));
                return resolved;
            }
            var properties = ContextConfigHolder.CONTEXT_CONFIG.get().getProperties();
            var isolation = "read_committed".equalsIgnoreCase(properties.getProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG))
                    ? IsolationLevel.READ_COMMITTED : IsolationLevel.READ_UNCOMMITTED;
            var specs = new LinkedHashMap<TopicPartition, OffsetSpec>();
            partitions.forEach(tp -> specs.put(tp, spec));
            var offsets = admin.listOffsets(specs, new ListOffsetsOptions(isolation).timeoutMs(left));
            var needLatest = new ArrayList<TopicPartition>();
            for (var tp : partitions) {
                try {
                    var info = offsets.partitionResult(tp).get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                    if (info != null && info.offset() != ListOffsetsResponse.UNKNOWN_OFFSET) {
                        resolved.put(tp, info.offset());
                    } else if (info != null && spec instanceof OffsetSpec.TimestampSpec) {
                        needLatest.add(tp);
                    } else {
                        failures.put(tp, "未能获取分区位点");
                    }
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new InterruptException(ex);
                } catch (ExecutionException | TimeoutException | RuntimeException ex) {
                    failures.put(tp, searchError(ex));
                    checkInterrupt();
                }
            }
            if (!needLatest.isEmpty()) {
                resolved.putAll(resolveOffsets(admin, needLatest, OffsetSpec.latest()));
            }
            return resolved;
        }

        private int remainingMillis() {
            long nanos = deadline - System.nanoTime();
            return nanos <= 0 ? 0 : (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(nanos));
        }

        private boolean stop() {
            checkInterrupt();
            if (System.nanoTime() - deadline >= 0) {
                result.addTruncationReason(REASON_TIMEOUT);
                return true;
            }
            return result.reachedLimit(limits);
        }

        private void poll(KafkaConsumer<byte[], byte[]> consumer, Map<TopicPartition, Window> pending) {
            consumer.assign(List.copyOf(pending.keySet()));
            pending.forEach((tp, window) -> consumer.seek(tp, window.lower));
            int emptyPolls = 0;
            while (!pending.isEmpty() && !stop()) {
                var batch = consumer.poll(remaining(deadline));
                if (batch.isEmpty() && batch.nextOffsets().isEmpty()) {
                    if (++emptyPolls >= 2) {
                        result.addTruncationReason(REASON_TIMEOUT);
                        return;
                    }
                } else {
                    emptyPolls = 0;
                }
                var iterator = pending.entrySet().iterator();
                while (iterator.hasNext()) {
                    var entry = iterator.next();
                    var tp = entry.getKey();
                    var window = entry.getValue();
                    boolean done = false;
                    for (var row : batch.records(tp)) {
                        if (row.offset() >= window.upper) {
                            done = true;
                            break;
                        }
                        if (row.offset() < window.lower) {
                            continue;
                        }
                        if (stop()) {
                            return;
                        }
                        window.visible++;
                        if (!result.scan(row, endTime, filter, limits)) {
                            return;
                        }
                        if (row.offset() == window.upper - 1) {
                            done = true;
                            break;
                        }
                    }
                    // 事务控制记录和已中止的事务可能只推进位点，不返回用户记录。
                    var next = batch.nextOffsets().get(tp);
                    if (done || (next != null && next.offset() >= window.upper)) {
                        window.finishSegment(result);
                        if (window.complete()) {
                            iterator.remove();
                            consumer.pause(Set.of(tp));
                        } else if (!stop()) {
                            consumer.seek(tp, window.lower);
                        } else {
                            return;
                        }
                    }
                }
            }
        }
    }

    /** 每段宽度不超过还缺的可见消息数，避免扫描最近 N 条之前的消息。 */
    private static final class Window {
        private final long beginning;
        private final long floor;
        private final int count;
        private int segments = 1;
        private long upper;
        private long lower;
        private int visible;
        private String status;

        Window(long beginning, long end, int count) {
            this.beginning = beginning;
            this.floor = Math.max(beginning, end - MessageSearchLimits.MAX_LOOKBACK_OFFSETS);
            this.count = count;
            upper = end;
            lower = count == 0 ? beginning : Math.max(beginning, end - count);
            status = lower >= upper ? "EXHAUSTED" : "INCOMPLETE";
        }

        boolean complete() {
            return !"INCOMPLETE".equals(status);
        }

        void finishSegment(MessageSearchResult result) {
            if (count == 0 || visible >= count) {
                status = "FILLED";
            } else if (lower == beginning) {
                status = "EXHAUSTED";
            } else if (lower <= floor || segments >= MessageSearchLimits.MAX_LOOKBACK_SEGMENTS) {
                status = "LOOKBACK_LIMIT";
                result.addTruncationReason(REASON_LOOKBACK_LIMIT);
            } else {
                upper = lower;
                lower = Math.max(floor, upper - (count - visible));
                segments++;
            }
        }
    }

    public Map<TopicPartition, ConsumerRecord<byte[], byte[]>> searchBy(Map<TopicPartition, Long> offsets) {
        if (offsets == null || offsets.isEmpty()) {
            return Map.of();
        }
        long timeoutMs = MessageSearchLimits.effectiveTimeoutMs(requestTimeoutMs());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        return withConsumerAndCatchError(consumer -> {
            var found = new HashMap<TopicPartition, ConsumerRecord<byte[], byte[]>>();
            var pending = new HashSet<>(offsets.keySet());
            var ends = consumer.endOffsets(pending, remaining(deadline));
            var starts = consumer.beginningOffsets(pending, remaining(deadline));
            pending.removeIf(tp -> starts.get(tp) == null || ends.get(tp) == null
                    || offsets.get(tp) < starts.get(tp) || offsets.get(tp) >= ends.get(tp));
            if (pending.isEmpty()) {
                return found;
            }
            consumer.assign(Set.copyOf(pending));
            pending.forEach(tp -> consumer.seek(tp, offsets.get(tp)));
            while (!pending.isEmpty() && System.nanoTime() - deadline < 0) {
                checkInterrupt();
                var records = consumer.poll(remaining(deadline));
                var completed = new ArrayList<TopicPartition>();
                for (var tp : pending) {
                    var batch = records.records(tp);
                    long requested = offsets.get(tp);
                    if (!batch.isEmpty() && batch.get(0).offset() == requested) {
                        found.put(tp, batch.get(0));
                    }
                    var next = records.nextOffsets().get(tp);
                    if (!batch.isEmpty() || (next != null && next.offset() > requested)) {
                        completed.add(tp);
                    }
                }
                pending.removeAll(completed);
                if (!completed.isEmpty() && !pending.isEmpty()) {
                    consumer.pause(completed);
                }
            }
            return found;
        }, ex -> {
            restoreInterrupt(ex);
            if (ex instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new KafkaException(ex);
        }, consumerProperties(offsets.size(), timeoutMs));
    }

    private static Properties consumerProperties(int maxRecords, long timeoutMs) {
        var props = new Properties();
        props.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.setProperty(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, Integer.toString(Math.min(500, maxRecords)));
        props.setProperty(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, Long.toString(Math.max(1000, timeoutMs)));
        return props;
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    private static void checkInterrupt() {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptException("Message search interrupted");
        }
    }

    private static boolean restoreInterrupt(Throwable error) {
        for (var cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof InterruptedException || cause instanceof InterruptException) {
                Thread.currentThread().interrupt();
                return true;
            }
        }
        return false;
    }

    private static boolean isTimeout(Throwable error) {
        return error instanceof TimeoutException || error instanceof org.apache.kafka.common.errors.TimeoutException;
    }

    private static String searchError(Throwable error) {
        if (restoreInterrupt(error)) {
            return "查询已中断";
        }
        var cause = error instanceof ExecutionException && error.getCause() != null ? error.getCause() : error;
        if (isTimeout(cause)) {
            return "Kafka 请求超时";
        }
        if (cause instanceof LeaderNotAvailableException || cause instanceof NotLeaderOrFollowerException) {
            return "分区 Leader 不可用";
        }
        return KafkaAdminResults.reason(cause);
    }

    public KafkaOperationResult send(String topic, int partition, String key, String value, int num,
                                     String[] headerKeys, String[] headerValues, boolean sync) {
        return withProducerAndCatchError(producer -> {
            Integer target = partition == -1 ? null : partition;
            List<Header> headers = new ArrayList<>();
            for (int i = 0; i < headerKeys.length; i++) {
                String text = headerValues[i];
                headers.add(new RecordHeader(headerKeys[i], text == null ? null : text.getBytes(StandardCharsets.UTF_8)));
            }
            var results = new ArrayList<Future<RecordMetadata>>();
            for (int i = 0; i < num; i++) {
                var future = producer.send(new ProducerRecord<>(topic, target, key, value, headers));
                if (sync) {
                    results.add(future);
                }
            }
            results.forEach(MessageConsole::sent);
            return KafkaOperationResult.ok();
        }, MessageConsole::sendFailure);
    }

    public KafkaOperationResult sendSync(ProducerRecord<byte[], byte[]> record) {
        return withByteProducerAndCatchError(producer ->
                new KafkaOperationResult(true, sent(producer.send(record)).toString()), MessageConsole::sendFailure);
    }

    private static RecordMetadata sent(Future<RecordMetadata> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new InterruptException(ex);
        } catch (ExecutionException ex) {
            throw new KafkaException(ex.getCause());
        }
    }

    private static KafkaOperationResult sendFailure(Exception ex) {
        restoreInterrupt(ex);
        return KafkaOperationResult.failed("消息发送失败，请检查集群连接、权限及分区配置");
    }

    public KafkaOperationResult delete(Map<TopicPartition, RecordsToDelete> records) {
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new DeleteRecordsOptions());
            var results = admin.deleteRecords(records, options).lowWatermarks();
            return KafkaAdminResults.batch(records.keySet(), results::get, options.timeoutMs());
        }, KafkaOperationResult::failed);
    }
}
