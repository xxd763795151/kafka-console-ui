package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ControllerAdminService.UnregisterControllerPreviewRequest;
import io.github.xxd763795151.kcu.service.ControllerAdminService.UnregisterControllerRequest;
import io.github.xxd763795151.kcu.service.impl.ControllerAdminServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.server.common.MetadataVersion;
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

class ControllerAdminServiceTest {
    private static final String CLUSTER_ID = "kcu-ctrl-cluster-44";
    private static final Uuid DIR_1 = Uuid.fromString("ILZ5MPTeRWakmJu99uBJCA");
    private static final Uuid DIR_2 = Uuid.fromString("b-DwmhtOheTqZzPoh52kfA");
    private static final Node CTRL_0 = new Node(0, "127.0.0.1", 19090);
    private static final Node CTRL_1 = new Node(1, "127.0.0.1", 19091);
    private static final Node CTRL_2 = new Node(2, "127.0.0.1", 19092);

    private final Admin brokerAdmin = mock(Admin.class);
    private final Admin controllerAdmin = mock(Admin.class);
    private final ClusterRoleRelationService clusterRoles = mock();
    private final ControllerAdminService service = new ControllerAdminServiceImpl(new KafkaConfig(), clusterRoles) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(brokerAdmin);
        }

        @Override public <T> T withControllerAdmin(String bootstrapControllers, Function<Admin, T> operation) {
            return operation.apply(controllerAdmin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(55L);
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

    private void stubFeatures(Long epoch, Short metadataLevel, Short kraftLevel) {
        var metadata = mock(FeatureMetadata.class);
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.ofNullable(epoch));
        var map = new LinkedHashMap<String, FinalizedVersionRange>();
        if (metadataLevel != null) {
            map.put(MetadataVersion.FEATURE_NAME, new FinalizedVersionRange(metadataLevel, metadataLevel));
        }
        if (kraftLevel != null) {
            map.put("kraft.version", new FinalizedVersionRange(kraftLevel, kraftLevel));
        }
        when(metadata.finalizedFeatures()).thenReturn(map);
        var result = mock(DescribeFeaturesResult.class);
        when(result.featureMetadata()).thenReturn(KafkaFuture.completedFuture(metadata));
        when(brokerAdmin.describeFeatures(any(DescribeFeaturesOptions.class))).thenReturn(result);
    }

    private static QuorumInfo.ReplicaState replica(int id, Uuid dir, Long lastFetch) {
        var state = mock(QuorumInfo.ReplicaState.class);
        when(state.replicaId()).thenReturn(id);
        when(state.replicaDirectoryId()).thenReturn(dir);
        when(state.logEndOffset()).thenReturn(100L);
        when(state.lastFetchTimestamp()).thenReturn(lastFetch == null ? OptionalLong.empty() : OptionalLong.of(lastFetch));
        when(state.lastCaughtUpTimestamp()).thenReturn(lastFetch == null ? OptionalLong.empty() : OptionalLong.of(lastFetch));
        return state;
    }

    private static QuorumInfo.Node quorumNode(int id, int port) {
        var n = mock(QuorumInfo.Node.class);
        when(n.nodeId()).thenReturn(id);
        when(n.endpoints()).thenReturn(List.of(new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", port)));
        return n;
    }

    private static QuorumInfo quorum(int leaderId, List<QuorumInfo.ReplicaState> voters,
                                     List<QuorumInfo.ReplicaState> observers, Map<Integer, QuorumInfo.Node> nodes) {
        var q = mock(QuorumInfo.class);
        when(q.leaderId()).thenReturn(leaderId);
        when(q.leaderEpoch()).thenReturn(4L);
        when(q.highWatermark()).thenReturn(100L);
        when(q.voters()).thenReturn(voters);
        when(q.observers()).thenReturn(observers);
        when(q.nodes()).thenReturn(nodes);
        return q;
    }

    private void stubQuorum(QuorumInfo... quorums) {
        var results = Arrays.stream(quorums).map(q -> {
            var r = mock(DescribeMetadataQuorumResult.class);
            when(r.quorumInfo()).thenReturn(KafkaFuture.completedFuture(q));
            return r;
        }).toArray(DescribeMetadataQuorumResult[]::new);
        if (results.length == 1) {
            when(brokerAdmin.describeMetadataQuorum(any(DescribeMetadataQuorumOptions.class))).thenReturn(results[0]);
        } else {
            when(brokerAdmin.describeMetadataQuorum(any(DescribeMetadataQuorumOptions.class)))
                    .thenReturn(results[0], Arrays.copyOfRange(results, 1, results.length));
        }
    }

    private static UnregisterControllerResult unregisterResult(KafkaFuture<Void> future) {
        var result = mock(UnregisterControllerResult.class);
        when(result.all()).thenReturn(future);
        return result;
    }

    @Test void previewAndUnregisterCleanRetiredControllerZero() {
        var brokerCluster = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092), new Node(1, "127.0.0.1", 9092));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerCluster);
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 1);
        var q = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis())), List.of(), Map.of(1, quorumNode(1, 19091)));
        stubQuorum(q);

        var ctrlBefore = clusterResult(CLUSTER_ID, CTRL_1, CTRL_0, CTRL_1);
        var ctrlAfter = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class)))
                .thenReturn(ctrlBefore, ctrlBefore, ctrlBefore, ctrlAfter);

        var okUnreg = unregisterResult(KafkaFuture.completedFuture(null));
        when(brokerAdmin.unregisterController(eq(0), any(UnregisterControllerOptions.class))).thenReturn(okUnreg);

        var snap = service.registeredControllers("55");
        assertTrue(snap.metadataVersionSupported());
        assertEquals("4.4-IV2", snap.metadataVersion());
        assertEquals(33, snap.metadataVersionLevel());
        assertTrue(snap.controllerListAvailable());
        assertEquals(List.of(0, 1), snap.controllers().stream().map(ControllerAdminService.RegisteredController::id).toList());

        var plan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "0"));
        assertEquals(CLUSTER_ID, plan.clusterId());
        assertEquals(0, plan.controllerId());
        assertEquals("127.0.0.1:19090", plan.address());
        assertEquals("4.4-IV2", plan.metadataVersion());
        assertEquals(33, plan.metadataVersionLevel());
        assertTrue(plan.registrationConfirmed());
        assertFalse(plan.inVoters());
        assertFalse(plan.inObservers());
        assertFalse(plan.likelyRunning());
        assertFalse(plan.riskConfirmationRequired());
        assertTrue(plan.warnings().isEmpty());

        var report = service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false));
        assertTrue(report.accepted());
        assertNull(report.error());
        assertTrue(report.controllerUnregistered());
        assertFalse(report.targetActive());
        assertNull(report.readbackError());
        assertEquals(List.of(1), report.readback().controllers().stream().map(ControllerAdminService.RegisteredController::id).toList());

        var optsCaptor = ArgumentCaptor.forClass(UnregisterControllerOptions.class);
        verify(brokerAdmin).unregisterController(eq(0), optsCaptor.capture());
        assertEquals(3000, optsCaptor.getValue().timeoutMs());

        // 一次性方案不可重复消费
        assertThrows(IllegalArgumentException.class,
                () -> service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false)));
    }

    @Test void previewEnforcesMetadataVersionActiveLeaderRegistrationAndInputGuardrails() {
        var brokerCluster = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092), new Node(1, "127.0.0.1", 9092));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerCluster);
        var q = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis())), List.of(), Map.of(1, quorumNode(1, 19091)));
        stubQuorum(q);
        var ctrlCluster = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1, CTRL_2);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(ctrlCluster);

        // 1. metadata.version 4.4-IV1 (32) 拦截，但只读列表返回 metadataVersionSupported=false
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV1.featureLevel(), (short) 1);
        var lowSnap = service.registeredControllers("55");
        assertFalse(lowSnap.metadataVersionSupported());
        assertEquals("4.4-IV1", lowSnap.metadataVersion());
        var lowEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2")));
        assertTrue(lowEx.getMessage().contains("4.4-IV2"));
        assertTrue(lowEx.getMessage().contains("4.4-IV1"));

        // 2. 缺失 metadata.version 生效信息拦截
        stubFeatures(null, null, null);
        var noMvEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2")));
        assertTrue(noMvEx.getMessage().contains("未报告"));

        // 3. 满足 4.4-IV2 后检查活跃 Controller、未注册 ID、Controller 集群 ID 不匹配、非法输入与跨集群授权
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 1);
        var activeEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "1")));
        assertTrue(activeEx.getMessage().contains("活跃 Controller"));

        var notRegEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "99")));
        assertTrue(notRegEx.getMessage().contains("未在当前集群注册"));

        var wrongCtrlCluster = clusterResult("other-cluster-id", CTRL_1, CTRL_1, CTRL_2);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(wrongCtrlCluster);
        var mismatchEx = assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2")));
        assertTrue(mismatchEx.getMessage().contains("集群 ID 与所选集群不匹配"));

        for (String bad : List.of("", " ", "-1", "2.5", "abc", "2147483648")) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", bad)), bad);
        }
        assertThrows(IllegalArgumentException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("999", "2")));

        doThrow(new UnAuthorizedException("无权访问当前集群")).when(clusterRoles).requireClusterAccess(55L);
        assertThrows(UnAuthorizedException.class,
                () -> service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2")));
    }

    @Test void previewWarnsForVoterRecentFetchBrokerRoleAndRequiresRiskAck() {
        var brokerNodes = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092),
                new Node(1, "127.0.0.1", 9092, null, false),
                new Node(2, "127.0.0.1", 9094, null, true));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerNodes);
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 1);
        long now = System.currentTimeMillis();
        var q = quorum(1,
                List.of(replica(1, DIR_1, now), replica(2, DIR_2, now - 1000)),
                List.of(),
                Map.of(1, quorumNode(1, 19091), 2, quorumNode(2, 19092)));
        stubQuorum(q);
        var ctrlCluster = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1, CTRL_2);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(ctrlCluster);

        var plan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2"));
        assertTrue(plan.inVoters());
        assertTrue(plan.likelyRunning());
        assertEquals("FENCED", plan.brokerState());
        assertTrue(plan.riskConfirmationRequired());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("Voter")));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("自动重新注册")));
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("Broker")));

        // 未勾选风险确认被拦截
        var noAck = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false)));
        assertTrue(noAck.getMessage().contains("风险确认"));

        // 勾选风险确认后提交成功
        var okUnreg = unregisterResult(KafkaFuture.completedFuture(null));
        when(brokerAdmin.unregisterController(eq(2), any(UnregisterControllerOptions.class))).thenReturn(okUnreg);
        var report = service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, true));
        assertTrue(report.accepted());
        verify(brokerAdmin).unregisterController(eq(2), any(UnregisterControllerOptions.class));
    }

    @Test void directControllerUnavailableFallsBackToBrokerForwardingWithRiskAck() {
        var brokerNodes = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092), new Node(1, "127.0.0.1", 9092));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerNodes);
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 0);
        var q = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis())), List.of(), Map.of(1, quorumNode(1, 19091)));
        stubQuorum(q);
        var deniedCtrl = failedClusterResult(new ClusterAuthorizationException("Controller ALTER required"));
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(deniedCtrl);

        var plan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "3"));
        assertFalse(plan.controllerListAvailable());
        assertFalse(plan.registrationConfirmed());
        assertTrue(plan.riskConfirmationRequired());
        assertTrue(plan.warnings().stream().anyMatch(w -> w.contains("ALTER")));

        var okUnreg = unregisterResult(KafkaFuture.completedFuture(null));
        when(brokerAdmin.unregisterController(eq(3), any(UnregisterControllerOptions.class))).thenReturn(okUnreg);
        var report = service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, true));
        assertTrue(report.accepted());
        assertFalse(report.controllerUnregistered());
        assertNotNull(report.readback());
        assertFalse(report.readback().controllerListAvailable());
    }

    @Test void unregisterBlocksIfTargetBecomesLeaderOrUserMismatchOrRiskAppears() {
        var brokerNodes = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092), new Node(1, "127.0.0.1", 9092));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerNodes);
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 1);
        var qBefore = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis())), List.of(), Map.of(1, quorumNode(1, 19091)));
        var qLeaderChanged = quorum(2, List.of(replica(1, DIR_1, System.currentTimeMillis()), replica(2, DIR_2, System.currentTimeMillis())),
                List.of(), Map.of(1, quorumNode(1, 19091), 2, quorumNode(2, 19092)));
        stubQuorum(qBefore, qLeaderChanged);
        var ctrlCluster = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1, CTRL_2);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(ctrlCluster);

        var alice = new Credentials();
        alice.setUsername("alice");
        CredentialsContext.set(alice);
        var plan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2"));

        // 跨账号消费被拒
        var bob = new Credentials();
        bob.setUsername("bob");
        CredentialsContext.set(bob);
        assertThrows(IllegalArgumentException.class,
                () -> service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false)));

        // 原账号但目标已切换为活跃 Leader 被拒
        CredentialsContext.set(alice);
        var becameLeader = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false)));
        assertTrue(becameLeader.getMessage().contains("活跃 Controller"));
        verify(brokerAdmin, never()).unregisterController(anyInt(), any(UnregisterControllerOptions.class));

        // 核对时不在 Voter，提交前重新加入 Voter -> 无风险确认时拦截
        var qJoined = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis()), replica(2, DIR_2, null)),
                List.of(), Map.of(1, quorumNode(1, 19091), 2, quorumNode(2, 19092)));
        stubQuorum(qBefore, qJoined);
        var cleanPlan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2"));
        var driftEx = assertThrows(IllegalArgumentException.class,
                () -> service.unregisterController(new UnregisterControllerRequest("55", cleanPlan.planId(), CLUSTER_ID, false)));
        assertTrue(driftEx.getMessage().contains("风险状态已变化"));
        verify(brokerAdmin, never()).unregisterController(anyInt(), any(UnregisterControllerOptions.class));
    }

    @Test void unregisterMapsKafkaErrorsAndSupportsReadOnlyVerify() {
        var brokerNodes = clusterResult(CLUSTER_ID, new Node(1, "127.0.0.1", 9092), new Node(1, "127.0.0.1", 9092));
        when(brokerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(brokerNodes);
        stubFeatures(10L, MetadataVersion.IBP_4_4_IV2.featureLevel(), (short) 1);
        var q = quorum(1, List.of(replica(1, DIR_1, System.currentTimeMillis())), List.of(), Map.of(1, quorumNode(1, 19091)));
        stubQuorum(q);
        var ctrlWith2 = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1, CTRL_2);
        var ctrlWithout2 = clusterResult(CLUSTER_ID, CTRL_1, CTRL_1);
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(ctrlWith2);

        for (var entry : Map.<KafkaException, String>of(
                new ClusterAuthorizationException("denied"), "ALTER",
                new ControllerIdNotRegisteredException("not registered"), "未在当前集群注册",
                new UnsupportedVersionException("old mv"), "4.4-IV2",
                new InvalidRequestException("Controller cannot unregister itself while it is active."), "活跃 Controller",
                new NotControllerException("not controller"), "活跃 Controller 正在切换",
                new TimeoutException("timed out"), "超时"
        ).entrySet()) {
            var failedUnreg = unregisterResult(failed(entry.getKey()));
            when(brokerAdmin.unregisterController(eq(2), any(UnregisterControllerOptions.class))).thenReturn(failedUnreg);
            var plan = service.previewUnregisterController(new UnregisterControllerPreviewRequest("55", "2"));
            var report = service.unregisterController(new UnregisterControllerRequest("55", plan.planId(), CLUSTER_ID, false));
            assertFalse(report.accepted());
            assertTrue(report.error().contains(entry.getValue()), report.error());
            assertFalse(report.controllerUnregistered());
        }

        // 只读 verify 返回更新后的 Controller 列表，并校验集群 ID
        when(controllerAdmin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(ctrlWithout2);
        var verified = service.verifyControllers("55", CLUSTER_ID);
        assertEquals(List.of(1), verified.controllers().stream().map(ControllerAdminService.RegisteredController::id).toList());
        assertThrows(IllegalArgumentException.class, () -> service.verifyControllers("55", "other-cluster"));
    }
}
