package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.ElectionType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TopicConsoleTest {
    private final KafkaConfig config = new KafkaConfig();
    private final Admin admin = mock();
    private final TopicPartition first = new TopicPartition("orders", 0);
    private final TopicPartition other = new TopicPartition("orders", 1);
    private final TopicConsole topics = new TopicConsole(config) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };
    private final OperationConsole operations = new OperationConsole(config, topics) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setRequestTimeoutMs(2300);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearContext() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void distinguishesEmptyNamesFromFailedOrIncompleteLookups() {
        var listing = mock(ListTopicsResult.class);
        when(admin.listTopics(argThat(o -> !o.shouldListInternal() && o.timeoutMs() == 2300))).thenReturn(listing);
        var denied = new KafkaFutureImpl<Set<String>>();
        denied.completeExceptionally(new ClusterAuthorizationException("private-error"));
        when(listing.names()).thenReturn(KafkaFuture.completedFuture(Set.of()), denied);
        assertTrue(topics.getTopicNameList(false).isEmpty());
        assertThrows(ClusterAuthorizationException.class, () -> topics.getTopicNameList(false));
        assertTrue(topics.getTopicList(Set.of()).isEmpty());
        var result = mock(DescribeTopicsResult.class);
        when(admin.describeTopics(eq(Set.of("orders")), argThat((DescribeTopicsOptions o) -> o.timeoutMs() == 2300)))
                .thenReturn(result);
        when(result.allTopicNames()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        assertThrows(KafkaException.class, () -> topics.getTopicList(Set.of("orders")));
    }

    @Test void deleteReportsOnlyMissingAndRejectedTopicsWithoutQuotaRetries() {
        var request = List.of("accepted", "denied", "missing");
        var deletion = mock(DeleteTopicsResult.class);
        when(admin.deleteTopics(eq(request), argThat(o -> !o.shouldRetryOnQuotaViolation() && o.timeoutMs() == 2300)))
                .thenReturn(deletion);
        var denied = new KafkaFutureImpl<Void>();
        denied.completeExceptionally(new ClusterAuthorizationException("private-error"));
        when(deletion.topicNameValues()).thenReturn(Map.of("accepted", KafkaFuture.completedFuture(null), "denied", denied));
        var result = topics.deleteTopics(request);
        assertFalse(result.success());
        assertTrue(result.message().contains("denied=Kafka 拒绝授权"));
        assertTrue(result.message().contains("missing"));
        assertFalse(result.message().contains("accepted"));
        assertFalse(result.message().contains("private-error"));
    }

    @Test void explicitThrottleTargetsReplicasOnceAndRejectsUnknownPartitionsBeforeWriting() {
        var broker = new Node(7, "broker", 9092);
        var info = new TopicPartitionInfo(1, broker, List.of(broker), List.of(broker));
        var descriptions = mock(DescribeTopicsResult.class);
        when(admin.describeTopics(eq(Set.of("orders")), any(DescribeTopicsOptions.class))).thenReturn(descriptions);
        when(descriptions.allTopicNames()).thenReturn(KafkaFuture.completedFuture(
                Map.of("orders", new TopicDescription("orders", false, List.of(info)))));
        assertFalse(topics.configThrottle("orders", List.of(1, 2)).success());
        assertFalse(topics.configThrottle("orders", List.of()).success());
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
        var changes = mock(AlterConfigsResult.class);
        when(changes.all()).thenReturn(KafkaFuture.completedFuture(null));
        var resource = new ConfigResource(ConfigResource.Type.TOPIC, "orders");
        when(admin.incrementalAlterConfigs(argThat(m -> m.size() == 1 && m.get(resource).size() == 2
                && m.get(resource).stream().allMatch(op -> op.opType() == AlterConfigOp.OpType.SET
                && "1:7".equals(op.configEntry().value()))), argThat(o -> o.timeoutMs() == 2300))).thenReturn(changes);
        assertTrue(topics.configThrottle("orders", List.of(1, 1)).success());
    }

    @Test void globalAndClearedThrottlesDoNotDescribePartitions() {
        var result = mock(AlterConfigsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.incrementalAlterConfigs(anyMap(), any())).thenReturn(result);
        assertTrue(topics.configThrottle("orders", List.of(-1)).success());
        assertTrue(topics.clearThrottle("orders").success());
        verify(admin).incrementalAlterConfigs(argThat(m -> m.values().iterator().next().stream()
                .allMatch(op -> "*".equals(op.configEntry().value()))), any());
        verify(admin).incrementalAlterConfigs(argThat(m -> m.values().iterator().next().stream()
                .allMatch(op -> op.opType() == AlterConfigOp.OpType.DELETE && op.configEntry().value() == null)), any());
        verifyNoMoreInteractions(admin);
    }

    @Test void preferredLeaderElectionDoesNotHidePartialFailureOrBroadenAnEmptySelection() {
        assertFalse(operations.electPreferredLeader(Set.of()).success());
        verifyNoInteractions(admin);
        var result = mock(ElectLeadersResult.class);
        var request = Set.of(first, other);
        when(admin.electLeaders(eq(ElectionType.PREFERRED), eq(request), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        when(result.partitions()).thenReturn(KafkaFuture.completedFuture(
                Map.of(first, Optional.empty(), other, Optional.of(new TimeoutException("private-error")))));
        var election = operations.electPreferredLeader(request);
        assertFalse(election.success());
        assertTrue(election.message().contains("orders-1=Kafka 请求超时"));
        assertFalse(election.message().contains("orders-0"));
    }

    @Test void unavailableReassignmentListIsNotReportedAsIdle() {
        var result = mock(ListPartitionReassignmentsResult.class);
        var denied = new KafkaFutureImpl<Map<TopicPartition, PartitionReassignment>>();
        denied.completeExceptionally(new ClusterAuthorizationException("denied"));
        when(admin.listPartitionReassignments(argThat((ListPartitionReassignmentsOptions o) -> o.timeoutMs() == 2300))).thenReturn(result);
        when(result.reassignments()).thenReturn(denied);
        assertThrows(ClusterAuthorizationException.class, operations::currentReassignments);
    }

    @Test void deleteRecordsKeepsSuccessfulWatermarksSeparateFromFailures() {
        var messages = new MessageConsole(config) {
            @Override public <T> T withAdminClient(Function<Admin, T> operation) {
                return operation.apply(admin);
            }
        };
        var request = Map.of(first, RecordsToDelete.beforeOffset(10), other, RecordsToDelete.beforeOffset(5));
        var result = mock(DeleteRecordsResult.class);
        when(admin.deleteRecords(eq(request), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        var failed = new KafkaFutureImpl<DeletedRecords>();
        failed.completeExceptionally(new TimeoutException("private-error"));
        when(result.lowWatermarks()).thenReturn(Map.of(first, KafkaFuture.completedFuture(new DeletedRecords(10)), other, failed));
        var deletion = messages.delete(request);
        assertFalse(deletion.success());
        assertTrue(deletion.message().contains("orders-1=Kafka 请求超时"));
        assertFalse(deletion.message().contains("orders-0"));
    }
}
