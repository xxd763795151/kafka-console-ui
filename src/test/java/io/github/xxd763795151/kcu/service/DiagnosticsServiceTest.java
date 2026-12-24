package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.vo.StreamsTopology;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.DiagnosticsServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.KafkaStorageException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DiagnosticsServiceTest {
    private final Admin admin = mock(Admin.class);
    private final DiagnosticsService service = new DiagnosticsServiceImpl(new KafkaConfig(), mock()) {
        @Override public <T> T withAdminClient(Function<Admin, T> query) {
            return query.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.set(new ContextConfig());
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void logDirectoriesRetainHealthyReplicasDuringMigrationAndDirectoryFailure() {
        var result = mock(DescribeLogDirsResult.class);
        ContextConfigHolder.CONTEXT_CONFIG.get().setRequestTimeoutMs(2400);
        when(admin.describeLogDirs(eq(List.of(0)), argThat(options -> options.timeoutMs() == 2400)))
                .thenReturn(result);
        var partition = new TopicPartition("orders", 2);
        var current = new LogDirDescription(null, Map.of(partition, new ReplicaInfo(Long.MAX_VALUE, 0, false)),
                Long.MAX_VALUE, 0, true);
        var target = new LogDirDescription(null, Map.of(partition, new ReplicaInfo(42, Long.MAX_VALUE, true)),
                1024, 512);
        var offline = new LogDirDescription(new KafkaStorageException("offline"), Map.of());
        when(result.descriptions()).thenReturn(Map.of(0, KafkaFuture.completedFuture(
                Map.of("/c", target, "/b", offline, "/a", current))));

        var dirs = service.brokerLogDirs(0);
        assertEquals(List.of("/a", "/b", "/c"), dirs.stream().map(DiagnosticsService.LogDirectory::path).toList());
        var max = Long.toString(Long.MAX_VALUE);
        assertEquals(max, dirs.get(0).totalBytes());
        assertEquals("0", dirs.get(0).usableBytes());
        assertTrue(dirs.get(0).cordoned());
        assertEquals(List.of(new DiagnosticsService.LogReplica("orders", 2, max, "0", false)), dirs.get(0).replicas());
        assertEquals("目录离线", dirs.get(1).error());
        assertNull(dirs.get(1).usableBytes());
        assertEquals(List.of(new DiagnosticsService.LogReplica("orders", 2, "42", max, true)), dirs.get(2).replicas());
    }

    @Test void olderBrokersCanReturnReplicasWithoutVolumeCapacityOrLag() {
        var result = mock(DescribeLogDirsResult.class);
        when(admin.describeLogDirs(eq(List.of(3)), any())).thenReturn(result);
        var dir = new LogDirDescription(null, Map.of(new TopicPartition("t", 0), new ReplicaInfo(0, -1, false)));
        when(result.descriptions()).thenReturn(Map.of(3, KafkaFuture.completedFuture(Map.of("/data", dir))));

        var row = service.brokerLogDirs(3).get(0);
        assertNull(row.totalBytes());
        assertNull(row.usableBytes());
        assertNull(row.error());
        assertEquals(List.of(new DiagnosticsService.LogReplica("t", 0, "0", null, false)), row.replicas());
    }

    @Test void tieredOffsetsBatchEachSpecAndKeepUnknownZeroAndLongPrecisionDistinct() {
        var leader = new Node(1, "broker", 9092);
        var zero = new TopicPartition("orders", 0);
        var two = new TopicPartition("orders", 2);
        describePartitions(new TopicPartitionInfo(2, leader, List.of(leader), List.of(leader)),
                new TopicPartitionInfo(1, null, List.of(leader), List.of()),
                new TopicPartitionInfo(0, leader, List.of(leader), List.of(leader)));
        when(admin.listOffsets(anyMap(), any())).thenAnswer(invocation -> {
            Map<TopicPartition, OffsetSpec> requests = invocation.getArgument(0);
            assertEquals(Set.of(zero, two), requests.keySet());
            assertEquals(2400, invocation.getArgument(1, ListOffsetsOptions.class).timeoutMs());
            if (requests.values().stream().allMatch(OffsetSpec.LatestTieredSpec.class::isInstance)) {
                return new ListOffsetsResult(Map.of(zero, offset(-1), two, offset(0)));
            }
            assertTrue(requests.values().stream().allMatch(OffsetSpec.EarliestPendingUploadSpec.class::isInstance));
            return new ListOffsetsResult(Map.of(zero, offset(0), two, offset(Long.MAX_VALUE)));
        });

        var rows = service.tieredOffsets("orders");
        verify(admin, times(2)).listOffsets(anyMap(), any());
        assertEquals(List.of(0, 1, 2), rows.stream().map(DiagnosticsService.TieredPartition::partition).toList());
        assertEquals(new DiagnosticsService.TieredOffset(null, null), rows.get(0).latestTiered());
        assertEquals("0", rows.get(0).earliestPendingUpload().offset());
        assertEquals("分区无 Leader", rows.get(1).latestTiered().error());
        assertEquals("分区无 Leader", rows.get(1).earliestPendingUpload().error());
        assertEquals("0", rows.get(2).latestTiered().offset());
        assertEquals(Long.toString(Long.MAX_VALUE), rows.get(2).earliestPendingUpload().offset());
    }

    @Test void tieredOffsetFailuresAreLocalToOnePartitionAndOneSpec() {
        var leader = new Node(0, "broker", 9092);
        var zero = new TopicPartition("orders", 0);
        var one = new TopicPartition("orders", 1);
        describePartitions(new TopicPartitionInfo(0, leader, List.of(leader), List.of(leader)),
                new TopicPartitionInfo(1, leader, List.of(leader), List.of(leader)));
        var timedOut = new KafkaFutureImpl<ListOffsetsResultInfo>();
        timedOut.completeExceptionally(new TimeoutException("internal error"));
        var denied = new KafkaFutureImpl<ListOffsetsResultInfo>();
        denied.completeExceptionally(new TopicAuthorizationException(Set.of("orders")));
        when(admin.listOffsets(anyMap(), any())).thenReturn(
                new ListOffsetsResult(Map.of(zero, timedOut, one, offset(14))),
                new ListOffsetsResult(Map.of(zero, offset(21), one, denied)));

        var rows = service.tieredOffsets("orders");
        assertEquals(new DiagnosticsService.TieredOffset(null, "Kafka 请求超时"), rows.get(0).latestTiered());
        assertEquals("21", rows.get(0).earliestPendingUpload().offset());
        assertEquals("14", rows.get(1).latestTiered().offset());
        assertEquals("缺少 Topic 的 DESCRIBE 权限", rows.get(1).earliestPendingUpload().error());
    }

    @Test void unsupportedPendingUploadDoesNotHideUploadedOffset() {
        var leader = new Node(0, "broker", 9092);
        describePartitions(new TopicPartitionInfo(0, leader, List.of(leader), List.of(leader)));
        when(admin.listOffsets(anyMap(), any()))
                .thenReturn(new ListOffsetsResult(Map.of(new TopicPartition("orders", 0), offset(123))))
                .thenThrow(new UnsupportedVersionException("unsupported"));

        var row = service.tieredOffsets("orders").get(0);
        assertEquals("123", row.latestTiered().offset());
        assertEquals("Broker 不支持此位点查询", row.earliestPendingUpload().error());
    }

    @Test void allLeaderlessPartitionsNeedNoOffsetRequests() {
        describePartitions(new TopicPartitionInfo(0, null, List.of(), List.of()));
        assertEquals("分区无 Leader", service.tieredOffsets("orders").get(0).latestTiered().error());
        verify(admin, never()).listOffsets(anyMap(), any());
    }

    private void describePartitions(TopicPartitionInfo... partitions) {
        ContextConfigHolder.CONTEXT_CONFIG.get().setRequestTimeoutMs(2400);
        var described = mock(DescribeTopicsResult.class);
        when(admin.describeTopics(eq(List.of("orders")), argThat(options -> options.timeoutMs() == 2400)))
                .thenReturn(described);
        var topic = new TopicDescription("orders", false, List.of(partitions));
        when(described.topicNameValues()).thenReturn(Map.of("orders", KafkaFuture.completedFuture(topic)));
    }

    private static KafkaFuture<ListOffsetsResultInfo> offset(long offset) {
        return KafkaFuture.completedFuture(new ListOffsetsResultInfo(offset, -1L, Optional.empty()));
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
        when(admin.describeStreamsGroups(eq(List.of("group")), argThat(o -> !o.includeTopologyDescription()))).thenReturn(result);
        when(result.describedGroups()).thenReturn(Map.of("group", KafkaFuture.completedFuture(group)));

        var row = service.members("group", GroupType.STREAMS).get(0);
        assertEquals("streams-instance-1", row.instanceId());
        assertEquals(new DiagnosticsService.Tasks(List.of("a:0"), List.of("b:1"), List.of("c:2")), row.tasks());
        assertEquals(new DiagnosticsService.Tasks(List.of("c:2"), List.of("a:0"), List.of("b:1")), row.targetTasks());
    }

    @Test void streamsTopologyIncludesNodesEdgesAndGlobalStores() {
        var source = new StreamsGroupTopologyDescription.Source("input", Set.of("b", "a"), Set.of("process"), Set.of());
        var processor = new StreamsGroupTopologyDescription.Processor("process", Set.of("counts"), Set.of("output"), Set.of("input"));
        var sink = new StreamsGroupTopologyDescription.Sink("output", Optional.empty(), Set.of(), Set.of("process"));
        var sub = new StreamsGroupTopologyDescription.Subtopology("0", List.of(source, processor, sink));
        var globalSource = new StreamsGroupTopologyDescription.Source("updates", Set.of("changes"), Set.of("update"), Set.of());
        var globalProcessor = new StreamsGroupTopologyDescription.Processor("update", Set.of("lookup"), Set.of(), Set.of("updates"));
        var store = new StreamsGroupTopologyDescription.GlobalStore(globalSource, globalProcessor);
        var description = new StreamsGroupTopologyDescription(List.of(sub), List.of(store));
        var topology = queryTopology(StreamsGroupTopologyDescriptionStatus.AVAILABLE, Optional.of(description));

        assertEquals(StreamsGroupTopologyDescriptionStatus.AVAILABLE, topology.status());
        assertEquals("0", topology.subtopologies().get(0).id());
        assertEquals(List.of(
                new StreamsTopology.Node("input", "Source", List.of("a", "b"), List.of(), List.of(), List.of("process")),
                new StreamsTopology.Node("process", "Processor", List.of(), List.of("counts"), List.of("input"), List.of("output")),
                new StreamsTopology.Node("output", "Sink", List.of(), List.of(), List.of("process"), List.of())),
                topology.subtopologies().get(0).nodes());
        assertEquals(List.of("changes"), topology.globalStores().get(0).source().topics());
        assertEquals(List.of("lookup"), topology.globalStores().get(0).processor().stores());
    }

    @ParameterizedTest
    @EnumSource(value = StreamsGroupTopologyDescriptionStatus.class, names = {"NOT_STORED", "ERROR", "NOT_REQUESTED"})
    void streamsTopologyPreservesStatusWhenDescriptionIsMissing(StreamsGroupTopologyDescriptionStatus status) {
        assertEquals(new StreamsTopology(status, List.of(), List.of()), queryTopology(status, Optional.empty()));
    }

    private StreamsTopology queryTopology(StreamsGroupTopologyDescriptionStatus status, Optional<StreamsGroupTopologyDescription> topology) {
        var group = mock(StreamsGroupDescription.class);
        when(group.topologyDescriptionStatus()).thenReturn(status);
        when(group.topologyDescription()).thenReturn(topology);
        var result = mock(DescribeStreamsGroupsResult.class);
        when(result.describedGroups()).thenReturn(Map.of("group", KafkaFuture.completedFuture(group)));
        when(admin.describeStreamsGroups(eq(List.of("group")), argThat(DescribeStreamsGroupsOptions::includeTopologyDescription)))
                .thenReturn(result);
        return service.streamsTopology("group");
    }
}
