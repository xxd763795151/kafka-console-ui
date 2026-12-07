package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import scala.Function1;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiagnosticsServiceTest {
    private final Admin admin = mock(Admin.class);
    private final DiagnosticsService service = new DiagnosticsService(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function1<Admin, T> query) {
            return query.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig());
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void groupDeniedDuringDescribeDoesNotHideEmptyOrOtherGroups() {
        var listed = mock(ListGroupsResult.class);
        when(admin.listGroups(any(ListGroupsOptions.class))).thenReturn(listed);
        var groups = List.of(
                new GroupListing("allowed", Optional.of(GroupType.SHARE), "share", Optional.of(GroupState.EMPTY)),
                new GroupListing("denied", Optional.of(GroupType.SHARE), "share", Optional.of(GroupState.STABLE)));
        when(listed.valid()).thenReturn(KafkaFuture.completedFuture(groups));
        when(listed.errors()).thenReturn(KafkaFuture.completedFuture(List.of()));
        var described = mock(DescribeShareGroupsResult.class);
        when(admin.describeShareGroups(eq(List.of("allowed", "denied")), any())).thenReturn(described);
        var denied = new KafkaFutureImpl<ShareGroupDescription>();
        denied.completeExceptionally(new GroupAuthorizationException("denied"));
        var empty = mock(ShareGroupDescription.class);
        when(empty.members()).thenReturn(List.of());
        when(described.describedGroups()).thenReturn(Map.of("denied", denied, "allowed", KafkaFuture.completedFuture(empty)));

        var rows = service.groups(null, Set.of(), null).list();
        assertEquals(2, rows.size());
        assertEquals(0, rows.get(0).members());
        assertNull(rows.get(0).error());
        assertNull(rows.get(1).members());
        assertEquals("Kafka 拒绝授权", rows.get(1).error());
    }

    @Test void shareOffsetsPreserveMissingValueAndLongPrecision() {
        var result = mock(ListShareGroupOffsetsResult.class);
        when(admin.listShareGroupOffsets(anyMap(), any())).thenReturn(result);
        Map<TopicPartition, SharePartitionOffsetInfo> partitions = new HashMap<>();
        partitions.put(new TopicPartition("input", 1), null);
        partitions.put(new TopicPartition("input", 0), new SharePartitionOffsetInfo(Long.MAX_VALUE, Optional.empty(), Optional.empty()));
        when(result.partitionsToOffsetInfo("group")).thenReturn(KafkaFuture.completedFuture(partitions));

        assertEquals(List.of(new DiagnosticsService.ShareOffset("input", 0, Long.toString(Long.MAX_VALUE)),
                new DiagnosticsService.ShareOffset("input", 1, null)), service.shareOffsets("group"));
    }

    @Test void streamsCurrentAndTargetTasksKeepTheirRoles() {
        var active = List.of(new StreamsGroupMemberAssignment.TaskIds("a", List.of(0)));
        var standby = List.of(new StreamsGroupMemberAssignment.TaskIds("b", List.of(1)));
        var warmup = List.of(new StreamsGroupMemberAssignment.TaskIds("c", List.of(2)));
        var member = mock(StreamsGroupMemberDescription.class);
        when(member.instanceId()).thenReturn(Optional.of("streams-instance-1"));
        when(member.assignment()).thenReturn(new StreamsGroupMemberAssignment(active, standby, warmup));
        when(member.targetAssignment()).thenReturn(new StreamsGroupMemberAssignment(warmup, active, standby));
        var group = mock(StreamsGroupDescription.class);
        when(group.members()).thenReturn(List.of(member));
        var result = mock(DescribeStreamsGroupsResult.class);
        when(admin.describeStreamsGroups(eq(List.of("group")), any())).thenReturn(result);
        when(result.describedGroups()).thenReturn(Map.of("group", KafkaFuture.completedFuture(group)));

        var row = service.members("group", GroupType.STREAMS).get(0);
        assertEquals("streams-instance-1", row.instanceId());
        assertEquals(new DiagnosticsService.Tasks(List.of("a:0"), List.of("b:1"), List.of("c:2")), row.tasks());
        assertEquals(new DiagnosticsService.Tasks(List.of("c:2"), List.of("a:0"), List.of("b:1")), row.targetTasks());
    }
}
