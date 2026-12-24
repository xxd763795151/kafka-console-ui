package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.StreamsGroupServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.*;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.GroupNotEmptyException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class StreamsGroupServiceTest {
    private final Admin admin = mock(Admin.class);
    private final StreamsGroupService service = new StreamsGroupServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) { return operation.apply(admin); }
    };
    private final TopicPartition first = new TopicPartition("input", 0);
    private final TopicPartition second = new TopicPartition("input", 1);
    private final GroupOffsetInput target = new GroupOffsetInput("input", 0, "9223372036854775807");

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

    @Test void requiresExistingStreamsGroupBeforeUsingSharedProtocols() {
        var missing = new KafkaFutureImpl<StreamsGroupDescription>();
        missing.completeExceptionally(new GroupIdNotFoundException("not a Streams group"));
        describe(missing);
        assertThrows(GroupIdNotFoundException.class, () -> service.offsets("g"));
        assertThrows(GroupIdNotFoundException.class, () -> service.reset("g", List.of(target)));
        assertThrows(GroupIdNotFoundException.class, () -> service.deleteGroup("g"));
        assertThrows(GroupIdNotFoundException.class, () -> service.assignor("g"));
        assertThrows(GroupIdNotFoundException.class, () -> service.changeAssignor("g", "sticky", AlterConfigOp.OpType.SET));
        verify(admin, never()).listStreamsGroupOffsets(anyMap(), any());
        verify(admin, never()).alterStreamsGroupOffsets(anyString(), anyMap(), any());
        verify(admin, never()).deleteStreamsGroups(anyCollection(), any());
        verify(admin, never()).describeConfigs(anyCollection(), any());
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
    }

    @Test void keepsConfiguredValueSeparateFromCoordinatorsNextAssignor() {
        var group = mock(StreamsGroupDescription.class);
        when(group.assignorName()).thenReturn(Optional.of("sticky"));
        describe(KafkaFuture.completedFuture(group));
        var resource = new ConfigResource(ConfigResource.Type.GROUP, "g");
        var result = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(eq(List.of(resource)), any())).thenReturn(result);
        var entry = new ConfigEntry("streams.assignor.name", "custom", ConfigEntry.ConfigSource.DYNAMIC_GROUP_CONFIG,
                false, false, List.of(), ConfigEntry.ConfigType.STRING, null);
        when(result.values()).thenReturn(Map.of(resource, KafkaFuture.completedFuture(new Config(List.of(entry)))));
        assertEquals(new StreamsGroupService.AssignorConfig("custom", "DYNAMIC_GROUP_CONFIG", true, true, "sticky"),
                service.assignor("g"));
    }

    @Test void missingAssignorSettingPreventsAlterOnOlderBroker() {
        state(GroupState.STABLE);
        var resource = new ConfigResource(ConfigResource.Type.GROUP, "g");
        var result = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(eq(List.of(resource)), any())).thenReturn(result);
        when(result.values()).thenReturn(Map.of(resource, KafkaFuture.completedFuture(new Config(List.of()))));
        assertThrows(IllegalArgumentException.class, () -> service.assignor("g"));
        assertThrows(IllegalArgumentException.class, () -> service.changeAssignor("g", null, AlterConfigOp.OpType.DELETE));
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
    }

    @Test void activeGroupCannotChangeOffsetsOrBeDeleted() {
        state(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(target)));
        assertThrows(IllegalArgumentException.class, () -> service.deleteGroup("g"));
        verify(admin, never()).alterStreamsGroupOffsets(anyString(), anyMap(), any());
        verify(admin, never()).deleteStreamsGroups(anyCollection(), any());
    }

    @Test void propagatesBrokerRejectionIfMemberRejoinsBeforeDeletion() {
        state(GroupState.EMPTY);
        var result = mock(DeleteStreamsGroupsResult.class);
        when(admin.deleteStreamsGroups(eq(List.of("g")), any())).thenReturn(result);
        var rejected = new KafkaFutureImpl<Void>();
        rejected.completeExceptionally(new GroupNotEmptyException("member rejoined"));
        when(result.deletedGroups()).thenReturn(Map.of("g", rejected));
        assertThrows(GroupNotEmptyException.class, () -> service.deleteGroup("g"));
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
        assertEquals(List.of(new GroupOffsetResult("input", 0, target.offset(), true, null),
                new GroupOffsetResult("input", 1, "0", false, "Topic 或分区不存在")),
                service.reset("g", List.of(target, new GroupOffsetInput("input", 1, "0"))));
    }
}
