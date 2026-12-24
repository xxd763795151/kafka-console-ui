package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.*;
import java.util.function.Function;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.*;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsumerConsoleTest {
    private final Admin admin = mock();
    private final TopicPartition first = new TopicPartition("orders", 0);
    private final TopicPartition second = new TopicPartition("orders", 1);
    private final ConsumerConsole groups = new ConsumerConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setRequestTimeoutMs(1400);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearContext() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void emptySelectionNeverListsAllGroups() {
        assertTrue(groups.getConsumerGroupList(Set.of()).isEmpty());
        assertFalse(groups.deleteConsumerGroups(List.of()).success());
        assertFalse(groups.resetOffsetByTimestamp("reader", null, 100).success());
        verifyNoInteractions(admin);
    }

    @Test void rejectedGroupDescriptionCannotInitializeASubscription() {
        var denied = new KafkaFutureImpl<ConsumerGroupDescription>();
        denied.completeExceptionally(GroupAuthorizationException.forGroupId("reader"));
        describe(denied);
        var result = groups.addSubscription("reader", "orders", GroupType.CLASSIC);
        assertFalse(result.success());
        assertTrue(result.message().contains("拒绝授权"));
        verify(admin, only()).describeConsumerGroups(eq(Set.of("reader")), any());
    }

    @Test void incompatibleGroupTypeStopsBeforeLookingUpOffsets() {
        existing();
        var result = groups.addSubscription("reader", "orders", GroupType.CONSUMER);
        assertFalse(result.success());
        assertTrue(result.message().contains("实际类型"));
        verify(admin, only()).describeConsumerGroups(eq(Set.of("reader")), any());
    }

    @Test void distinguishesMissingPartitionFromExplicitNullAndKeepsZeroCommit() {
        existing();
        endpoints(Map.of(first, offset(0), second, offset(7)));
        var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(Set.of(first, second));
        var commits = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(eq(Map.of("reader", spec)), argThat(o -> o.timeoutMs() == 1400))).thenReturn(commits);
        Map<TopicPartition, OffsetAndMetadata> incomplete = Map.of(first, new OffsetAndMetadata(0));
        var complete = new HashMap<>(incomplete);
        complete.put(second, null);
        when(commits.partitionsToOffsetAndMetadata("reader")).thenReturn(KafkaFuture.completedFuture(incomplete),
                KafkaFuture.completedFuture(complete));
        var missing = groups.addSubscription("reader", "orders", null);
        assertFalse(missing.success());
        assertTrue(missing.message().contains("不完整"));
        verify(admin, never()).alterConsumerGroupOffsets(any(), anyMap(), any());
        var written = mock(AlterConsumerGroupOffsetsResult.class);
        when(admin.alterConsumerGroupOffsets(eq("reader"), eq(Map.of(second, new OffsetAndMetadata(7))),
                argThat(o -> o.timeoutMs() == 1400))).thenReturn(written);
        when(written.partitionResult(second)).thenReturn(KafkaFuture.completedFuture(null));
        assertTrue(groups.addSubscription("reader", "orders", GroupType.CLASSIC).success());
        verify(written, only()).partitionResult(second);
    }

    @Test void partialEndpointLookupDoesNotWriteAnyOffsets() {
        endpoints(Map.of(first, offset(20)));
        assertFalse(groups.resetOffsetToEndpoint("reader", "orders", OffsetSpec.latest()).success());
        verify(admin, never()).alterConsumerGroupOffsets(any(), anyMap(), any());
    }

    @Test void partialResetNamesOnlyFailedPartitionsAndDoesNotRetry() {
        endpoints(Map.of(first, offset(20), second, offset(0)));
        var written = mock(AlterConsumerGroupOffsetsResult.class);
        var denied = new KafkaFutureImpl<Void>();
        denied.completeExceptionally(GroupAuthorizationException.forGroupId("reader"));
        when(written.partitionResult(first)).thenReturn(KafkaFuture.completedFuture(null));
        when(written.partitionResult(second)).thenReturn(denied);
        when(admin.alterConsumerGroupOffsets(eq("reader"), anyMap(), any())).thenReturn(written);
        var result = groups.resetOffsetToEndpoint("reader", "orders", OffsetSpec.latest());
        assertFalse(result.success());
        assertTrue(result.message().contains("orders-1=Kafka 拒绝授权"));
        assertFalse(result.message().contains("orders-0"));
        verify(admin).alterConsumerGroupOffsets(eq("reader"),
                eq(Map.of(first, new OffsetAndMetadata(20), second, new OffsetAndMetadata(0))), any());
    }

    @Test void partialEndOffsetFailurePreservesProgressAndAssignments() {
        var group = existing();
        var member = mock(MemberDescription.class);
        when(member.assignment()).thenReturn(new MemberAssignment(Set.of(first)));
        when(member.clientId()).thenReturn("client");
        when(group.members()).thenReturn(List.of(member));
        var commits = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(eq("reader"), any())).thenReturn(commits);
        when(commits.partitionsToOffsetAndMetadata()).thenReturn(KafkaFuture.completedFuture(
                Map.of(first, new OffsetAndMetadata(3), second, new OffsetAndMetadata(5))));
        var failed = new KafkaFutureImpl<ListOffsetsResultInfo>();
        failed.completeExceptionally(new TimeoutException());
        when(admin.listOffsets(anyMap(), any())).thenReturn(new ListOffsetsResult(Map.of(first, offset(8), second, failed)));
        var details = groups.getConsumerDetail("reader");
        assertEquals(2, details.size());
        for (var detail : details) {
            if (detail.topicPartition().equals(first)) {
                assertEquals(5, detail.lag());
                assertEquals("client", detail.clientId());
            } else {
                assertEquals(5, detail.consumerOffset());
                assertEquals(-1, detail.lag());
            }
        }
    }

    private void describe(KafkaFuture<ConsumerGroupDescription> group) {
        var description = mock(DescribeConsumerGroupsResult.class);
        when(admin.describeConsumerGroups(eq(Set.of("reader")), argThat(o -> o.timeoutMs() == 1400))).thenReturn(description);
        when(description.describedGroups()).thenReturn(Map.of("reader", group));
    }

    private ConsumerGroupDescription existing() {
        var group = mock(ConsumerGroupDescription.class);
        when(group.groupId()).thenReturn("reader");
        when(group.groupState()).thenReturn(GroupState.EMPTY);
        when(group.type()).thenReturn(GroupType.CLASSIC);
        describe(KafkaFuture.completedFuture(group));
        return group;
    }

    private void endpoints(Map<TopicPartition, KafkaFuture<ListOffsetsResultInfo>> positions) {
        var result = mock(DescribeTopicsResult.class);
        var node = new Node(1, "localhost", 9092);
        var partitions = List.of(new TopicPartitionInfo(0, node, List.of(node), List.of(node)),
                new TopicPartitionInfo(1, node, List.of(node), List.of(node)));
        when(admin.describeTopics(eq(Set.of("orders")), any(DescribeTopicsOptions.class))).thenReturn(result);
        when(result.topicNameValues()).thenReturn(Map.of("orders",
                KafkaFuture.completedFuture(new TopicDescription("orders", false, partitions))));
        when(admin.listOffsets(anyMap(), argThat(o -> o.timeoutMs() == 1400))).thenReturn(new ListOffsetsResult(positions));
    }

    private static KafkaFuture<ListOffsetsResultInfo> offset(long value) {
        return KafkaFuture.completedFuture(new ListOffsetsResultInfo(value, -1L, Optional.empty()));
    }
}
