package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupIdNotFoundException;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.batch;

public class ConsumerConsole extends KafkaConsole {
    public record TopicPartitionConsumeInfo(TopicPartition topicPartition, String groupId, long consumerOffset,
                                            Long logEndOffset, long lag, String consumerId, String clientId, String host) {}

    public ConsumerConsole(KafkaConfig config) {
        super(config);
    }

    public Set<String> getConsumerGroupIdList(Set<GroupState> states) {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(ListGroupsOptions.forConsumerGroups().inGroupStates(states));
            return await(admin.listGroups(options).all(), options.timeoutMs()).stream()
                    .map(GroupListing::groupId).collect(Collectors.toSet());
        });
    }

    public Set<ConsumerGroupDescription> getConsumerGroupList(Collection<String> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Set.of();
        }
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DescribeConsumerGroupsOptions());
            var groups = await(admin.describeConsumerGroups(groupIds, options).all(), options.timeoutMs());
            if (!groups.keySet().containsAll(groupIds)) {
                throw new KafkaException("Missing consumer group description");
            }
            return new HashSet<>(groups.values());
        });
    }

    public KafkaOperationResult deleteConsumerGroups(Collection<String> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return KafkaOperationResult.failed("group id is empty.");
        }
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new DeleteConsumerGroupsOptions());
            var results = admin.deleteConsumerGroups(groupIds, options).deletedGroups();
            return batch(groupIds, results::get, options.timeoutMs());
        }, KafkaOperationResult::failed);
    }

    private ConsumerGroupDescription describeGroup(Admin admin, String groupId) {
        var options = withTimeoutMs(new DescribeConsumerGroupsOptions());
        var group = admin.describeConsumerGroups(Set.of(groupId), options).describedGroups().get(groupId);
        if (group == null) {
            throw new KafkaException("Missing consumer group description");
        }
        return await(group, options.timeoutMs());
    }

    private Map<TopicPartition, OffsetAndMetadata> committedOffsets(Admin admin, String groupId) {
        var options = withTimeoutMs(new ListConsumerGroupOffsetsOptions());
        return await(admin.listConsumerGroupOffsets(groupId, options).partitionsToOffsetAndMetadata(), options.timeoutMs());
    }

    public Map<String, List<TopicPartition>> listSubscribeTopics(String groupId) {
        return withAdminClient(admin -> committedOffsets(admin, groupId).keySet().stream()
                .collect(Collectors.groupingBy(TopicPartition::topic)));
    }

    // 组和提交位点用于删除前确认及删除后回读，读取失败不能显示为空组。
    public Collection<TopicPartitionConsumeInfo> getConsumerDetail(String groupId) {
        return withAdminClient(admin -> {
            var group = describeGroup(admin, groupId);
            var committed = committedOffsets(admin, groupId);
            Map<TopicPartition, OffsetSpec> requests = new LinkedHashMap<>();
            committed.forEach((tp, offset) -> {
                if (offset != null) {
                    requests.put(tp, OffsetSpec.latest());
                }
            });
            if (requests.isEmpty()) {
                return List.of();
            }

            var members = new HashMap<TopicPartition, MemberDescription>();
            group.members().forEach(member ->
                    member.assignment().topicPartitions().forEach(tp -> members.put(tp, member)));
            var ends = endOffsets(admin, requests);
            var details = new ArrayList<TopicPartitionConsumeInfo>();
            for (var tp : requests.keySet()) {
                long offset = committed.get(tp).offset();
                Long end = ends.get(tp);
                var member = members.get(tp);
                details.add(new TopicPartitionConsumeInfo(tp, group.groupId(), offset,
                        end, end == null ? -1 : end - offset,
                        member == null ? "" : member.consumerId(), member == null ? "" : member.clientId(),
                        member == null ? "" : member.host()));
            }
            return details;
        });
    }

    // 单个分区的末端位点不可用时，保留其他分区的 Lag 和全部已提交位点。
    private Map<TopicPartition, Long> endOffsets(Admin admin, Map<TopicPartition, OffsetSpec> requests) {
        var options = withTimeoutMs(new ListOffsetsOptions());
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.timeoutMs());
        var ends = new HashMap<TopicPartition, Long>();
        ListOffsetsResult results;
        try {
            results = admin.listOffsets(requests, options);
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return ends;
        }
        for (var tp : requests.keySet()) {
            try {
                int remaining = (int) Math.max(0, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()));
                var info = await(results.partitionResult(tp), remaining);
                if (info != null && info.offset() >= 0) {
                    ends.put(tp, info.offset());
                }
            } catch (KafkaException | IllegalArgumentException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
            }
        }
        return ends;
    }

    public KafkaOperationResult addSubscription(String groupId, String topic, GroupType requestedType) {
        return withAdminClientAndCatchError(admin -> {
            ConsumerGroupDescription group;
            try {
                group = describeGroup(admin, groupId);
            } catch (GroupIdNotFoundException ex) {
                group = null;
            }
            boolean existing = group != null && group.groupState() != GroupState.DEAD;
            if (existing && requestedType != null && group.type() != requestedType) {
                return KafkaOperationResult.failed("消费组已存在，实际类型为 " + group.type() + "，所选类型为 " + requestedType);
            }
            var offsets = topicEndpointOffsets(admin, topic, OffsetSpec.earliest());
            if (!existing) {
                return initializeSubscription(groupId, topic, requestedType, offsets);
            }
            var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(Set.copyOf(offsets.keySet()));
            var options = withTimeoutMs(new ListConsumerGroupOffsetsOptions());
            var result = admin.listConsumerGroupOffsets(Map.of(groupId, spec), options);
            var committed = await(result.partitionsToOffsetAndMetadata(groupId), options.timeoutMs());
            // 明确的 null 才代表未提交。响应缺项时无法确认是否可写。
            if (!committed.keySet().containsAll(offsets.keySet())) {
                return KafkaOperationResult.failed("已提交位点响应不完整，未新增订阅");
            }
            offsets.keySet().removeIf(tp -> committed.get(tp) != null);
            if (offsets.isEmpty()) {
                return KafkaOperationResult.failed("该消费组已存在此 Topic 的订阅");
            }
            return alterOffsets(admin, groupId, offsets);
        }, KafkaOperationResult::failed);
    }

    private KafkaOperationResult initializeSubscription(String groupId, String topic, GroupType type,
                                                        Map<TopicPartition, OffsetAndMetadata> offsets) {
        var props = new Properties();
        props.setProperty(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        if (type != null) {
            props.setProperty(ConsumerConfig.GROUP_PROTOCOL_CONFIG, type.name().toLowerCase(Locale.ROOT));
        }
        // 临时成员必须在提交初始位点后退出组，不能持有这个连接。
        return withConsumerAndCatchError(consumer -> {
            consumer.subscribe(List.of(topic));
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(requestTimeoutMs());
            while (!consumer.assignment().containsAll(offsets.keySet())) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return KafkaOperationResult.failed("等待 Topic 分区分配超时，未提交初始位点");
                }
                consumer.poll(Duration.ofNanos(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(250))));
            }
            consumer.commitSync(offsets, Duration.ofMillis(requestTimeoutMs()));
            return KafkaOperationResult.ok();
        }, KafkaOperationResult::failed, props);
    }

    private Map<TopicPartition, OffsetAndMetadata> topicEndpointOffsets(Admin admin, String topic, OffsetSpec endpoint) {
        var describe = withTimeoutMs(new DescribeTopicsOptions());
        var description = await(admin.describeTopics(Set.of(topic), describe).topicNameValues().get(topic), describe.timeoutMs());
        Map<TopicPartition, OffsetSpec> requests = new LinkedHashMap<>();
        description.partitions().forEach(info -> requests.put(new TopicPartition(topic, info.partition()), endpoint));
        if (requests.isEmpty()) {
            throw new KafkaException("Missing topic partitions");
        }
        var options = withTimeoutMs(new ListOffsetsOptions());
        var positions = await(admin.listOffsets(requests, options).all(), options.timeoutMs());
        var offsets = new LinkedHashMap<TopicPartition, OffsetAndMetadata>();
        for (var tp : requests.keySet()) {
            var position = positions.get(tp);
            if (position == null || position.offset() < 0) {
                throw new KafkaException("Missing endpoint offset for " + tp);
            }
            offsets.put(tp, new OffsetAndMetadata(position.offset()));
        }
        return offsets;
    }

    public KafkaOperationResult resetOffsetToEndpoint(String groupId, String topic, OffsetSpec endpoint) {
        return withAdminClientAndCatchError(admin ->
                alterOffsets(admin, groupId, topicEndpointOffsets(admin, topic, endpoint)), KafkaOperationResult::failed);
    }

    public KafkaOperationResult resetPartitionToTargetOffset(String groupId, TopicPartition partition, long offset) {
        return withAdminClientAndCatchError(admin ->
                alterOffsets(admin, groupId, Map.of(partition, new OffsetAndMetadata(offset))), KafkaOperationResult::failed);
    }

    public KafkaOperationResult resetOffsetByTimestamp(String groupId, List<TopicPartition> partitions, long timestamp) {
        if (partitions == null || partitions.isEmpty()) {
            return KafkaOperationResult.failed("未找到该 Topic 已提交位点的分区");
        }
        return withAdminClientAndCatchError(admin -> {
            Map<TopicPartition, OffsetAndMetadata> offsets;
            try {
                offsets = TimestampOffsets.resolve(admin, partitions, timestamp, requestTimeoutMs());
            } catch (IllegalArgumentException ex) {
                return KafkaOperationResult.failed(ex.getMessage());
            }
            return alterOffsets(admin, groupId, offsets);
        }, KafkaOperationResult::failed);
    }

    private KafkaOperationResult alterOffsets(Admin admin, String groupId, Map<TopicPartition, OffsetAndMetadata> offsets) {
        var options = withTimeoutMs(new AlterConsumerGroupOffsetsOptions());
        var result = admin.alterConsumerGroupOffsets(groupId, offsets, options);
        return batch(offsets.keySet(), result::partitionResult, options.timeoutMs());
    }
}
