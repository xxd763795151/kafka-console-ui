package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.BrokerNode;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.BrokerAdminService.UnregisterBrokerPreviewRequest;
import io.github.xxd763795151.kcu.service.BrokerAdminService.UnregisterBrokerRequest;
import io.github.xxd763795151.kcu.service.impl.BrokerAdminServiceImpl;
import io.github.xxd763795151.kcu.client.ClusterConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class BrokerAdminServiceTest {
    private static final String CLUSTER_ID = "kcu-cluster-44-01";
    private static final Node BROKER_0_FENCED = new Node(0, "127.0.0.1", 9090, "rack-a", true);
    private static final Node BROKER_1_ONLINE = new Node(1, "127.0.0.1", 9092, "rack-a", false);
    private static final Node BROKER_2_ONLINE = new Node(2, "127.0.0.1", 9094, "rack-b", false);
    private static final Node BROKER_3_FENCED = new Node(3, "127.0.0.1", 9096, "rack-c", true);
    private static final Node BROKER_3_ONLINE = new Node(3, "127.0.0.1", 9096, "rack-c", false);

    private final Admin admin = mock(Admin.class);
    private final ClusterConsole console = new ClusterConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> f) {
            return f.apply(admin);
        }
    };
    private final ClusterRoleRelationService clusterRoles = mock();
    private final BrokerAdminService service = new BrokerAdminServiceImpl(new KafkaConfig(), clusterRoles) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(42L);
        context.setRequestTimeoutMs(3000);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
        CredentialsContext.remove();
    }

    private static <T> KafkaFuture<T> failed(Exception error) {
        var future = new KafkaFutureImpl<T>();
        future.completeExceptionally(error);
        return future;
    }

    private static DescribeClusterResult clusterResult(String clusterId, Node controller, Node... nodes) {
        var result = mock(DescribeClusterResult.class);
        when(result.clusterId()).thenReturn(KafkaFuture.completedFuture(clusterId));
        when(result.nodes()).thenReturn(KafkaFuture.completedFuture(List.of(nodes)));
        when(result.controller()).thenReturn(KafkaFuture.completedFuture(controller));
        return result;
    }

    private static DescribeClusterResult failedClusterResult(Exception error) {
        var result = mock(DescribeClusterResult.class);
        when(result.clusterId()).thenReturn(failed(error));
        when(result.nodes()).thenReturn(failed(error));
        when(result.controller()).thenReturn(failed(error));
        return result;
    }

    private void stubReassignments(Map<TopicPartition, PartitionReassignment> map) {
        var result = mock(ListPartitionReassignmentsResult.class);
        when(result.reassignments()).thenReturn(KafkaFuture.completedFuture(map));
        when(admin.listPartitionReassignments(any(ListPartitionReassignmentsOptions.class))).thenReturn(result);
    }

    private void stubTopics(Map<String, TopicDescription> descriptions) {
        var listResult = mock(ListTopicsResult.class);
        when(listResult.names()).thenReturn(KafkaFuture.completedFuture(new LinkedHashSet<>(descriptions.keySet())));
        when(admin.listTopics(any(ListTopicsOptions.class))).thenReturn(listResult);

        var describeResult = mock(DescribeTopicsResult.class);
        Map<String, KafkaFuture<TopicDescription>> futures = new LinkedHashMap<>();
        descriptions.forEach((name, desc) -> futures.put(name, KafkaFuture.completedFuture(desc)));
        when(describeResult.topicNameValues()).thenReturn(futures);
        when(admin.describeTopics(anyCollection(), any(DescribeTopicsOptions.class))).thenReturn(describeResult);
    }

    private void stubQuorumVoters(Integer... voterIds) {
        var quorum = mock(QuorumInfo.class);
        List<QuorumInfo.ReplicaState> voters = Arrays.stream(voterIds).map(id -> {
            var state = mock(QuorumInfo.ReplicaState.class);
            when(state.replicaId()).thenReturn(id);
            return state;
        }).toList();
        when(quorum.voters()).thenReturn(voters);
        var result = mock(DescribeMetadataQuorumResult.class);
        when(result.quorumInfo()).thenReturn(KafkaFuture.completedFuture(quorum));
        when(admin.describeMetadataQuorum(any(DescribeMetadataQuorumOptions.class))).thenReturn(result);
    }

    private static UnregisterBrokerResult unregisterResult(KafkaFuture<Void> future) {
        var result = mock(UnregisterBrokerResult.class);
        when(result.all()).thenReturn(future);
        return result;
    }

    private static TopicPartitionInfo partitionInfo(int partition, Node leader, List<Node> replicas,
                                                    List<Node> isr, List<Node> elr) {
        return new TopicPartitionInfo(partition, leader, replicas, isr, elr, List.of());
    }

    @Test void previewAndUnregisterCleanFencedBrokerZero() {
        var before = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_0_FENCED, BROKER_1_ONLINE, BROKER_2_ONLINE);
        var after = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(before, before, after);
        stubReassignments(Map.of());
        stubTopics(Map.of("orders", new TopicDescription("orders", false, List.of(
                partitionInfo(0, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_2_ONLINE),
                        List.of(BROKER_1_ONLINE, BROKER_2_ONLINE), List.of())))));
        stubQuorumVoters(1, 2);
        var okUnregister = unregisterResult(KafkaFuture.completedFuture(null));
        when(admin.unregisterBroker(eq(0), any(UnregisterBrokerOptions.class))).thenReturn(okUnregister);

        var plan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "0"));
        assertEquals(CLUSTER_ID, plan.clusterId());
        assertEquals(0, plan.brokerId());
        assertEquals("127.0.0.1", plan.host());
        assertEquals(9090, plan.port());
        assertEquals("rack-a", plan.rack());
        assertTrue(plan.fencedBrokersSupported());
        assertTrue(plan.fencedConfirmed());
        assertEquals(2, plan.onlineBrokerCount());
        assertEquals(1, plan.fencedBrokerCount());
        assertFalse(plan.inQuorumVoters());
        assertEquals("CLEAR", plan.replicaCheck().status());
        assertEquals(1, plan.replicaCheck().inspectedTopicCount());
        assertEquals(0, plan.replicaCheck().affectedPartitionCount());
        assertFalse(plan.riskConfirmationRequired());
        assertTrue(plan.warnings().isEmpty());

        var report = service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false));
        assertTrue(report.accepted());
        assertNull(report.error());
        assertTrue(report.brokerUnregistered());
        assertFalse(report.targetOnline());
        assertNull(report.readbackError());
        assertNotNull(report.readback());
        assertEquals(List.of(1, 2), report.readback().brokers().stream().map(BrokerAdminService.RegisteredBroker::id).toList());

        var optsCaptor = ArgumentCaptor.forClass(UnregisterBrokerOptions.class);
        verify(admin).unregisterBroker(eq(0), optsCaptor.capture());
        assertEquals(3000, optsCaptor.getValue().timeoutMs());

        // 一次性方案不可重复消费
        assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false)));
    }

    @Test void previewRejectsOnlineUnregisteredInvalidIdAndUnauthorizedCluster() {
        var snap = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_FENCED);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(snap);

        var onlineEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "1")));
        assertTrue(onlineEx.getMessage().contains("在线"));

        var missingEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "99")));
        assertTrue(missingEx.getMessage().contains("未在当前集群注册"));

        for (String bad : List.of("", " ", "-1", "1.5", " 3", "3 ", "abc", "2147483648")) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", bad)), bad);
        }

        assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("999", "3")));

        doThrow(new UnAuthorizedException("无权访问当前集群")).when(clusterRoles).requireClusterAccess(42L);
        assertThrows(UnAuthorizedException.class,
                () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3")));
    }

    @Test void previewDetectsReplicasElrSingleReplicaSoleCandidateReassignmentAndQuorumVoter() {
        var snap = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_FENCED);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(snap);
        var hiddenTp = new TopicPartition("secret-topic", 2);
        var visibleReassignTp = new TopicPartition("orders", 1);
        stubReassignments(Map.of(
                visibleReassignTp, new PartitionReassignment(List.of(1, 2, 3), List.of(2), List.of(3)),
                hiddenTp, new PartitionReassignment(List.of(1, 3), List.of(), List.of(3))
        ));
        stubTopics(Map.of(
                "__consumer_offsets", new TopicDescription("__consumer_offsets", true, List.of(
                        partitionInfo(0, null, List.of(BROKER_1_ONLINE, BROKER_3_FENCED), List.of(), List.of(BROKER_3_FENCED))
                )),
                "orders", new TopicDescription("orders", false, List.of(
                        partitionInfo(0, null, List.of(BROKER_3_FENCED), List.of(), List.of()),
                        partitionInfo(1, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_3_FENCED),
                                List.of(BROKER_1_ONLINE), List.of())
                ))
        ));
        stubQuorumVoters(1, 2, 3);

        var plan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        assertTrue(plan.riskConfirmationRequired());
        assertTrue(plan.inQuorumVoters());
        var check = plan.replicaCheck();
        assertEquals("HAS_REPLICAS", check.status());
        assertEquals(3, check.affectedTopicCount());
        assertEquals(4, check.affectedPartitionCount());
        assertEquals(0, check.isrPartitionCount());
        assertEquals(1, check.elrPartitionCount());
        assertEquals(1, check.singleReplicaPartitionCount());
        assertEquals(1, check.soleCandidatePartitionCount());
        assertEquals(2, check.ongoingReassignmentCount());
        assertEquals(4, check.samplePartitions().size());
        assertTrue(check.samplePartitions().stream().anyMatch(p -> p.topic().equals("__consumer_offsets") && p.internal() && p.inElr() && p.soleCandidate()));
        assertTrue(check.samplePartitions().stream().anyMatch(p -> p.topic().equals("secret-topic") && p.reassigning()));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("ELR")));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("单副本")));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("副本重分配")));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("KRaft 仲裁 Voter")));

        // 未勾选风险确认时必须拦截，勾选后可执行
        var needAck = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false)));
        assertTrue(needAck.getMessage().contains("风险确认"));

        var okUnregister3 = unregisterResult(KafkaFuture.completedFuture(null));
        when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(okUnregister3);
        var report = service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, true));
        assertTrue(report.accepted());
        verify(admin).unregisterBroker(eq(3), any(UnregisterBrokerOptions.class));
    }

    @Test void previewHandlesPartialAndFailedReplicaInspectionAndOlderClusterFallback() {
        // 模拟旧集群不支持 includeFencedBrokers
        var unsupported = failedClusterResult(new UnsupportedVersionException("DescribeCluster v2 unsupported"));
        var onlineOnly = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenAnswer(inv -> {
            DescribeClusterOptions opts = inv.getArgument(0);
            return opts.includeFencedBrokers() ? unsupported : onlineOnly;
        });
        var failReassign = mock(ListPartitionReassignmentsResult.class);
        when(failReassign.reassignments()).thenReturn(failed(new ClusterAuthorizationException("denied")));
        when(admin.listPartitionReassignments(any(ListPartitionReassignmentsOptions.class))).thenReturn(failReassign);

        var failTopics = mock(ListTopicsResult.class);
        when(failTopics.names()).thenReturn(failed(new TimeoutException("timeout")));
        when(admin.listTopics(any(ListTopicsOptions.class))).thenReturn(failTopics);
        stubQuorumVoters(1);

        // 旧集群仍拒绝在线 Broker
        assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "1")));

        // 旧集群允许离线 Broker 进入风险确认
        var plan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        assertFalse(plan.fencedBrokersSupported());
        assertFalse(plan.fencedConfirmed());
        assertNull(plan.host());
        assertEquals("FAILED", plan.replicaCheck().status());
        assertTrue(plan.riskConfirmationRequired());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("DescribeCluster v2")));

        // 执行后旧集群回读不能宣称 brokerUnregistered=true
        var okUnregFallback = unregisterResult(KafkaFuture.completedFuture(null));
        when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(okUnregFallback);
        var report = service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, true));
        assertTrue(report.accepted());
        assertFalse(report.brokerUnregistered());
        assertNotNull(report.readback());
        assertFalse(report.readback().fencedBrokersSupported());
    }

    @Test void unregisterBlocksIfBrokerRejoinsOrReplicaRiskAppearsOrUserMismatch() {
        var fencedSnap = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_FENCED);
        var rejoinedSnap = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_ONLINE);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(fencedSnap, rejoinedSnap);
        stubReassignments(Map.of());
        stubTopics(Map.of());
        stubQuorumVoters(1, 2);

        var cred = new Credentials();
        cred.setUsername("alice");
        CredentialsContext.set(cred);

        var plan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));

        // 切换账号消费方案被拒
        var other = new Credentials();
        other.setUsername("bob");
        CredentialsContext.set(other);
        assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false)));

        // 原账号但 Broker 已恢复在线被拒
        CredentialsContext.set(cred);
        var onlineEx = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false)));
        assertTrue(onlineEx.getMessage().contains("已恢复在线"));
        verify(admin, never()).unregisterBroker(anyInt(), any(UnregisterBrokerOptions.class));

        // 核对时无副本，提交前突然出现新副本被拒
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(fencedSnap);
        var cleanPlan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        stubTopics(Map.of("new-topic", new TopicDescription("new-topic", false, List.of(
                partitionInfo(0, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_3_FENCED), List.of(BROKER_1_ONLINE), List.of())
        ))));
        var driftEx = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", cleanPlan.planId(), CLUSTER_ID, false)));
        assertTrue(driftEx.getMessage().contains("未迁出副本"));
        verify(admin, never()).unregisterBroker(anyInt(), any(UnregisterBrokerOptions.class));
    }

    @Test void unregisterMapsKafkaErrorsAndSupportsReadOnlyVerify() {
        var withFenced = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_FENCED);
        var withoutFenced = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE);
        stubReassignments(Map.of());
        stubTopics(Map.of());
        stubQuorumVoters(1, 2);

        // 1. 缺少 ALTER 权限
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(withFenced, withFenced, withFenced);
        var authDenied = unregisterResult(failed(new ClusterAuthorizationException("Cluster ALTER denied")));
        when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(authDenied);
        var plan1 = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        var rep1 = service.unregisterBroker(new UnregisterBrokerRequest("42", plan1.planId(), CLUSTER_ID, false));
        assertFalse(rep1.accepted());
        assertTrue(rep1.error().contains("ALTER"));
        assertFalse(rep1.brokerUnregistered());
        assertNotNull(rep1.readback());

        // 2. 请求超时但回读发现元数据同步延迟，再经只读 verify 确认已注销
        when(admin.describeCluster(any(DescribeClusterOptions.class)))
                .thenReturn(withFenced, withFenced, withFenced, withoutFenced);
        var timeoutUnreg = unregisterResult(failed(new TimeoutException("request timed out")));
        when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(timeoutUnreg);
        var plan2 = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        var rep2 = service.unregisterBroker(new UnregisterBrokerRequest("42", plan2.planId(), CLUSTER_ID, false));
        assertFalse(rep2.accepted());
        assertTrue(rep2.error().contains("超时"));
        assertFalse(rep2.brokerUnregistered());

        var verified = service.verifyBrokers("42", CLUSTER_ID);
        assertEquals(CLUSTER_ID, verified.clusterId());
        assertTrue(verified.brokers().stream().noneMatch(b -> b.id() == 3));

        // 3. 回读失败仍保留 accepted=true 与 readbackError
        var readbackFail = failedClusterResult(new TimeoutException("readback timeout"));
        when(admin.describeCluster(any(DescribeClusterOptions.class)))
                .thenReturn(withFenced, withFenced, readbackFail);
        var okUnreg3 = unregisterResult(KafkaFuture.completedFuture(null));
        when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(okUnreg3);
        var plan3 = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        var rep3 = service.unregisterBroker(new UnregisterBrokerRequest("42", plan3.planId(), CLUSTER_ID, false));
        assertTrue(rep3.accepted());
        assertNull(rep3.readback());
        assertNotNull(rep3.readbackError());

        // 4. verify 拒绝集群 ID 不匹配
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(withoutFenced);
        assertThrows(IllegalArgumentException.class, () -> service.verifyBrokers("42", "other-cluster-id"));
    }

    @Test void previewPartialTopicFailureAndRiskExpansionAndMoreKafkaErrors() {
        var withFenced = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_2_ONLINE, BROKER_3_FENCED);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(withFenced);
        stubReassignments(Map.of());
        stubQuorumVoters(1, 2);

        // 一个 Topic 正常且无副本，另一个 Topic 无 DESCRIBE 权限 -> PARTIAL 且需要风险确认
        var listResult = mock(ListTopicsResult.class);
        when(listResult.names()).thenReturn(KafkaFuture.completedFuture(new LinkedHashSet<>(List.of("clean-topic", "denied-topic"))));
        when(admin.listTopics(any(ListTopicsOptions.class))).thenReturn(listResult);

        var describeResult = mock(DescribeTopicsResult.class);
        Map<String, KafkaFuture<TopicDescription>> futures = new LinkedHashMap<>();
        futures.put("clean-topic", KafkaFuture.completedFuture(new TopicDescription("clean-topic", false, List.of(
                partitionInfo(0, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_2_ONLINE),
                        List.of(BROKER_1_ONLINE, BROKER_2_ONLINE), List.of())))));
        futures.put("denied-topic", failed(new TopicAuthorizationException("denied")));
        when(describeResult.topicNameValues()).thenReturn(futures);
        when(admin.describeTopics(anyCollection(), any(DescribeTopicsOptions.class))).thenReturn(describeResult);

        var partialPlan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        assertEquals("PARTIAL", partialPlan.replicaCheck().status());
        assertEquals(1, partialPlan.replicaCheck().inspectedTopicCount());
        assertEquals(1, partialPlan.replicaCheck().failedTopicCount());
        assertTrue(partialPlan.riskConfirmationRequired());
        assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", partialPlan.planId(), CLUSTER_ID, false)));

        // 已确认 1 个受影响分区风险，但提交前复核发现扩大到 2 个分区 -> 阻止执行
        stubTopics(Map.of("t1", new TopicDescription("t1", false, List.of(
                partitionInfo(0, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_3_FENCED), List.of(BROKER_1_ONLINE), List.of())))));
        var riskPlan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
        assertEquals(1, riskPlan.replicaCheck().affectedPartitionCount());

        stubTopics(Map.of("t1", new TopicDescription("t1", false, List.of(
                partitionInfo(0, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_3_FENCED), List.of(BROKER_1_ONLINE), List.of()),
                partitionInfo(1, BROKER_1_ONLINE, List.of(BROKER_1_ONLINE, BROKER_3_FENCED), List.of(BROKER_1_ONLINE), List.of())))));
        var expandEx = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterBroker(new UnregisterBrokerRequest("42", riskPlan.planId(), CLUSTER_ID, true)));
        assertTrue(expandEx.getMessage().contains("风险已扩大"));
        verify(admin, never()).unregisterBroker(anyInt(), any(UnregisterBrokerOptions.class));

        // 映射 BrokerIdNotRegisteredException / UnsupportedVersionException / NotControllerException
        stubTopics(Map.of());
        for (var entry : Map.<KafkaException, String>of(
                new BrokerIdNotRegisteredException("not registered"), "未在当前集群注册",
                new UnsupportedVersionException("unsupported"), "不支持退役 Broker 注销",
                new NotControllerException("not controller"), "Controller Leader"
        ).entrySet()) {
            var failedUnreg = unregisterResult(failed(entry.getKey()));
            when(admin.unregisterBroker(eq(3), any(UnregisterBrokerOptions.class))).thenReturn(failedUnreg);
            var plan = service.previewUnregisterBroker(new UnregisterBrokerPreviewRequest("42", "3"));
            var report = service.unregisterBroker(new UnregisterBrokerRequest("42", plan.planId(), CLUSTER_ID, false));
            assertFalse(report.accepted());
            assertTrue(report.error().contains(entry.getValue()), report.error());
        }
    }

    @Test void clusterConsoleIncludesFencedAndFallsBackWhenUnsupported() {
        var supportedResult = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE, BROKER_3_FENCED);
        when(supportedResult.authorizedOperations()).thenReturn(KafkaFuture.completedFuture(Set.of()));
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(supportedResult);

        var withFenced = console.clusterInfo(true);
        assertTrue(withFenced.isFencedBrokersSupported());
        assertEquals(2, withFenced.getNodes().size());
        assertTrue(withFenced.getNodes().stream().anyMatch(n -> n.getId() == 3 && n.isFenced()));
        assertTrue(withFenced.getNodes().stream().anyMatch(n -> n.getId() == 1 && !n.isFenced() && n.isController()));

        var fallbackOnline = clusterResult(CLUSTER_ID, BROKER_1_ONLINE, BROKER_1_ONLINE);
        when(fallbackOnline.authorizedOperations()).thenReturn(KafkaFuture.completedFuture(Set.of()));
        var v2Unsupported = failedClusterResult(new UnsupportedVersionException("v2 unsupported"));
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenAnswer(inv -> {
            DescribeClusterOptions opts = inv.getArgument(0);
            return opts.includeFencedBrokers() ? v2Unsupported : fallbackOnline;
        });

        var fallback = console.clusterInfo(true);
        assertFalse(fallback.isFencedBrokersSupported());
        assertEquals(List.of(1), fallback.getNodes().stream().map(BrokerNode::getId).toList());
    }

    @Test void directVersionRejectionFallsBackOnceAndToleratesMissingControllerAndOperations() {
        var online = clusterResult(CLUSTER_ID, null, BROKER_1_ONLINE);
        when(online.authorizedOperations()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.describeCluster(any())).thenAnswer(call -> {
            var options = call.<DescribeClusterOptions>getArgument(0);
            assertEquals(3000, options.timeoutMs());
            if (options.includeFencedBrokers()) {
                throw new UnsupportedVersionException("old broker");
            }
            return online;
        });
        var result = console.clusterInfo(true);
        assertFalse(result.isFencedBrokersSupported());
        assertEquals(CLUSTER_ID, result.getClusterId());
        assertTrue(result.getAuthorizedOperations().isEmpty());
        assertFalse(result.getNodes().iterator().next().isController());
        verify(admin, times(2)).describeCluster(any());
    }

    @Test void timeoutAndAuthorizationNeverTriggerVersionFallback() {
        var denied = failedClusterResult(new ClusterAuthorizationException("denied"));
        var timeout = failedClusterResult(new TimeoutException("timeout"));
        when(admin.describeCluster(any())).thenReturn(denied, timeout);
        assertThrows(ClusterAuthorizationException.class, () -> console.clusterInfo(true));
        assertThrows(TimeoutException.class, () -> console.clusterInfo(true));
        verify(admin, times(2)).describeCluster(argThat(DescribeClusterOptions::includeFencedBrokers));
        verifyNoMoreInteractions(admin);
    }
}
