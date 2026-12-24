package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.QuorumVoterService.AddVoterPreviewRequest;
import io.github.xxd763795151.kcu.service.QuorumVoterService.AddVoterRequest;
import io.github.xxd763795151.kcu.service.QuorumVoterService.EndpointInput;
import io.github.xxd763795151.kcu.service.QuorumVoterService.RemoveVoterPreviewRequest;
import io.github.xxd763795151.kcu.service.QuorumVoterService.RemoveVoterRequest;
import io.github.xxd763795151.kcu.service.impl.QuorumVoterServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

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
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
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

    private QuorumInfo threeVoterQuorum(long epoch, long hwm, long voter3Leo, Long voter3Fetch) {
        var v1 = replica(1, VOTER_1_DIR, 200L, 3000L, 3000L);
        var v2 = replica(2, VOTER_2_DIR, 200L, 3000L, 3000L);
        var v3 = replica(3, OTHER_DIR, voter3Leo, voter3Fetch, voter3Fetch);
        var n1 = node(1, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093));
        var n2 = node(2, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9095));
        var n3 = node(3, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9097));
        return quorum(1, epoch, hwm, List.of(v1, v2, v3), List.of(), Map.of(1, n1, 2, n2, 3, n3));
    }

    private RemoveVoterRequest prepareRemovePlan(int voterId, Uuid dir) {
        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 1);
        stubQuorum(threeVoterQuorum(3L, 200L, 200L, 3000L));
        var plan = service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", Integer.toString(voterId), dir.toString()));
        clearInvocations(admin);
        return new RemoveVoterRequest("31", plan.planId(), dir.toString());
    }

    @Test void previewRemoveVoterComputesFaultToleranceLeaderAndUnhealthyRemainingWarnings() {
        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 1);
        stubQuorum(threeVoterQuorum(3L, 200L, 150L, null));

        var planFollower = service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "2", VOTER_2_DIR.toString()));
        assertEquals("cluster-abc", planFollower.clusterId());
        assertEquals(1, planFollower.kraftVersion());
        assertFalse(planFollower.targetIsLeader());
        assertEquals(List.of(1, 2, 3), planFollower.currentVoterIds());
        assertEquals(List.of(1, 3), planFollower.remainingVoterIds());
        assertEquals(1, planFollower.currentFaultTolerance());
        assertEquals(0, planFollower.remainingFaultTolerance());
        assertEquals(List.of("CONTROLLER://127.0.0.1:9095"), planFollower.endpoints());
        assertTrue(planFollower.warnings().stream().anyMatch(w -> w.contains("容错能力")));
        assertTrue(planFollower.warnings().stream().anyMatch(w -> w.contains("节点 3")));

        var planLeader = service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "1", VOTER_1_DIR.toString()));
        assertTrue(planLeader.targetIsLeader());
        assertTrue(planLeader.warnings().stream().anyMatch(w -> w.contains("当前仲裁 Leader")));

        stubQuorum(expandedQuorum(2L, 105L));
        var planToOne = service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "2", VOTER_2_DIR.toString()));
        assertEquals(1, planToOne.remainingVoterCount());
        assertTrue(planToOne.warnings().stream().anyMatch(w -> w.contains("仅剩 1 个 Voter")));
    }

    @Test void previewRemoveVoterRejectsInvalidInputsStaticQuorumLastVoterAndMismatchedDirectory() {
        for (var bad : List.of(
                new RemoveVoterPreviewRequest("32", "2", VOTER_2_DIR.toString()),
                new RemoveVoterPreviewRequest("31", "-1", VOTER_2_DIR.toString()),
                new RemoveVoterPreviewRequest("31", "2.0", VOTER_2_DIR.toString()),
                new RemoveVoterPreviewRequest("31", "2", Uuid.ZERO_UUID.toString()),
                new RemoveVoterPreviewRequest("31", "2", "bad-uuid"))) {
            assertThrows(IllegalArgumentException.class, () -> service.previewRemoveVoter(bad));
        }
        verifyNoInteractions(admin);

        stubCluster("cluster-abc");
        stubKraftVersion(7L, (short) 0);
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "2", VOTER_2_DIR.toString())))
                .getMessage().contains("kraft.version"));

        stubKraftVersion(7L, (short) 1);
        stubQuorum(initialQuorumWithObserver(100L, 1000L));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "1", VOTER_1_DIR.toString())))
                .getMessage().contains("最后一个 Voter"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "2", VOTER_2_DIR.toString())))
                .getMessage().contains("不在当前"));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "1", OTHER_DIR.toString())))
                .getMessage().contains("目录 ID 已变化"));

        var zeroDirVoter = replica(2, Uuid.ZERO_UUID, 100L, 1000L, 1000L);
        stubQuorum(quorum(1, 2L, 100L, List.of(replica(1, VOTER_1_DIR, 100L, 1000L, 1000L), zeroDirVoter), List.of(), Map.of()));
        assertTrue(assertThrows(IllegalArgumentException.class,
                () -> service.previewRemoveVoter(new RemoveVoterPreviewRequest("31", "2", VOTER_2_DIR.toString())))
                .getMessage().contains("未报告目录 ID"));
    }

    @Test void removeVoterSubmitsWithClusterIdDetectsObserverDemotionAndConsumesPlan() {
        var req = prepareRemovePlan(2, VOTER_2_DIR);
        var after = quorum(1, 3L, 205L,
                List.of(replica(1, VOTER_1_DIR, 205L, 4000L, 4000L), replica(3, OTHER_DIR, 205L, 4000L, 4000L)),
                List.of(replica(2, VOTER_2_DIR, 205L, 4000L, 4000L)),
                Map.of(1, node(1, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9093)),
                        3, node(3, new RaftVoterEndpoint("CONTROLLER", "127.0.0.1", 9097))));
        stubQuorum(threeVoterQuorum(3L, 200L, 200L, 3000L), after);
        var removeRes = mock(RemoveRaftVoterResult.class);
        when(removeRes.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.removeRaftVoter(eq(2), eq(VOTER_2_DIR), any())).thenReturn(removeRes);

        var report = service.removeVoter(req);
        assertTrue(report.accepted());
        assertNull(report.error());
        assertNull(report.readbackError());
        assertTrue(report.voterRemoved());
        assertTrue(report.presentAsObserver());
        assertEquals(3, report.readback().replicas().size());
        verify(admin).removeRaftVoter(eq(2), eq(VOTER_2_DIR),
                argThat(o -> o.timeoutMs() == 2500 && Optional.of("cluster-abc").equals(o.clusterId())));
        assertThrows(IllegalArgumentException.class, () -> service.removeVoter(req));
    }

    @Test void removePlanBoundToOperatorConnectionClusterDirectoryAndRechecksBeforeSubmit() {
        var operator = new Credentials();
        operator.setUsername("alice");
        CredentialsContext.set(operator);
        var valid = prepareRemovePlan(2, VOTER_2_DIR);

        for (var invalid : List.of(
                new RemoveVoterRequest("32", valid.planId(), VOTER_2_DIR.toString()),
                new RemoveVoterRequest("31", valid.planId(), "cluster-abc"),
                new RemoveVoterRequest("31", valid.planId(), VOTER_2_DIR + " "),
                new RemoveVoterRequest("31", valid.planId(), null),
                new RemoveVoterRequest("31", "unknown", VOTER_2_DIR.toString()))) {
            assertThrows(IllegalArgumentException.class, () -> service.removeVoter(invalid));
        }
        operator.setUsername("bob");
        assertThrows(IllegalArgumentException.class, () -> service.removeVoter(valid));
        verifyNoInteractions(admin);

        operator.setUsername("alice");
        stubCluster("different-cluster");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.removeVoter(valid)).getMessage().contains("ID"));
        verify(admin, never()).removeRaftVoter(anyInt(), any(), any());

        var staleTarget = prepareRemovePlan(2, VOTER_2_DIR);
        stubQuorum(initialQuorumWithObserver(100L, 1000L));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.removeVoter(staleTarget)).getMessage().contains("不在当前"));
        verify(admin, never()).removeRaftVoter(anyInt(), any(), any());

        var deniedPlan = prepareRemovePlan(2, VOTER_2_DIR);
        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, () -> service.removeVoter(deniedPlan));
        verifyNoInteractions(admin);
    }

    @Test void removeVoterMapsErrorsCleanlyAndHandlesTimeoutStaleAndFailedReadback() {
        for (var entry : Map.of(
                new ClusterAuthorizationException("secret-user"), "ALTER",
                new VoterNotFoundException("internal-vnf"), "不在当前",
                new InconsistentClusterIdException("internal-cid"), "集群 ID 不匹配",
                new UnsupportedVersionException("internal-uv"), "kraft.version",
                new InvalidRequestException("invalid directory id"), "invalid directory id").entrySet()) {
            var req = prepareRemovePlan(2, VOTER_2_DIR);
            stubQuorum(threeVoterQuorum(3L, 200L, 200L, 3000L), threeVoterQuorum(3L, 200L, 200L, 3000L));
            var res = mock(RemoveRaftVoterResult.class);
            when(res.all()).thenReturn(failed(entry.getKey()));
            when(admin.removeRaftVoter(anyInt(), any(), any())).thenReturn(res);
            var report = service.removeVoter(req);
            assertFalse(report.accepted());
            assertTrue(report.error().contains(entry.getValue()), report.error());
            assertFalse(report.error().contains("internal-"));
            assertFalse(report.error().contains("secret-"));
            assertFalse(report.voterRemoved());
        }

        var timeoutReq = prepareRemovePlan(2, VOTER_2_DIR);
        var removedAfterTimeout = quorum(1, 3L, 205L,
                List.of(replica(1, VOTER_1_DIR, 205L, 4000L, 4000L), replica(3, OTHER_DIR, 205L, 4000L, 4000L)),
                List.of(), Map.of());
        stubQuorum(threeVoterQuorum(3L, 200L, 200L, 3000L), removedAfterTimeout);
        var timedOut = mock(RemoveRaftVoterResult.class);
        when(timedOut.all()).thenReturn(failed(new TimeoutException("internal-host")));
        when(admin.removeRaftVoter(anyInt(), any(), any())).thenReturn(timedOut);
        var timeoutReport = service.removeVoter(timeoutReq);
        assertFalse(timeoutReport.accepted());
        assertTrue(timeoutReport.error().contains("超时"));
        assertFalse(timeoutReport.error().contains("internal-host"));
        assertTrue(timeoutReport.voterRemoved());

        var leaderResignReq = prepareRemovePlan(1, VOTER_1_DIR);
        var beforeLeader = threeVoterQuorum(3L, 200L, 200L, 3000L);
        var qr = mock(DescribeMetadataQuorumResult.class);
        when(admin.describeMetadataQuorum(any())).thenReturn(qr);
        when(qr.quorumInfo())
                .thenReturn(KafkaFuture.completedFuture(beforeLeader))
                .thenReturn(failed(new NotLeaderOrFollowerException("election")));
        var ok = mock(RemoveRaftVoterResult.class);
        when(ok.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.removeRaftVoter(anyInt(), any(), any())).thenReturn(ok);
        var leaderReport = service.removeVoter(leaderResignReq);
        assertTrue(leaderReport.accepted());
        assertNull(leaderReport.readback());
        assertNotNull(leaderReport.readbackError());

        var staleReq = prepareRemovePlan(2, VOTER_2_DIR);
        stubQuorum(threeVoterQuorum(3L, 200L, 200L, 3000L), threeVoterQuorum(2L, 199L, 199L, 2900L));
        var staleReport = service.removeVoter(staleReq);
        assertTrue(staleReport.accepted());
        assertNull(staleReport.readback());
        assertTrue(staleReport.readbackError().contains("早于操作前"));
    }
}
