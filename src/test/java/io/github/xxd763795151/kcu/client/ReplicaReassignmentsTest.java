package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.ReplicaAssignment;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigsOptions;
import org.apache.kafka.clients.admin.AlterConfigsResult;
import org.apache.kafka.clients.admin.AlterPartitionReassignmentsOptions;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.apache.kafka.clients.admin.ListPartitionReassignmentsOptions;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.AlterPartitionReassignmentsResult;
import org.apache.kafka.clients.admin.AlterReplicaLogDirsOptions;
import org.apache.kafka.clients.admin.AlterReplicaLogDirsResult;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.TopicPartitionReplica;
import org.apache.kafka.common.config.ConfigResource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ReplicaReassignmentsTest {
    private final Admin admin = mock(Admin.class, RETURNS_DEEP_STUBS);
    private final Node first = new Node(1, "localhost", 9092, "rack-a");
    private final Node second = new Node(2, "localhost", 9093, "rack-b");
    private final TopicPartition partition = new TopicPartition("orders", 0);

    @Test
    void topicThrottleOnlySelectsReplicasAndLeavesBrokerRatesAlone() throws Exception {
        var description = new TopicDescription("orders", false, List.of(
            new TopicPartitionInfo(0, first, List.of(first), List.of(first))));
        when(admin.describeTopics(eq(Set.of("orders")), any(DescribeTopicsOptions.class)).allTopicNames()).thenReturn(KafkaFuture.completedFuture(Map.of("orders", description)));
        when(admin.describeCluster(any(DescribeClusterOptions.class)).nodes()).thenReturn(KafkaFuture.completedFuture(List.of(first, second)));
        when(admin.listPartitionReassignments(any(ListPartitionReassignmentsOptions.class)).reassignments()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        var row = new ReplicaAssignment.Partition();
        row.setTopic("orders");
        row.setPartition(0);
        row.setReplicas(List.of(1, 2));
        var plan = new ReplicaAssignment();
        plan.setPartitions(List.of(row));
        plan.setInterBrokerThrottle(0);
        var result = mock(AlterPartitionReassignmentsResult.class);
        when(result.values()).thenReturn(Map.of(partition, KafkaFuture.completedFuture(null)));
        when(admin.alterPartitionReassignments(anyMap(), any(AlterPartitionReassignmentsOptions.class))).thenReturn(result);
        var expected = Map.of(new ConfigResource(ConfigResource.Type.TOPIC, "orders"), List.of(
            new AlterConfigOp(new ConfigEntry("leader.replication.throttled.replicas", "0:1"), AlterConfigOp.OpType.SET),
            new AlterConfigOp(new ConfigEntry("follower.replication.throttled.replicas", "0:2"), AlterConfigOp.OpType.SET)));

        when(admin.incrementalAlterConfigs(anyMap(), any(AlterConfigsOptions.class)).all())
                .thenReturn(KafkaFuture.completedFuture(null));
        ReplicaReassignments.execute(admin, plan, 1000);

        verify(admin).incrementalAlterConfigs(argThat(expected::equals), argThat(options -> options.timeoutMs() == 1000));
        verify(admin, times(1)).incrementalAlterConfigs(anyMap(), any(AlterConfigsOptions.class));
        verify(admin).alterPartitionReassignments(argThat(changes -> changes.size() == 1 &&
            changes.get(partition).orElseThrow().targetReplicas().equals(List.of(1, 2))), argThat(options -> options.timeoutMs() == 1000));
    }

    @Test
    void cancellingReportsOnlyPartitionsThatFailed() throws Exception {
        var other = new TopicPartition("orders", 1);
        var result = mock(AlterPartitionReassignmentsResult.class);
        var error = new IllegalStateException("no reassignment");
        @SuppressWarnings("unchecked")
        KafkaFuture<Void> failed = mock(KafkaFuture.class);
        when(failed.get(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new ExecutionException(error));
        when(result.values()).thenReturn(Map.of(partition, KafkaFuture.completedFuture(null), other, failed));
        when(admin.alterPartitionReassignments(anyMap(), any(AlterPartitionReassignmentsOptions.class))).thenReturn(result);

        assertEquals(Map.of(other, error), ReplicaReassignments.cancel(admin, Set.of(partition, other), 1000));
    }

    @Test
    void missingReassignmentResultsCannotBeCountedAsAccepted() {
        var unconfirmed = new TopicPartition("orders", 1);
        var result = mock(AlterPartitionReassignmentsResult.class);
        when(result.values()).thenReturn(Map.of(partition, KafkaFuture.completedFuture(null)));
        when(admin.alterPartitionReassignments(anyMap(), any(AlterPartitionReassignmentsOptions.class))).thenReturn(result);
        var errors = ReplicaReassignments.cancel(admin, Set.of(partition, unconfirmed), 1000);
        assertEquals(Set.of(unconfirmed), errors.keySet());
    }

    @Test
    void clearingBrokerThrottlesReportsUnconfirmedBrokersAndDeletesAllThreeOverrides() {
        var result = mock(AlterConfigsResult.class);
        var accepted = new ConfigResource(ConfigResource.Type.BROKER, "1");
        when(result.values()).thenReturn(Map.of(accepted, KafkaFuture.completedFuture(null)));
        when(admin.incrementalAlterConfigs(anyMap(), any(AlterConfigsOptions.class))).thenReturn(result);
        var update = ReplicaReassignments.brokerThrottle(admin, Set.of(1, 2), null, 1000);
        assertFalse(update.success());
        assertTrue(update.message().contains("未返回结果"));
        assertFalse(update.message().contains(accepted.toString()));
        verify(admin).incrementalAlterConfigs(argThat(changes -> changes.size() == 2
                        && changes.values().stream().allMatch(ops -> ops.size() == 3 && ops.stream()
                        .allMatch(op -> op.opType() == AlterConfigOp.OpType.DELETE && op.configEntry().value() == null))),
                argThat(options -> options.timeoutMs() == 1000));
    }

    @Test
    void proposedPlacementPreservesEachPartitionsReplicationFactor() throws Exception {
        var description = new TopicDescription("orders", false, List.of(
            new TopicPartitionInfo(0, first, List.of(first), List.of(first)),
            new TopicPartitionInfo(1, second, List.of(second, first), List.of(second, first))));
        when(admin.describeCluster(any(DescribeClusterOptions.class)).nodes()).thenReturn(KafkaFuture.completedFuture(List.of(first, second)));
        when(admin.describeTopics(eq(List.of("orders")), any(DescribeTopicsOptions.class)).topicNameValues())
            .thenReturn(Map.of("orders", KafkaFuture.completedFuture(description)));

        var result = ReplicaReassignments.propose(admin, "orders", List.of(1, 2), 1000);

        assertEquals(1, result.get(partition).size());
        assertEquals(Set.of(1, 2), Set.copyOf(result.get(new TopicPartition("orders", 1))));
    }

    @Test
    void partialReassignmentMovesDirectoriesOnlyForAcceptedPartitions() throws Exception {
        var description = new TopicDescription("orders", false, List.of(
            new TopicPartitionInfo(0, first, List.of(first), List.of(first)),
            new TopicPartitionInfo(1, first, List.of(first), List.of(first))));
        when(admin.describeTopics(eq(Set.of("orders")), any(DescribeTopicsOptions.class)).allTopicNames()).thenReturn(KafkaFuture.completedFuture(Map.of("orders", description)));
        when(admin.describeCluster(any(DescribeClusterOptions.class)).nodes()).thenReturn(KafkaFuture.completedFuture(List.of(first, second)));
        when(admin.listPartitionReassignments(any(ListPartitionReassignmentsOptions.class)).reassignments()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        var plan = new ReplicaAssignment();
        plan.setPartitions(List.of(directoryMove(0), directoryMove(1)));
        var rejected = new TopicPartition("orders", 1);
        @SuppressWarnings("unchecked")
        KafkaFuture<Void> failed = mock(KafkaFuture.class);
        when(failed.get(anyLong(), eq(TimeUnit.NANOSECONDS))).thenThrow(new ExecutionException(new IllegalStateException("unavailable")));
        var result = mock(AlterPartitionReassignmentsResult.class);
        when(result.values()).thenReturn(Map.of(partition, KafkaFuture.completedFuture(null), rejected, failed));
        when(admin.alterPartitionReassignments(anyMap(), any(AlterPartitionReassignmentsOptions.class))).thenReturn(result);
        var acceptedReplica = new TopicPartitionReplica("orders", 0, 2);
        var dirResult = mock(AlterReplicaLogDirsResult.class);
        when(dirResult.values()).thenReturn(Map.of(acceptedReplica, KafkaFuture.completedFuture(null)));
        when(admin.alterReplicaLogDirs(eq(Map.of(acceptedReplica, "/data/b")), any(AlterReplicaLogDirsOptions.class)))
            .thenReturn(dirResult);

        var error = assertThrows(IllegalStateException.class, () -> ReplicaReassignments.execute(admin, plan, 30000));

        assertTrue(error.getMessage().contains(rejected.toString()));
        verify(admin).alterReplicaLogDirs(eq(Map.of(acceptedReplica, "/data/b")), any(AlterReplicaLogDirsOptions.class));
    }

    private ReplicaAssignment.Partition directoryMove(int partitionId) {
        var row = new ReplicaAssignment.Partition();
        row.setTopic("orders");
        row.setPartition(partitionId);
        row.setReplicas(List.of(1, 2));
        row.setLogDirs(List.of("any", "/data/b"));
        return row;
    }
}
