package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ClientMetricsService.Change;
import io.github.xxd763795151.kcu.service.ClientMetricsService.Deletion;
import io.github.xxd763795151.kcu.service.impl.ClientMetricsServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.apache.kafka.clients.admin.AlterConfigOp.OpType.DELETE;
import static org.apache.kafka.clients.admin.AlterConfigOp.OpType.SET;
import static org.apache.kafka.common.config.ConfigResource.Type.CLIENT_METRICS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClientMetricsServiceTest {
    private static final ConfigResource TARGET = new ConfigResource(CLIENT_METRICS, "orders");
    private static final Map<String, String> ORIGINAL = Map.of("metrics", "*", "match", "client_id=orders-.*");
    private final Admin admin = mock(Admin.class);
    private final AlterConfigsResult writeResult = mock(AlterConfigsResult.class);
    private final ClientMetricsService service = new ClientMetricsServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(31L);
        context.setClusterName("dev");
        context.setRequestTimeoutMs(2300);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void emptyClusterNeedsNoDescribe() {
        listResources(List.of());
        assertTrue(service.list().items().isEmpty());
        verify(admin, never()).describeConfigs(anyCollection(), any());
    }

    @Test void preservesExplicitDefaultAndOtherRowsWhenOneDescribeFails() {
        var failed = new ConfigResource(CLIENT_METRICS, "failed");
        var removed = new ConfigResource(CLIENT_METRICS, "removed");
        var resources = List.of(removed, TARGET, failed);
        listResources(resources);
        var timeout = new KafkaFutureImpl<Config>();
        timeout.completeExceptionally(new TimeoutException("timeout"));
        var explicit = Map.of("interval.ms", "300000");
        describe(resources, Map.of(failed, timeout, TARGET, config(explicit), removed, config(Map.of())));

        var response = service.list();
        assertEquals("31", response.connectionId());
        assertEquals("dev", response.clusterName());
        var rows = response.items();
        assertEquals(3, rows.size());
        assertTrue(rows.get(0).error().contains("超时"));
        assertEquals(new ClientMetricsService.Subscription("orders", explicit, null), rows.get(1));
        assertNotNull(rows.get(2).error());
    }

    @Test void createsOnlyExplicitKeysWithAllSupportedSelectors() {
        describeTarget(Map.of());
        String match = "client_id=orders-.*,client_instance_id=.*,client_software_name=java,"
                + "client_software_version=4\\.4\\..*,client_source_address=127\\..*,client_source_port=\\d+";
        service.save(new Change("31", "orders", Map.of(), match, "one, two", "100"));
        verifyWrite(new AlterConfigOp(new ConfigEntry("match", match), SET),
                new AlterConfigOp(new ConfigEntry("metrics", "one,two"), SET),
                new AlterConfigOp(new ConfigEntry("interval.ms", "100"), SET));
    }

    @Test void editingResetsOnlyClearedOverridesInOneRequest() {
        describeTarget(ORIGINAL);
        service.save(new Change("31", "orders", ORIGINAL, "", "*", "3600000"));
        verifyWrite(new AlterConfigOp(new ConfigEntry("match", null), DELETE),
                new AlterConfigOp(new ConfigEntry("interval.ms", "3600000"), SET));
    }

    @Test void deletingRemovesEveryOverrideButNoDefaults() {
        describeTarget(ORIGINAL);
        service.delete(new Deletion("31", "orders", ORIGINAL, "orders"));
        verifyWrite(new AlterConfigOp(new ConfigEntry("match", null), DELETE),
                new AlterConfigOp(new ConfigEntry("metrics", null), DELETE));
    }

    @Test void editingCannotRecreateDeletedSubscription() {
        describeTarget(Map.of());
        assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", ORIGINAL, "", "*", "")));
        assertThrows(IllegalArgumentException.class, () -> service.delete(new Deletion("31", "orders", ORIGINAL, "orders")));
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
    }

    @Test void unchangedSubscriptionDoesNotSubmitEmptyOperations() {
        describeTarget(ORIGINAL);
        assertThrows(IllegalArgumentException.class, () -> service.save(
                new Change("31", "orders", ORIGINAL, ORIGINAL.get("match"), "*", "")));
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
    }

    @Test void timeoutDuringWriteDoesNotReportSuccess() {
        describeTarget(ORIGINAL);
        var timeout = new KafkaFutureImpl<Void>();
        timeout.completeExceptionally(new TimeoutException("timeout"));
        when(writeResult.all()).thenReturn(timeout);
        assertThrows(TimeoutException.class, () -> service.delete(new Deletion("31", "orders", ORIGINAL, "orders")));
    }

    @Test void staleRequestsAndDuplicateNamesNeverOverwriteSubscription() {
        describeTarget(ORIGINAL);
        var stale = Map.of("metrics", "*");
        assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", Map.of(), "", "*", "")));
        assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", stale, "", "x", "")));
        assertThrows(IllegalArgumentException.class, () -> service.delete(new Deletion("31", "orders", stale, "orders")));
        verify(admin, never()).incrementalAlterConfigs(anyMap(), any());
    }

    @Test void invalidInputCannotWidenScopeOrDeleteLastSettingThroughEdit() {
        for (String match : List.of("unknown=x", "client_id", "client_id=", "client_id=[", "client_id=a=b",
                "client_id=.*,,client_instance_id=x", "client_id=a, client_id=b")) {
            assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", ORIGINAL, match, "*", "")));
        }
        for (String metrics : List.of("x,x", ",x", "x, ", "a,,b")) {
            assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", ORIGINAL, "", metrics, "")));
        }
        for (String interval : List.of("99", "3600001", "100.5", "-1", "3000000000")) {
            assertThrows(IllegalArgumentException.class, () -> service.save(new Change("31", "orders", ORIGINAL, "", "*", interval)));
        }
        for (var change : List.of(new Change("31", "orders", ORIGINAL, "", "", ""),
                new Change("31", "orders", ORIGINAL, null, "*", ""),
                new Change("31", " ", Map.of(), "", "*", ""),
                new Change("32", "orders", ORIGINAL, "", "*", ""))) {
            assertThrows(IllegalArgumentException.class, () -> service.save(change));
        }
        assertThrows(IllegalArgumentException.class, () -> service.delete(new Deletion("32", "orders", ORIGINAL, "orders")));
        assertThrows(IllegalArgumentException.class, () -> service.delete(new Deletion("31", "orders", ORIGINAL, "other")));
        assertThrows(IllegalArgumentException.class, () -> service.delete(new Deletion("31", "orders", Map.of(), "orders")));
        verifyNoInteractions(admin);
    }

    private void listResources(List<ConfigResource> resources) {
        var result = mock(ListConfigResourcesResult.class);
        when(admin.listConfigResources(eq(Set.of(CLIENT_METRICS)), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(resources));
    }

    private KafkaFuture<Config> config(Map<String, String> overrides) {
        var defaults = Map.of("match", "", "metrics", "", "interval.ms", "300000");
        var entries = defaults.keySet().stream().map(key -> new ConfigEntry(key, overrides.getOrDefault(key, defaults.get(key)),
                overrides.containsKey(key) ? ConfigEntry.ConfigSource.DYNAMIC_CLIENT_METRICS_CONFIG : ConfigEntry.ConfigSource.DEFAULT_CONFIG,
                false, false, List.of(), ConfigEntry.ConfigType.UNKNOWN, null)).toList();
        return KafkaFuture.completedFuture(new Config(entries));
    }

    private void describeTarget(Map<String, String> overrides) {
        describe(Set.of(TARGET), Map.of(TARGET, config(overrides)));
        when(admin.incrementalAlterConfigs(anyMap(), any())).thenReturn(writeResult);
        when(writeResult.all()).thenReturn(KafkaFuture.completedFuture(null));
    }

    private void describe(Collection<ConfigResource> resources, Map<ConfigResource, KafkaFuture<Config>> values) {
        var result = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(eq(resources), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        when(result.values()).thenReturn(values);
    }

    private void verifyWrite(AlterConfigOp... ops) {
        verify(admin).incrementalAlterConfigs(eq(Map.of(TARGET, List.of(ops))),
                argThat(o -> !o.shouldValidateOnly() && o.timeoutMs() == 2300));
    }
}
