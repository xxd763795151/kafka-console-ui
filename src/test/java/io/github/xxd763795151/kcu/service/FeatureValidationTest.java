package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.DiagnosticsService.FeatureTarget;
import io.github.xxd763795151.kcu.service.DiagnosticsService.FeatureUpgradeRequest;
import io.github.xxd763795151.kcu.service.DiagnosticsService.FeatureValidationRequest;
import io.github.xxd763795151.kcu.service.impl.DiagnosticsServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.InvalidUpdateVersionException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FeatureValidationTest {
    private static final String METADATA = "metadata.version";
    private static final String ELR = "eligible.leader.replicas.version";
    private static final String GROUP = "group.version";
    private static final FeatureTarget UPGRADE = new FeatureTarget(METADATA, (short) 21, "23");
    private static final FeatureTarget ENABLE = new FeatureTarget(ELR, null, "1");
    private static final FeatureTarget DISABLE = new FeatureTarget(GROUP, (short) 1, "0");
    private final Admin admin = mock(Admin.class);
    private final ClusterRoleRelationService clusterRoles = mock();
    private final DiagnosticsService service = new DiagnosticsServiceImpl(new KafkaConfig(), clusterRoles) {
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
        CredentialsContext.remove();
    }

    private static FeatureValidationRequest request(FeatureTarget... targets) {
        return new FeatureValidationRequest("31", Arrays.asList(targets));
    }

    private static FinalizedVersionRange level(int value) {
        return new FinalizedVersionRange((short) value, (short) value);
    }

    private static FeatureMetadata metadata(long epoch) {
        var metadata = mock(FeatureMetadata.class);
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.of(epoch));
        when(metadata.finalizedFeatures()).thenReturn(Map.of(METADATA, level(21), GROUP, level(1)));
        when(metadata.supportedFeatures()).thenReturn(Map.of(
                METADATA, new SupportedVersionRange((short) 7, (short) 33),
                ELR, new SupportedVersionRange((short) 0, (short) 1),
                GROUP, new SupportedVersionRange((short) 0, (short) 1)));
        return metadata;
    }

    private static <T> KafkaFuture<T> failed(Exception error) {
        var future = new KafkaFutureImpl<T>();
        future.completeExceptionally(error);
        return future;
    }

    private void describe(FeatureMetadata before, KafkaFuture<FeatureMetadata> after) {
        var result = mock(DescribeFeaturesResult.class);
        when(admin.describeFeatures(any())).thenReturn(result);
        when(result.featureMetadata()).thenReturn(KafkaFuture.completedFuture(before)).thenReturn(after);
    }

    private void responses(Map<String, KafkaFuture<Void>> futures) {
        var result = batch(futures);
        when(admin.updateFeatures(anyMap(), any())).thenReturn(result);
    }

    private UpdateFeaturesResult batch(Map<String, KafkaFuture<Void>> futures) {
        var result = mock(UpdateFeaturesResult.class);
        when(result.values()).thenReturn(futures);
        return result;
    }

    @Test void validatesDependenciesTogetherWithSafeDowngradeThenComparesLevelsNotEpochs() {
        describe(metadata(9), KafkaFuture.completedFuture(metadata(Long.MAX_VALUE)));
        responses(Map.of(ELR, KafkaFuture.completedFuture(null), METADATA, KafkaFuture.completedFuture(null),
                GROUP, KafkaFuture.completedFuture(null)));
        var validation = service.validateFeatures(request(UPGRADE, ENABLE, DISABLE));
        assertEquals(List.of(METADATA, ELR, GROUP), validation.results().stream().map(DiagnosticsService.FeatureResult::name).toList());
        assertTrue(validation.results().stream().allMatch(r -> r.error() == null));
        assertTrue(validation.changed().isEmpty());
        assertNull(validation.upgrade());
        assertFalse(validation.submitted());
        assertEquals(Long.toString(Long.MAX_VALUE), validation.readback().epoch());
        assertNull(validation.readbackError());
        var order = inOrder(admin);
        order.verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2300));
        order.verify(admin).updateFeatures(eq(Map.of(
                METADATA, new FeatureUpdate((short) 23, FeatureUpdate.UpgradeType.UPGRADE),
                ELR, new FeatureUpdate((short) 1, FeatureUpdate.UpgradeType.UPGRADE),
                GROUP, new FeatureUpdate((short) 0, FeatureUpdate.UpgradeType.SAFE_DOWNGRADE))),
                argThat(o -> o.validateOnly() && o.timeoutMs() == 2300));
        order.verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2300));
        verifyNoMoreInteractions(admin);
    }

    @Test void preservesDependencyErrorsSuccessAndMissingResultsInTheSameRequest() {
        var snapshot = metadata(9);
        describe(snapshot, KafkaFuture.completedFuture(snapshot));
        responses(Map.of(METADATA, KafkaFuture.completedFuture(null),
                ELR, failed(new InvalidUpdateVersionException("depends on metadata.version level 23"))));
        var validation = service.validateFeatures(request(UPGRADE, ENABLE, DISABLE));
        assertNull(validation.results().get(0).error());
        assertEquals("depends on metadata.version level 23", validation.results().get(1).error());
        assertNull(validation.upgrade());
        assertTrue(validation.results().get(2).error().contains("未返回"));
        assertTrue(validation.changed().isEmpty());
    }

    @Test void rejectsUntrustedConnectionAndForbiddenClusterBeforeOpeningAdmin() {
        assertThrows(IllegalArgumentException.class, () -> service.validateFeatures(
                new FeatureValidationRequest("32", List.of(UPGRADE))));
        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, () -> service.validateFeatures(request(ENABLE)));
        verifyNoInteractions(admin);
    }

    @Test void malformedUnknownDuplicateOutOfRangeOrStaleTargetsNeverReachUpdate() {
        var snapshot = metadata(9);
        describe(snapshot, KafkaFuture.completedFuture(snapshot));
        for (var value : Arrays.asList(null, "", " 1", "-1", "+1", "1.0", "1e2", "0", "6", "21", "34", "32768", "999999")) {
            assertThrows(IllegalArgumentException.class, () -> service.validateFeatures(
                    request(ENABLE, new FeatureTarget(METADATA, (short) 21, value))), value);
        }
        for (var invalid : List.of(request(), request(ENABLE, null), request(ENABLE, ENABLE),
                request(new FeatureTarget("other", null, "1")), request(new FeatureTarget(GROUP, null, "0")),
                request(new FeatureTarget(METADATA, (short) 22, "23")), request(new FeatureTarget(ELR, null, "0")))) {
            assertThrows(IllegalArgumentException.class, () -> service.validateFeatures(invalid));
        }
        when(snapshot.finalizedFeaturesEpoch()).thenReturn(Optional.empty());
        assertThrows(IllegalArgumentException.class, () -> service.validateFeatures(request(ENABLE)));
        verify(admin, never()).updateFeatures(anyMap(), any());
    }

    @Test void reportsChangesToUnselectedAddedAndRemovedFeatures() {
        var after = metadata(10);
        when(after.finalizedFeatures()).thenReturn(Map.of(METADATA, level(22), ELR, level(1)));
        describe(metadata(9), KafkaFuture.completedFuture(after));
        responses(Map.of(ENABLE.name(), KafkaFuture.completedFuture(null)));
        var validation = service.validateFeatures(request(ENABLE));
        assertEquals(List.of(ELR, GROUP, METADATA), validation.changed());
        assertNull(validation.upgrade());
        assertNull(validation.readbackError());
    }

    @Test void olderOrMissingReadbackEpochCannotConfirmUnchangedLevels() {
        var missing = metadata(10);
        when(missing.finalizedFeaturesEpoch()).thenReturn(Optional.empty());
        responses(Map.of(ELR, KafkaFuture.completedFuture(null)));
        for (var after : List.of(metadata(8), missing)) {
            describe(metadata(9), KafkaFuture.completedFuture(after));
            var validation = service.validateFeatures(request(ENABLE));
            assertNull(validation.results().get(0).error());
            assertNull(validation.changed());
            assertNull(validation.readback());
            assertTrue(validation.readbackError().contains("Epoch"));
        }
    }

    @Test void readbackFailureDoesNotHideResultsOrImplyUnchangedLevels() {
        describe(metadata(9), failed(new TimeoutException("internal")));
        responses(Map.of(METADATA, KafkaFuture.completedFuture(null),
                ELR, failed(new ClusterAuthorizationException("internal")),
                GROUP, failed(new UnsupportedVersionException("internal"))));
        var validation = service.validateFeatures(request(UPGRADE, ENABLE, DISABLE));
        assertNull(validation.results().get(0).error());
        assertTrue(validation.results().get(1).error().contains("ALTER"));
        assertTrue(validation.results().get(2).error().contains("不支持"));
        assertNull(validation.changed());
        assertNull(validation.readback());
        assertTrue(validation.readbackError().contains("超时"));
        assertFalse(validation.toString().contains("internal"));
        verify(admin).updateFeatures(anyMap(), argThat(UpdateFeaturesOptions::validateOnly));
    }

    private void cluster(String id) {
        var result = mock(DescribeClusterResult.class);
        when(result.clusterId()).thenReturn(KafkaFuture.completedFuture(id));
        when(admin.describeCluster(any())).thenReturn(result);
    }

    private Map<String, KafkaFuture<Void>> passed() {
        return Map.of(METADATA, KafkaFuture.completedFuture(null), ELR, KafkaFuture.completedFuture(null));
    }

    private FeatureUpgradeRequest preview() {
        cluster("kafka-1");
        describe(metadata(8), KafkaFuture.completedFuture(metadata(9)));
        responses(passed());
        var report = service.validateFeatures(request(UPGRADE, ENABLE));
        assertFalse(report.submitted());
        assertEquals("kafka-1", report.upgrade().clusterId());
        verify(admin).updateFeatures(anyMap(), argThat(UpdateFeaturesOptions::validateOnly));
        clearInvocations(admin);
        return new FeatureUpgradeRequest("31", report.upgrade().id(), "kafka-1");
    }

    @Test void upgradesOnlyPreparedTargetsAfterFreshValidationAndReadsActualLevels() {
        var request = preview();
        var initial = metadata(10);
        var after = metadata(12);
        when(after.finalizedFeatures()).thenReturn(Map.of(METADATA, level(23), ELR, level(1), GROUP, level(1)));
        var described = mock(DescribeFeaturesResult.class);
        when(admin.describeFeatures(any())).thenReturn(described);
        when(described.featureMetadata()).thenReturn(KafkaFuture.completedFuture(initial))
                .thenReturn(KafkaFuture.completedFuture(initial)).thenReturn(KafkaFuture.completedFuture(after));
        var report = service.upgradeFeatures(request);
        assertTrue(report.submitted());
        assertNull(report.upgrade());
        assertEquals(List.of(ELR, METADATA), report.changed());
        assertEquals("12", report.readback().epoch());
        assertTrue(report.results().stream().allMatch(r -> r.error() == null));
        var expected = Map.of(METADATA, new FeatureUpdate((short) 23, FeatureUpdate.UpgradeType.UPGRADE),
                ELR, new FeatureUpdate((short) 1, FeatureUpdate.UpgradeType.UPGRADE));
        var order = inOrder(admin);
        order.verify(admin).describeCluster(argThat(o -> o.timeoutMs() == 2300));
        order.verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2300));
        order.verify(admin).updateFeatures(eq(expected), argThat(o -> o.validateOnly() && o.timeoutMs() == 2300));
        order.verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2300));
        order.verify(admin).updateFeatures(eq(expected), argThat(o -> !o.validateOnly() && o.timeoutMs() == 2300));
        order.verify(admin).describeFeatures(argThat(o -> o.timeoutMs() == 2300));
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(request));
        verifyNoMoreInteractions(admin);
    }

    @Test void absentClusterIdKeepsPreviewAvailableButCannotIssuePlan() {
        cluster(null);
        describe(metadata(8), KafkaFuture.completedFuture(metadata(9)));
        responses(passed());
        var report = service.validateFeatures(request(UPGRADE));
        assertNull(report.upgrade().id());
        assertTrue(report.upgrade().error().contains("集群 ID"));
        assertNotNull(report.readback());
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(new FeatureUpgradeRequest("31", null, null)));
        verify(admin, never()).updateFeatures(anyMap(), argThat(o -> !o.validateOnly()));
    }

    @Test void planIsBoundToOperatorConnectionClusterAndConfirmation() {
        var operator = new Credentials();
        operator.setUsername("operator");
        CredentialsContext.set(operator);
        var valid = preview();
        for (var invalid : List.of(new FeatureUpgradeRequest("32", valid.planId(), "kafka-1"),
                new FeatureUpgradeRequest("31", valid.planId(), "kafka-1 "),
                new FeatureUpgradeRequest("31", valid.planId(), null),
                new FeatureUpgradeRequest("31", "unknown", "kafka-1"))) {
            assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(invalid));
        }
        operator.setUsername("other");
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(valid));
        verifyNoInteractions(admin);
        operator.setUsername("operator");
        cluster("different");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(valid)).getMessage().contains("ID"));
        verify(admin, never()).updateFeatures(anyMap(), any());
    }

    @Test void clusterAccessIsRecheckedForUpgradeAndReadOnlyVerification() {
        var request = preview();
        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, () -> service.upgradeFeatures(request));
        assertThrows(UnAuthorizedException.class, () -> service.verifyFeatureUpgrade("31", "kafka-1"));
        verifyNoInteractions(admin);
    }

    @Test void refusesSnapshotsOlderThanThePreviewReadback() {
        var request = preview();
        describe(metadata(8), KafkaFuture.completedFuture(metadata(10)));
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(request));
        verify(admin, never()).updateFeatures(anyMap(), any());
    }

    @Test void unselectedChangeDuringRecheckBlocksEntireUpgrade() {
        var request = preview();
        var changed = metadata(12);
        when(changed.finalizedFeatures()).thenReturn(Map.of(METADATA, level(21)));
        describe(metadata(10), KafkaFuture.completedFuture(changed));
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(request));
        verify(admin).updateFeatures(anyMap(), argThat(UpdateFeaturesOptions::validateOnly));
        verify(admin, never()).updateFeatures(anyMap(), argThat(o -> !o.validateOnly()));
    }

    @Test void failedRecheckNeverWritesEvenWhenOtherTargetsPassed() {
        var request = preview();
        responses(Map.of(ELR, failed(new InvalidUpdateVersionException("dependency")), METADATA, KafkaFuture.completedFuture(null)));
        var report = service.upgradeFeatures(request);
        assertFalse(report.submitted());
        assertNull(report.upgrade());
        assertEquals("dependency", report.results().get(1).error());
        assertNull(report.results().get(0).error());
        verify(admin, never()).updateFeatures(anyMap(), argThat(o -> !o.validateOnly()));
    }

    @Test void ambiguousPartialWriteIsReadBackOnceAndNeverRetried() {
        var request = preview();
        var success = batch(passed());
        var partial = batch(Map.of(METADATA, KafkaFuture.completedFuture(null), ELR, failed(new TimeoutException("private"))));
        when(admin.updateFeatures(anyMap(), any())).thenReturn(success).thenReturn(partial);
        var report = service.upgradeFeatures(request);
        assertTrue(report.submitted());
        assertNull(report.results().get(0).error());
        assertTrue(report.results().get(1).error().contains("未确认"));
        assertFalse(report.toString().contains("private"));
        assertTrue(report.changed().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(request));
        assertEquals("9", service.verifyFeatureUpgrade("31", "kafka-1").epoch());
        assertThrows(IllegalArgumentException.class, () -> service.verifyFeatureUpgrade("31", "other"));
        verify(admin, times(2)).updateFeatures(anyMap(), any());
        verify(admin, times(4)).describeFeatures(any());
    }

    @Test void failedReadbackRetainsSuccessfulWriteResultsAndConsumesPlan() {
        var request = preview();
        var described = mock(DescribeFeaturesResult.class);
        var before = KafkaFuture.completedFuture(metadata(11));
        when(admin.describeFeatures(any())).thenReturn(described);
        when(described.featureMetadata()).thenReturn(before).thenReturn(before).thenReturn(failed(new TimeoutException("private")));
        var report = service.upgradeFeatures(request);
        assertTrue(report.submitted());
        assertTrue(report.results().stream().allMatch(r -> r.error() == null));
        assertNull(report.readback());
        assertTrue(report.readbackError().contains("超时"));
        assertThrows(IllegalArgumentException.class, () -> service.upgradeFeatures(request));
        verify(admin, times(2)).updateFeatures(anyMap(), any());
    }
}
