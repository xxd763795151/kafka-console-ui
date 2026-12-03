package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.*;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;
import scala.Function1;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StreamsGroupServiceTest {
    private final Admin admin = mock(Admin.class);
    private final StreamsGroupService service = new StreamsGroupService(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function1<Admin, T> operation) { return operation.apply(admin); }
    };
    private final TopicPartition first = new TopicPartition("input", 0);
    private final TopicPartition second = new TopicPartition("input", 1);
    private final GroupOffsets.OffsetInput target = new GroupOffsets.OffsetInput("input", 0, "9223372036854775807");

    @BeforeEach void selectCluster() { ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig()); }
    @AfterEach void clearCluster() { ContextConfigHolder.CONTEXT_CONFIG.remove(); }

    private void describe(KafkaFuture<StreamsGroupDescription> group) {
        var result = mock(DescribeStreamsGroupsResult.class);
        when(admin.describeStreamsGroups(eq(List.of("g")), any())).thenReturn(result);
        when(result.describedGroups()).thenReturn(Map.of("g", group));
    }

    private void state(GroupState state) {
        var group = mock(StreamsGroupDescription.class);
        when(group.groupState()).thenReturn(state);
        describe(KafkaFuture.completedFuture(group));
    }

    @Test void readsStableCommittedOffsetsOfAnActiveGroup() {
        state(GroupState.STABLE);
        var result = mock(ListStreamsGroupOffsetsResult.class);
        when(admin.listStreamsGroupOffsets(anyMap(), argThat(ListStreamsGroupOffsetsOptions::requireStable))).thenReturn(result);
        var offsets = new HashMap<TopicPartition, OffsetAndMetadata>();
        offsets.put(first, new OffsetAndMetadata(Long.MAX_VALUE));
        offsets.put(second, null);
        when(result.partitionsToOffsetAndMetadata("g")).thenReturn(KafkaFuture.completedFuture(offsets));
        assertEquals(List.of(target), service.offsets("g"));
    }

    @Test void requiresExistingStreamsGroupBeforeUsingSharedOffsetProtocol() {
        var missing = new KafkaFutureImpl<StreamsGroupDescription>();
        missing.completeExceptionally(new GroupIdNotFoundException("not a Streams group"));
        describe(missing);
        assertThrows(GroupIdNotFoundException.class, () -> service.offsets("g"));
        assertThrows(GroupIdNotFoundException.class, () -> service.reset("g", List.of(target)));
        verify(admin, never()).listStreamsGroupOffsets(anyMap(), any());
        verify(admin, never()).alterStreamsGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void activeGroupCannotChangeOffsets() {
        state(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(target)));
        verify(admin, never()).alterStreamsGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void preservesPartitionResultsAndOffsetPrecision() {
        state(GroupState.EMPTY);
        var result = mock(AlterStreamsGroupOffsetsResult.class);
        when(admin.alterStreamsGroupOffsets(eq("g"), eq(Map.of(first, new OffsetAndMetadata(Long.MAX_VALUE),
                second, new OffsetAndMetadata(0L))), any())).thenReturn(result);
        when(result.partitionResult(first)).thenReturn(KafkaFuture.completedFuture(null));
        var missing = new KafkaFutureImpl<Void>();
        missing.completeExceptionally(new UnknownTopicOrPartitionException());
        when(result.partitionResult(second)).thenReturn(missing);
        assertEquals(List.of(new GroupOffsets.OffsetResult("input", 0, target.offset(), true, null),
                new GroupOffsets.OffsetResult("input", 1, "0", false, "Topic 或分区不存在")),
                service.reset("g", List.of(target, new GroupOffsets.OffsetInput("input", 1, "0"))));
    }
}
