package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupNotEmptyException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;
import scala.Function1;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ShareGroupServiceTest {
    private final Admin admin = mock(Admin.class);
    private final ShareGroupService service = new ShareGroupService(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function1<Admin, T> operation) { return operation.apply(admin); }
    };

    @BeforeEach void selectCluster() { ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig()); }
    @AfterEach void clearCluster() { ContextConfigHolder.CONTEXT_CONFIG.remove(); }

    private void groupState(GroupState state) {
        var groups = mock(DescribeShareGroupsResult.class);
        when(admin.describeShareGroups(eq(List.of("g")), any())).thenReturn(groups);
        var group = mock(ShareGroupDescription.class);
        when(group.groupState()).thenReturn(state);
        when(groups.describedGroups()).thenReturn(Map.of("g", KafkaFuture.completedFuture(group)));
    }

    @Test void validatesAllTargetsBeforeWriting() {
        var p = new ShareGroupService.OffsetInput("t", 0, "9223372036854775807");
        assertEquals(Long.MAX_VALUE, ShareGroupService.parseOffsets(List.of(p)).get(new TopicPartition("t", 0)));
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(p, p)));
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(p,
                new ShareGroupService.OffsetInput("t", 1, "9223372036854775808"))));
        verifyNoInteractions(admin);
    }

    @Test void activeGroupCannotReset() {
        groupState(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.reset("g", List.of(new ShareGroupService.OffsetInput("t", 0, "0"))));
        verify(admin, never()).alterShareGroupOffsets(anyString(), anyMap(), any());
    }

    @Test void keepsSuccessfulPartitionsWhenAnotherPartitionFails() {
        groupState(GroupState.EMPTY);
        var result = mock(AlterShareGroupOffsetsResult.class);
        when(admin.alterShareGroupOffsets(eq("g"), anyMap(), any())).thenReturn(result);
        when(result.partitionResult(new TopicPartition("t", 0))).thenReturn(KafkaFuture.completedFuture(null));
        var failure = new KafkaFutureImpl<Void>();
        failure.completeExceptionally(new UnknownTopicOrPartitionException());
        when(result.partitionResult(new TopicPartition("t", 1))).thenReturn(failure);
        var rows = service.reset("g", List.of(new ShareGroupService.OffsetInput("t", 0, "1"),
                new ShareGroupService.OffsetInput("t", 1, "2")));
        assertTrue(rows.get(0).success());
        assertFalse(rows.get(1).success());
        assertEquals("Topic 或分区不存在", rows.get(1).error());
    }

    @Test void rejectsEmptyOrMalformedTopicSelectionBeforeWriting() {
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of()));
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a", " ")));
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a", "a")));
        verifyNoInteractions(admin);
    }

    @Test void activeGroupRejectsBothDeletes() {
        groupState(GroupState.STABLE);
        assertThrows(IllegalArgumentException.class, () -> service.deleteOffsets("g", List.of("a")));
        assertThrows(IllegalArgumentException.class, () -> service.deleteGroup("g"));
        verify(admin, never()).deleteShareGroupOffsets(anyString(), anySet(), any());
        verify(admin, never()).deleteShareGroups(anyCollection(), any());
    }

    @Test void reportsEveryRequestedTopicOnPartialDeletion() {
        groupState(GroupState.EMPTY);
        var result = mock(DeleteShareGroupOffsetsResult.class);
        when(admin.deleteShareGroupOffsets(eq("g"), eq(Set.of("missing", "a")), any())).thenReturn(result);
        var missing = new KafkaFutureImpl<Void>();
        missing.completeExceptionally(new UnknownTopicOrPartitionException());
        when(result.topicResult("missing")).thenReturn(missing);
        when(result.topicResult("a")).thenReturn(KafkaFuture.completedFuture(null));
        assertEquals(List.of(new ShareGroupService.TopicResult("missing", false, "Topic 不存在或该组没有可删除的位点"),
                new ShareGroupService.TopicResult("a", true, null)), service.deleteOffsets("g", List.of("missing", "a")));
    }

    @Test void propagatesBrokerRefusalIfMemberJoinsAfterEmptyCheck() {
        groupState(GroupState.EMPTY);
        var result = mock(DeleteShareGroupsResult.class);
        when(admin.deleteShareGroups(eq(List.of("g")), any())).thenReturn(result);
        var rejected = new KafkaFutureImpl<Void>();
        rejected.completeExceptionally(new GroupNotEmptyException("group has members"));
        when(result.deletedGroups()).thenReturn(Map.of("g", rejected));
        assertThrows(GroupNotEmptyException.class, () -> service.deleteGroup("g"));
    }
}
