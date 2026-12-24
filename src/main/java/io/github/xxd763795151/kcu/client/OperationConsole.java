package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.admin.ElectLeadersOptions;
import org.apache.kafka.clients.admin.ListPartitionReassignmentsOptions;
import org.apache.kafka.clients.admin.PartitionReassignment;
import org.apache.kafka.common.ElectionType;
import org.apache.kafka.common.TopicPartition;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public class OperationConsole extends KafkaConsole {
    private final TopicConsole topics;

    public OperationConsole(KafkaConfig config, TopicConsole topics) {
        super(config);
        this.topics = topics;
    }

    public KafkaOperationResult electPreferredLeader(Set<TopicPartition> partitions) {
        if (partitions.isEmpty()) {
            return KafkaOperationResult.failed("未找到待选举的分区");
        }
        return withAdminClientAndCatchError(admin -> {
            var options = withTimeoutMs(new ElectLeadersOptions());
            var result = await(admin.electLeaders(ElectionType.PREFERRED, partitions, options).partitions(), options.timeoutMs());
            Map<TopicPartition, String> failures = new LinkedHashMap<>();
            for (var tp : partitions) {
                var error = result.get(tp);
                if (error == null) {
                    failures.put(tp, "未返回结果");
                } else {
                    error.ifPresent(ex -> failures.put(tp, KafkaAdminResults.reason(ex)));
                }
            }
            return failures.isEmpty() ? KafkaOperationResult.ok()
                    : KafkaOperationResult.failed("选举失败或未确认的分区 " + failures);
        }, KafkaOperationResult::failed);
    }

    public Set<TopicPartition> getTopicPartitions(String topic) {
        Set<TopicPartition> partitions = new LinkedHashSet<>();
        for (var description : topics.getTopicList(Set.of(topic))) {
            description.partitions().forEach(info -> partitions.add(new TopicPartition(topic, info.partition())));
        }
        return partitions;
    }

    public KafkaOperationResult modifyInterBrokerThrottle(Set<Integer> brokers, long rate) {
        return brokerThrottle(brokers, Long.toString(rate));
    }

    public KafkaOperationResult clearBrokerLevelThrottles(Set<Integer> brokers) {
        return brokerThrottle(brokers, null);
    }

    private KafkaOperationResult brokerThrottle(Set<Integer> brokers, String rate) {
        return withAdminClientAndCatchError(admin ->
                ReplicaReassignments.brokerThrottle(admin, brokers, rate, requestTimeoutMs()), KafkaOperationResult::failed);
    }

    public Map<TopicPartition, PartitionReassignment> currentReassignments() {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new ListPartitionReassignmentsOptions());
            return await(admin.listPartitionReassignments(options).reassignments(), options.timeoutMs());
        });
    }

    public Map<TopicPartition, Throwable> cancelPartitionReassignments(Set<TopicPartition> partitions) {
        return withAdminClient(admin -> ReplicaReassignments.cancel(admin, partitions, requestTimeoutMs()));
    }

    public Map<TopicPartition, List<Integer>> proposedAssignments(String topic, List<Integer> brokers) {
        return withAdminClient(admin -> ReplicaReassignments.propose(admin, topic, brokers, requestTimeoutMs()));
    }
}
