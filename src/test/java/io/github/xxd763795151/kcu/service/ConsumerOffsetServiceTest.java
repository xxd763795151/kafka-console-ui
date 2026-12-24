package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ConsumerOffsetService.Deletion;
import io.github.xxd763795151.kcu.service.impl.ConsumerOffsetServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsumerOffsetServiceTest {
    private static final String GROUP = "orders";
    private static final TopicPartition LIVE = new TopicPartition("live", 0);
    private static final TopicPartition OLD = new TopicPartition("old", 0);
    private static final GroupOffsetInput FIRST = new GroupOffsetInput("live", 0, "0");
    private static final GroupOffsetInput SECOND = new GroupOffsetInput("old", 0, Long.toString(Long.MAX_VALUE));
    private final Admin admin = mock(Admin.class);
    private final ConsumerOffsetService service = new ConsumerOffsetServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(31L);
        context.setRequestTimeoutMs(2300);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void rejectsInvalidScopeOrSnapshotBeforeContactingKafka() {
        for (var request : List.of(
                new Deletion("32", GROUP, "Classic", List.of(FIRST), GROUP),
                new Deletion("31", GROUP, "Classic", List.of(FIRST), "other"),
                new Deletion("31", " ", "Classic", List.of(FIRST), " "),
                deletion("Share", FIRST), deletion("Streams", FIRST), deletion("Classic"),
                deletion("Classic", FIRST, FIRST), deletion("Classic", new GroupOffsetInput("", 0, "0")),
                deletion("Consumer", new GroupOffsetInput("live", null, "0")),
                deletion("Consumer", new GroupOffsetInput("live", -1, "0")),
                deletion("Consumer", new GroupOffsetInput("live", 0, null)),
                deletion("Consumer", new GroupOffsetInput("live", 0, "9223372036854775808")))) {
            assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets(request));
        }
        verifyNoInteractions(admin);
    }

    @Test void changedGroupTypeBlocksSharedOffsetApi() {
        describe(GroupType.CONSUMER, GroupState.EMPTY);
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets(deletion("Classic", FIRST)));
        verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
        verify(admin, never()).deleteConsumerGroupOffsets(anyString(), anySet(), any());
    }

    @Test void activeSubscriptionOnlyBlocksItsOwnTopic() {
        describe(GroupType.CONSUMER, GroupState.STABLE);
        offsets(Set.of(LIVE, OLD), Map.of(LIVE, new OffsetAndMetadata(0), OLD, new OffsetAndMetadata(Long.MAX_VALUE),
                new TopicPartition("old", 1), new OffsetAndMetadata(3)));
        var result = deletionResult(Set.of(LIVE, OLD));
        when(result.partitionResult(LIVE)).thenReturn(failed(new GroupSubscribedToTopicException("active")));
        when(result.partitionResult(OLD)).thenReturn(KafkaFuture.completedFuture(null));

        var rows = service.deleteOffsets(deletion("Consumer", FIRST, SECOND));
        assertEquals(2, rows.size());
        assertFalse(rows.get(0).success());
        assertTrue(rows.get(0).error().contains("订阅"));
        assertEquals(new GroupOffsetResult("old", 0, SECOND.offset(), true, null), rows.get(1));
        verify(result, never()).all();
    }

    @Test void skipsChangedOffsetsAndOnlyDeletesSelectedUnchangedPartition() {
        describe(GroupType.CLASSIC, GroupState.EMPTY);
        offsets(Set.of(LIVE, OLD), Map.of(LIVE, new OffsetAndMetadata(0), OLD, new OffsetAndMetadata(5)));
        var result = deletionResult(Set.of(LIVE));
        when(result.partitionResult(LIVE)).thenReturn(KafkaFuture.completedFuture(null));
        var rows = service.deleteOffsets(deletion("Classic", SECOND, FIRST));
        assertFalse(rows.get(0).success());
        assertTrue(rows.get(0).error().contains("变化"));
        assertEquals(new GroupOffsetResult("live", 0, "0", true, null), rows.get(1));
    }

    @Test void missingAndUncommittedPartitionsNeverTriggerAnEmptyDelete() {
        describe(GroupType.CLASSIC, GroupState.EMPTY);
        var current = new HashMap<TopicPartition, OffsetAndMetadata>();
        current.put(LIVE, null);
        offsets(Set.of(LIVE, OLD), current);
        var rows = service.deleteOffsets(deletion("Classic", FIRST, SECOND));
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(row -> !row.success() && row.error().contains("跳过")));
        verify(admin, never()).deleteConsumerGroupOffsets(anyString(), anySet(), any());
    }

    @Test void reportsKafkaPermissionsAndUncertainResultPerPartition() {
        describe(GroupType.CLASSIC, GroupState.EMPTY);
        offsets(Set.of(LIVE, OLD), Map.of(LIVE, new OffsetAndMetadata(0), OLD, new OffsetAndMetadata(Long.MAX_VALUE)));
        var result = deletionResult(Set.of(LIVE, OLD));
        when(result.partitionResult(LIVE)).thenReturn(failed(GroupAuthorizationException.forGroupId(GROUP)));
        when(result.partitionResult(OLD)).thenReturn(failed(new TopicAuthorizationException(Set.of("old"))));
        var rows = service.deleteOffsets(deletion("Classic", FIRST, SECOND));
        assertTrue(rows.get(0).error().contains("DELETE"));
        assertTrue(rows.get(1).error().contains("READ"));
        when(result.partitionResult(OLD)).thenReturn(failed(new TimeoutException("timeout")));
        var timedOut = service.deleteOffsets(deletion("Classic", FIRST, SECOND)).get(1);
        assertFalse(timedOut.success());
        assertTrue(timedOut.error().contains("核对"));
    }

    private Deletion deletion(String type, GroupOffsetInput... offsets) {
        return new Deletion("31", GROUP, type, List.of(offsets), GROUP);
    }

    private void describe(GroupType type, GroupState state) {
        var group = new ConsumerGroupDescription(GROUP, false, List.of(), "", type, state,
                null, Set.of(), Optional.empty(), Optional.empty());
        var result = mock(DescribeConsumerGroupsResult.class);
        when(admin.describeConsumerGroups(eq(List.of(GROUP)), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        when(result.describedGroups()).thenReturn(Map.of(GROUP, KafkaFuture.completedFuture(group)));
    }

    private void offsets(Set<TopicPartition> targets, Map<TopicPartition, OffsetAndMetadata> current) {
        var result = mock(ListConsumerGroupOffsetsResult.class);
        var spec = new ListConsumerGroupOffsetsSpec().topicPartitions(targets);
        when(admin.listConsumerGroupOffsets(eq(Map.of(GROUP, spec)), argThat(o -> o.requireStable() && o.timeoutMs() == 2300)))
                .thenReturn(result);
        when(result.partitionsToOffsetAndMetadata(GROUP)).thenReturn(KafkaFuture.completedFuture(current));
    }

    private DeleteConsumerGroupOffsetsResult deletionResult(Set<TopicPartition> targets) {
        var result = mock(DeleteConsumerGroupOffsetsResult.class);
        when(admin.deleteConsumerGroupOffsets(eq(GROUP), eq(targets), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        return result;
    }

    private KafkaFuture<Void> failed(Exception ex) {
        var future = new KafkaFutureImpl<Void>();
        future.completeExceptionally(ex);
        return future;
    }
}
