package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.ReplicaAssignment;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.batch;

public class TopicConsole extends KafkaConsole {
    private static final Logger LOG = LoggerFactory.getLogger(TopicConsole.class);

    public record PartitionOffsets(Map<TopicPartition, Long> beginning, Map<TopicPartition, Long> end) {}

    public TopicConsole(KafkaConfig config) {
        super(config);
    }

    public Set<String> getTopicNameList(boolean internal) {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new ListTopicsOptions().listInternal(internal));
            return await(admin.listTopics(options).names(), options.timeoutMs());
        });
    }

    public Set<String> getInternalTopicNameList() {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new ListTopicsOptions().listInternal(true));
            return await(admin.listTopics(options).listings(), options.timeoutMs()).stream()
                    .filter(TopicListing::isInternal).map(TopicListing::name).collect(Collectors.toSet());
        });
    }

    public List<TopicDescription> getTopicList(Set<String> topics) {
        if (topics == null || topics.isEmpty()) {
            return List.of();
        }
        return withAdminClient(admin -> new ArrayList<>(describe(admin, topics).values()));
    }

    private Map<String, TopicDescription> describe(Admin admin, Set<String> topics) {
        var options = withTimeoutMs(new DescribeTopicsOptions());
        var result = await(admin.describeTopics(topics, options).allTopicNames(), options.timeoutMs());
        if (!result.keySet().containsAll(topics)) {
            throw new KafkaException("Missing topic description");
        }
        return result;
    }

    public KafkaOperationResult deleteTopics(Collection<String> topics) {
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new DeleteTopicsOptions().retryOnQuotaViolation(false));
            var results = admin.deleteTopics(topics, options).topicNameValues();
            return batch(topics, results::get, options.timeoutMs());
        }, KafkaOperationResult::failed);
    }

    public PartitionOffsets getTopicOffset(String topic, List<TopicPartition> partitions) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestTimeoutMs());
        return withConsumerAndCatchError(consumer -> {
            var beginning = consumer.beginningOffsets(partitions, remaining(deadline));
            var end = consumer.endOffsets(partitions, remaining(deadline));
            return new PartitionOffsets(beginning, end);
        }, ex -> {
            // 读不到位点时仍保留 Leader、ISR 和 ELR，未知位点由页面显示为不可用。
            LOG.warn("Cannot read offsets for topic {}: {}", topic, ex.getClass().getSimpleName());
            return new PartitionOffsets(Map.of(), Map.of());
        }, new Properties());
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

    public KafkaOperationResult createTopic(NewTopic topic) {
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new CreateTopicsOptions().retryOnQuotaViolation(false));
            await(admin.createTopics(List.of(topic), options).all(), options.timeoutMs());
            return KafkaOperationResult.ok();
        }, KafkaOperationResult::failed);
    }

    public KafkaOperationResult createPartitions(Map<String, NewPartitions> additions) {
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new CreatePartitionsOptions().retryOnQuotaViolation(false));
            var results = admin.createPartitions(additions, options).values();
            return batch(additions.keySet(), results::get, options.timeoutMs());
        }, KafkaOperationResult::failed);
    }

    public ReplicaAssignment currentReplicaAssignment(String topic) {
        return withAdminClient(admin -> ReplicaReassignments.current(admin, topic, requestTimeoutMs()));
    }

    public KafkaOperationResult updateReplicas(ReplicaAssignment assignment) {
        return withAdminClientAndCatchError(admin -> {
            try {
                ReplicaReassignments.execute(admin, assignment, requestTimeoutMs());
                return KafkaOperationResult.ok();
            } catch (IllegalArgumentException | IllegalStateException ex) {
                return KafkaOperationResult.failed(ex.getMessage());
            }
        }, KafkaOperationResult::failed);
    }

    public KafkaOperationResult configThrottle(String topic, List<Integer> partitions) {
        if (partitions == null || partitions.isEmpty()) {
            return KafkaOperationResult.failed("请选择限流分区");
        }
        return withAdminClientAndCatchError(admin -> {
            String throttle = "*";
            if (partitions.get(0) != -1) {
                var description = describe(admin, Set.of(topic)).get(topic);
                var infos = new HashMap<Integer, TopicPartitionInfo>();
                description.partitions().forEach(info -> infos.put(info.partition(), info));
                var replicas = new LinkedHashSet<String>();
                for (int partition : partitions) {
                    var info = infos.get(partition);
                    if (info == null || info.replicas().isEmpty()) {
                        return KafkaOperationResult.failed("分区不存在或缺少副本信息 " + partition);
                    }
                    info.replicas().forEach(node -> replicas.add(partition + ":" + node.id()));
                }
                throttle = String.join(",", replicas);
            }
            ReplicaReassignments.topicThrottle(admin, topic, throttle, throttle, requestTimeoutMs());
            return KafkaOperationResult.ok();
        }, KafkaOperationResult::failed);
    }

    public KafkaOperationResult clearThrottle(String topic) {
        return withAdminClientAndCatchError(admin -> {
            ReplicaReassignments.topicThrottle(admin, topic, null, null, requestTimeoutMs());
            return KafkaOperationResult.ok();
        }, KafkaOperationResult::failed);
    }

    public Map<TopicPartition, Long> getOffsetForTimestamp(String topic, long timestamp) {
        return withAdminClient(admin -> {
            var description = describe(admin, Set.of(topic)).get(topic);
            var partitions = description.partitions().stream()
                    .map(p -> new TopicPartition(topic, p.partition())).toList();
            Map<TopicPartition, Long> offsets = new HashMap<>();
            TimestampOffsets.resolve(admin, partitions, timestamp, requestTimeoutMs())
                    .forEach((tp, offset) -> offsets.put(tp, offset.offset()));
            return offsets;
        });
    }
}
