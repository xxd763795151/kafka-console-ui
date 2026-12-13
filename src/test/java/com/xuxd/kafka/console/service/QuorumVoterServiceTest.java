package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.Credentials;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import com.xuxd.kafka.console.exception.UnAuthorizedException;
import com.xuxd.kafka.console.filter.CredentialsContext;
import com.xuxd.kafka.console.service.QuorumVoterService.AddVoterPreviewRequest;
import com.xuxd.kafka.console.service.QuorumVoterService.AddVoterRequest;
import com.xuxd.kafka.console.service.QuorumVoterService.EndpointInput;
import com.xuxd.kafka.console.service.impl.QuorumVoterServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import scala.Function1;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class QuorumVoterServiceTest {
    private static final Uuid VOTER_1_DIR = Uuid.fromString("ILZ5MPTeRWakmJu99uBJCA");
    private static final Uuid VOTER_2_DIR = Uuid.fromString("b-DwmhtOheTqZzPoh52kfA");
    private static final Uuid OTHER_DIR = Uuid.fromString("g42deArWBTRM5A1yuVpMCg");
    private static final EndpointInput EP_2 = new EndpointInput("CONTROLLER", "127.0.0.1", "9095");
    private static final EndpointInput EP_2_IPV6 = new EndpointInput("CONTROLLER_V6", "::1", "9096");

    private final Admin admin = mock(Admin.class);
    private final ClusterRoleRelationService clusterRoles = mock();
    private final QuorumVoterService service = new QuorumVoterServiceImpl(new KafkaConfig(), clusterRoles) {
        @Override public <T> T withAdminClient(Function1<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(31L);
        context.setRequestTimeoutMs(2500);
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

    private void stubCluster(String clusterId) {
        var result = mock(DescribeClusterResult.class);
        when(result.clusterId()).thenReturn(KafkaFuture.completedFuture(clusterId));
        when(admin.describeCluster(any())).thenReturn(result);
    }

    private void stubKraftVersion(Long epoch, Short level) {
        var metadata = mock(FeatureMetadata.class);
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.ofNullable(epoch));
        when(metadata.finalizedFeatures()).thenReturn(level == null
                ? Map.of("metadata.version", new FinalizedVersionRange((short) 33, (short) 33))
                : Map.of("kraft.version", new FinalizedVersionRange(level, level),
                "metadata.version", new FinalizedVersionRange((short) 33, (short) 33)));
        var result = mock(DescribeFeaturesResult.class);
        when(result.featureMetadata()).thenReturn(KafkaFuture.completedFuture(metadata));
        when(admin.describeFeatures(any())).thenReturn(result);
    }

    private static QuorumInfo.ReplicaState replica(int id, Uuid dir, long leo, Long fetch, Long caughtUp) {
        var state = mock(QuorumInfo.ReplicaState.class);
        when(state.replicaId()).thenReturn(id);
        when(state.replicaDirectoryId()).thenReturn(dir);
        when(state.logEndOffset()).thenReturn(leo);
        when(state.lastFetchTimestamp()).thenReturn(fetch == null ? OptionalLong.empty() : OptionalLong.of(fetch));
        when(state.lastCaughtUpTimestamp()).thenReturn(caughtUp == null ? OptionalLong.empty() : OptionalLong.of(caughtUp));
        return state;
    }

    private static QuorumInfo.Node node(int id, RaftVoterEndpoint... endpoints) {
        var n = mock(QuorumInfo.Node.class);
        when(n.nodeId()).thenReturn(id);
        when(n.endpoints()).thenReturn(List.of(endpoints));
        return n;
    }

    private static QuorumInfo quorum(int leaderId, long epoch, long hwm,
                                     List<QuorumInfo.ReplicaState> voters,
                                     List<QuorumInfo.ReplicaState> observers,
                                     Map<Integer, QuorumInfo.Node> nodes) {
        var q = mock(QuorumInfo.class);
        when(q.leaderId()).thenReturn(leaderId);
        when(q.leaderEpoch()).thenReturn(epoch);
        when(q.highWatermark()).thenReturn(hwm);
        when(q.voters()).thenReturn(voters);
        when(q.observers()).thenReturn(observers);
        when(q.nodes()).thenReturn(nodes);
        return q;
    }

    private QuorumInfo initialQuorumWithObserver(long observerLeo, Long caughtUp) {
        var v1 = replica(1, VOTER_1_DIR, 100L, 1000L, 1000L);
        var o2 = replica(2, VOTER_2_DIR, observerLeo, 1000L, caughtUp);
        var n1 = node(1, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093));
        return quorum(1, 2L, 100L, List.of(v1), List.of(o2), Map.of(1, n1));
    }

    private QuorumInfo expandedQuorum(long epoch, long hwm) {
        var v1 = replica(1, VOTER_1_DIR, 105L, 2000L, 2000L);
        var v2 = replica(2, VOTER_2_DIR, 105L, 2000L, 2000L);
        var n1 = node(1, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093));
        var n2 = node(2, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9095),
                new RaftVoterEndpoint("CONTROLLER_V6", "::1", 9096));
        return quorum(1, epoch, hwm, List.of(v2, v1), List.of(), Map.of(1, n1, 2, n2));
    }

    private void stubQuorum(QuorumInfo... infos) {
        var result = mock(DescribeMetadataQuorumResult.class);
        when(admin.describeMetadataQuorum(any())).thenReturn(result);
        var stubbing = when(result.quorumInfo()).thenReturn(KafkaFuture.completedFuture(infos[0]));
        for (int i = 1; i < infos.length; i++) {
            stubbing = stubbing.thenReturn(KafkaFuture.completedFuture(infos[i]));
        }
    }

    private AddVoterPreviewRequest previewRequest(String voterId, String directoryId, EndpointInput... endpoints) {
        return new AddVoterPreviewRequest("31", voterId, directoryId, Arrays.asList(endpoints));
    }

    @Test void quorumMappingSortsReplicasClearsZeroUuidAndAttachesVoterEndpointsOnly() {
        var v1 = replica(3, VOTER_1_DIR, 50L, 100L, 100L);
        var v0 = replica(1, Uuid.ZERO_UUID, 50L, 100L, null);
        var obs = replica(2, VOTER_2_DIR, 49L, 90L, 80L);
        var n3 = node(3, new RaftVoterEndpoint("CONTROLLER_B", "::1", 9094),
                new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093));
        var mapped = DiagnosticsService.Quorum.from(quorum(3, 5L, 49L, List.of(v1, v0), List.of(obs), Map.of(3, n3)));

        assertEquals(3, mapped.leaderId());
        assertEquals("5", mapped.leaderEpoch());
        assertEquals("49", mapped.highWatermark());
        assertEquals(3, mapped.replicas().size());
        assertEquals(1, mapped.replicas().get(0).id());
        assertNull(mapped.replicas().get(0).directoryId());
        assertEquals(List.of(), mapped.replicas().get(0).endpoints());
        assertEquals(3, mapped.replicas().get(1).id());
        assertEquals(VOTER_1_DIR.toString(), mapped.replicas().get(1).directoryId());
        assertEquals(List.of("CONTROLLER://127.0.0.1:9093", "CONTROLLER_B://[::1]:9094"), mapped.replicas().get(1).endpoints());
        assertEquals("Observer", mapped.replicas().get(2).role());
        assertEquals(VOTER_2_DIR.toString(), mapped.replicas().get(2).directoryId());
        assertEquals(List.of(), mapped.replicas().get(2).endpoints());
    }

    @Test void previewChecksKraftVersionObserverSyncAndIssuesOneTimePlan() {
        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 1);
        stubQuorum(initialQuorumWithObserver(100L, 1000L));

        var plan = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2, EP_2_IPV6));
        assertNotNull(plan.planId());
        assertEquals("cluster-abc", plan.clusterId());
        assertEquals(1, plan.kraftVersion());
        assertEquals(2, plan.voterId());
        assertEquals(VOTER_2_DIR.toString(), plan.directoryId());
        assertEquals(List.of("CONTROLLER://127.0.0.1:9095", "CONTROLLER_V6://[::1]:9096"), plan.endpoints());
        assertEquals(List.of(1), plan.currentVoterIds());
        assertEquals(1, plan.currentVoterCount());
        assertEquals("MATCHED", plan.observer().status());
        assertEquals("0", plan.observer().lag());
        assertEquals(1, plan.warnings().size());
        assertTrue(plan.warnings().get(0).contains("偶数"));
        verify(admin).describeCluster(argThat(o -> o.timeoutMs() == 2500));
        verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2500));
        verify(admin).describeMetadataQuorum(argThat(o -> o.timeoutMs() == 2500));
    }

    @Test void previewWarnsOnLaggingMissingMismatchedObserverAndListenerMismatch() {
        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 1);
        var v1 = replica(1, VOTER_1_DIR, 100L, 1000L, 1000L);
        var n1 = node(1, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093));

        stubQuorum(quorum(1, 2L, 100L, List.of(v1), List.of(replica(2, VOTER_2_DIR, 80L, 900L, null)), Map.of(1, n1)));
        var lagging = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), new EndpointInput("OTHER", "127.0.0.1", "9095")));
        assertEquals("MATCHED", lagging.observer().status());
        assertEquals("20", lagging.observer().lag());
        assertTrue(lagging.warnings().stream().anyMatch(w -> w.contains("尚未追平")));
        assertTrue(lagging.warnings().stream().anyMatch(w -> w.contains("CONTROLLER")));

        stubQuorum(quorum(1, 2L, 100L, List.of(v1), List.of(), Map.of(1, n1)));
        var missing = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2));
        assertEquals("MISSING", missing.observer().status());
        assertTrue(missing.warnings().stream().anyMatch(w -> w.contains("未在仲裁 Observer 中发现")));

        stubQuorum(quorum(1, 2L, 100L, List.of(v1), List.of(replica(2, OTHER_DIR, 100L, 1000L, 1000L)), Map.of(1, n1)));
        var dirMismatch = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2));
        assertEquals("DIRECTORY_MISMATCH", dirMismatch.observer().status());
        assertTrue(dirMismatch.warnings().stream().anyMatch(w -> w.contains(OTHER_DIR.toString())));

        stubQuorum(quorum(1, 2L, 100L, List.of(v1), List.of(replica(5, VOTER_2_DIR, 100L, 1000L, 1000L)), Map.of(1, n1)));
        var nodeMismatch = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2));
        assertEquals("NODE_MISMATCH", nodeMismatch.observer().status());
        assertTrue(nodeMismatch.warnings().stream().anyMatch(w -> w.contains("5")));
    }

    @Test void previewRejectsStaticQuorumMissingEpochNoLeaderDuplicateVoterOrEndpointCollision() {
        stubCluster("cluster-abc");

        stubKraftVersion(7L, (short) 0);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2))).getMessage().contains("kraft.version"));

        stubKraftVersion(7L, null);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2))).getMessage().contains("kraft.version"));

        stubKraftVersion(null, (short) 1);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2))).getMessage().contains("未报告"));

        stubKraftVersion(7L, (short) 1);
        stubQuorum(quorum(-1, 2L, 100L, List.of(), List.of(), Map.of()));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2))).getMessage().contains("无 Leader"));

        stubQuorum(initialQuorumWithObserver(100L, 1000L));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("1", VOTER_2_DIR.toString(), EP_2))).getMessage().contains("已在当前"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_1_DIR.toString(), EP_2))).getMessage().contains("已被现有 Voter"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(),
                        new EndpointInput("CONTROLLER", "127.0.0.1", "9093")))).getMessage().contains("9093"));
    }

    @Test void rejectsInvalidInputsAndUnauthorizedConnectionBeforeOpeningAdmin() {
        for (var badVoterId : Arrays.asList(null, "", " 1", "-1", "+1", "01", "1.5", "2147483648")) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.previewAddVoter(previewRequest(badVoterId, VOTER_2_DIR.toString(), EP_2)), String.valueOf(badVoterId));
        }
        for (var badDir : Arrays.asList(null, "", " " + VOTER_2_DIR, Uuid.ZERO_UUID.toString(), Uuid.ONE_UUID.toString(),
                "not-a-uuid", VOTER_2_DIR + "==", "ILZ5MPTeRWakmJu99uBJCB")) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.previewAddVoter(previewRequest("2", badDir, EP_2)), String.valueOf(badDir));
        }
        for (var badEp : List.of(
                new EndpointInput("controller", "127.0.0.1", "9095"),
                new EndpointInput(" CONTROLLER", "127.0.0.1", "9095"),
                new EndpointInput("CTRL://", "127.0.0.1", "9095"),
                new EndpointInput("CONTROLLER", "", "9095"),
                new EndpointInput("CONTROLLER", " 127.0.0.1", "9095"),
                new EndpointInput("CONTROLLER", "[::1]", "9095"),
                new EndpointInput("CONTROLLER", "127.0.0.1:9095", "9095"),
                new EndpointInput("CONTROLLER", "0.0.0.0", "9095"),
                new EndpointInput("CONTROLLER", "::", "9095"),
                new EndpointInput("CONTROLLER", "127.0.0.1", "0"),
                new EndpointInput("CONTROLLER", "127.0.0.1", "65536"),
                new EndpointInput("CONTROLLER", "127.0.0.1", "9095.0"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), badEp)), String.valueOf(badEp));
        }
        assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString())));
        assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(),
                        EP_2, new EndpointInput("CONTROLLER", "127.0.0.2", "9095"))));
        assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(),
                        new EndpointInput("A", "0:0:0:0:0:0:0:1", "9095"),
                        new EndpointInput("B", "::1", "9095"))));
        assertThrows(IllegalArgumentException.class,
                () -> service.previewAddVoter(new AddVoterPreviewRequest("32", "2", VOTER_2_DIR.toString(), List.of(EP_2))));

        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, () -> service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2)));
        verifyNoInteractions(admin);
    }

    private AddVoterRequest preparePlan() {
        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 1);
        stubQuorum(initialQuorumWithObserver(100L, 1000L));
        var plan = service.previewAddVoter(previewRequest("2", VOTER_2_DIR.toString(), EP_2, EP_2_IPV6));
        clearInvocations(admin);
        return new AddVoterRequest("31", plan.planId(), "cluster-abc");
    }

    @Test void addVoterSubmitsWithClusterIdReadsBackNewVoterAndConsumesPlan() {
        var req = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), expandedQuorum(2L, 105L));
        var addResult = mock(AddRaftVoterResult.class);
        when(addResult.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.addRaftVoter(eq(2), eq(VOTER_2_DIR), anySet(), any())).thenReturn(addResult);

        var report = service.addVoter(req);
        assertTrue(report.accepted());
        assertNull(report.error());
        assertNull(report.readbackError());
        assertTrue(report.voterPresent());
        assertTrue(report.directoryMatched());
        assertTrue(report.endpointsMatched());
        assertEquals(2, report.readback().replicas().size());

        var expectedEndpoints = Set.of(
                new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9095),
                new RaftVoterEndpoint("CONTROLLER_V6", "::1", 9096));
        verify(admin).addRaftVoter(eq(2), eq(VOTER_2_DIR), eq(expectedEndpoints),
                argThat(o -> o.timeoutMs() == 2500 && Optional.of("cluster-abc").equals(o.clusterId())));
        assertThrows(IllegalArgumentException.class, () -> service.addVoter(req));
    }

    @Test void planIsBoundToOperatorConnectionClusterIdAndConfirmation() {
        var operator = new Credentials();
        operator.setUsername("alice");
        CredentialsContext.set(operator);
        var valid = preparePlan();

        for (var invalid : List.of(
                new AddVoterRequest("32", valid.planId(), "cluster-abc"),
                new AddVoterRequest("31", valid.planId(), "cluster-abc "),
                new AddVoterRequest("31", valid.planId(), null),
                new AddVoterRequest("31", "unknown", "cluster-abc"))) {
            assertThrows(IllegalArgumentException.class, () -> service.addVoter(invalid));
        }
        operator.setUsername("bob");
        assertThrows(IllegalArgumentException.class, () -> service.addVoter(valid));
        verifyNoInteractions(admin);

        operator.setUsername("alice");
        stubCluster("other-cluster");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.addVoter(valid)).getMessage().contains("ID"));
        verify(admin, never()).addRaftVoter(anyInt(), any(), anySet(), any());
    }

    @Test void clusterAccessRecheckedForAddAndReadOnlyVerify() {
        var req = preparePlan();
        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, () -> service.addVoter(req));
        assertThrows(UnAuthorizedException.class, () -> service.verifyQuorum("31", "cluster-abc"));
        verifyNoInteractions(admin);
    }

    @Test void rechecksBeforeSubmitBlockDuplicateVoterOrDowngradedState() {
        var req = preparePlan();
        stubQuorum(expandedQuorum(2L, 105L));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.addVoter(req)).getMessage().contains("已在当前"));
        verify(admin, never()).addRaftVoter(anyInt(), any(), anySet(), any());
    }

    @Test void mapsKafkaErrorsCleanlyAndReadsBackActualQuorumEvenOnTimeout() {
        var authReq = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), initialQuorumWithObserver(100L, 1000L));
        var denied = mock(AddRaftVoterResult.class);
        when(denied.all()).thenReturn(failed(new ClusterAuthorizationException("secret-principal")));
        when(admin.addRaftVoter(anyInt(), any(), anySet(), any())).thenReturn(denied);
        var authReport = service.addVoter(authReq);
        assertFalse(authReport.accepted());
        assertTrue(authReport.error().contains("ALTER"));
        assertFalse(authReport.error().contains("secret-principal"));
        assertFalse(authReport.voterPresent());

        var invalidReq = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), initialQuorumWithObserver(100L, 1000L));
        var invalid = mock(AddRaftVoterResult.class);
        when(invalid.all()).thenReturn(failed(new InvalidRequestException("default listener CONTROLLER missing")));
        when(admin.addRaftVoter(anyInt(), any(), anySet(), any())).thenReturn(invalid);
        var invalidReport = service.addVoter(invalidReq);
        assertFalse(invalidReport.accepted());
        assertTrue(invalidReport.error().contains("default listener CONTROLLER missing"));

        var timeoutReq = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), expandedQuorum(2L, 105L));
        var timedOut = mock(AddRaftVoterResult.class);
        when(timedOut.all()).thenReturn(failed(new TimeoutException("internal-broker-host")));
        when(admin.addRaftVoter(anyInt(), any(), anySet(), any())).thenReturn(timedOut);
        var timeoutReport = service.addVoter(timeoutReq);
        assertFalse(timeoutReport.accepted());
        assertTrue(timeoutReport.error().contains("超时"));
        assertFalse(timeoutReport.error().contains("internal-broker-host"));
        assertTrue(timeoutReport.voterPresent());
        assertTrue(timeoutReport.directoryMatched());
        assertTrue(timeoutReport.endpointsMatched());
    }

    @Test void staleOrFailedReadbackNeverImpliesVoterStateAndVerifyQuorumWorksReadOnly() {
        var staleReq = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), expandedQuorum(1L, 99L));
        var ok = mock(AddRaftVoterResult.class);
        when(ok.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.addRaftVoter(anyInt(), any(), anySet(), any())).thenReturn(ok);
        var staleReport = service.addVoter(staleReq);
        assertTrue(staleReport.accepted());
        assertNull(staleReport.readback());
        assertTrue(staleReport.readbackError().contains("早于操作前"));

        var failedReadbackReq = preparePlan();
        var beforeQuorum = initialQuorumWithObserver(100L, 1000L);
        var quorumResult = mock(DescribeMetadataQuorumResult.class);
        when(admin.describeMetadataQuorum(any())).thenReturn(quorumResult);
        when(quorumResult.quorumInfo())
                .thenReturn(KafkaFuture.completedFuture(beforeQuorum))
                .thenReturn(failed(new TimeoutException("internal")));
        var failedReport = service.addVoter(failedReadbackReq);
        assertTrue(failedReport.accepted());
        assertNull(failedReport.readback());
        assertTrue(failedReport.readbackError().contains("超时"));

        var staleHwmReq = preparePlan();
        stubQuorum(initialQuorumWithObserver(100L, 1000L), expandedQuorum(2L, 99L));
        var staleHwmReport = service.addVoter(staleHwmReq);
        assertTrue(staleHwmReport.accepted());
        assertNull(staleHwmReport.readback());
        assertTrue(staleHwmReport.readbackError().contains("早于操作前"));

        stubQuorum(expandedQuorum(2L, 105L));
        var verified = service.verifyQuorum("31", "cluster-abc");
        assertEquals(2, verified.replicas().size());
        assertThrows(IllegalArgumentException.class, () -> service.verifyQuorum("31", "wrong-cluster"));
    }

    @Test void mapsDuplicateInconsistentClusterAndUnsupportedErrorsCleanly() {
        for (var entry : Map.of(
                new DuplicateVoterException("internal-dup"), "已在当前",
                new InconsistentClusterIdException("internal-id"), "集群 ID 不匹配",
                new UnsupportedVersionException("internal-ver"), "kraft.version").entrySet()) {
            var req = preparePlan();
            stubQuorum(initialQuorumWithObserver(100L, 1000L), initialQuorumWithObserver(100L, 1000L));
            var res = mock(AddRaftVoterResult.class);
            when(res.all()).thenReturn(failed(entry.getKey()));
            when(admin.addRaftVoter(anyInt(), any(), anySet(), any())).thenReturn(res);
            var report = service.addVoter(req);
            assertFalse(report.accepted());
            assertTrue(report.error().contains(entry.getValue()), report.error());
            assertFalse(report.error().contains("internal-"));
        }
    }
}
