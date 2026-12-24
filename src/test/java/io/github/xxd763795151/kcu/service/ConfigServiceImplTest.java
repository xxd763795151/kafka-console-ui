package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.AlterType;
import io.github.xxd763795151.kcu.beans.vo.ConfigEntryVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.ConfigServiceImpl;
import io.github.xxd763795151.kcu.client.ConfigConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.InvalidConfigurationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import static org.apache.kafka.clients.admin.AlterConfigOp.OpType.*;
import static org.apache.kafka.clients.admin.ConfigEntry.ConfigSource.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConfigServiceImplTest {
    private static final ConfigResource TOPIC = new ConfigResource(ConfigResource.Type.TOPIC, "orders");
    private static final String MS = "remote.copy.lag.ms";
    private static final String BYTES = "remote.copy.lag.bytes";
    private final Admin admin = mock(Admin.class);
    private final ConfigService service = new ConfigServiceImpl(new ConfigConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> query) {
            return query.apply(admin);
        }
    });

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setRequestTimeoutMs(2300);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void topicOverrideShowsFirstInheritedValueInKafkaPrecedenceOrder() {
        var override = mock(ConfigEntry.ConfigSynonym.class);
        when(override.source()).thenReturn(DYNAMIC_TOPIC_CONFIG);
        when(override.value()).thenReturn("60000");
        var broker = mock(ConfigEntry.ConfigSynonym.class);
        when(broker.source()).thenReturn(STATIC_BROKER_CONFIG);
        when(broker.value()).thenReturn("5000");
        var entry = new ConfigEntry(MS, "60000", DYNAMIC_TOPIC_CONFIG, false, false,
                List.of(override, broker), ConfigEntry.ConfigType.LONG, null);
        var result = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(eq(Set.of(TOPIC)),
                argThat(o -> o.includeSynonyms() && o.timeoutMs() == 2300))).thenReturn(result);
        when(result.values()).thenReturn(Map.of(TOPIC, KafkaFuture.completedFuture(new Config(List.of(entry)))));

        var response = service.getTopicConfig("orders");
        var value = (ConfigEntryVO) ((List<?>) response.getData()).get(0);
        assertEquals("60000", value.getValue());
        assertEquals("5000", value.getInheritedValue());
    }

    @Test void describeFailureDoesNotLookLikeAnEmptyConfiguration() {
        var result = mock(DescribeConfigsResult.class);
        when(admin.describeConfigs(anyCollection(), any())).thenReturn(result);
        var failed = new KafkaFutureImpl<Config>();
        failed.completeExceptionally(new TopicAuthorizationException("denied"));
        when(result.values()).thenReturn(Map.of(TOPIC, failed));
        var response = service.getTopicConfig("orders");
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertEquals("Kafka 拒绝授权", response.getMsg());
    }

    @Test void brokerAndLoggerUseDistinctResourcesAndClusterTimeout() {
        for (var type : List.of(ConfigResource.Type.BROKER, ConfigResource.Type.BROKER_LOGGER)) {
            var resource = new ConfigResource(type, "12");
            var entry = new ConfigEntry("key", "value");
            var result = mock(DescribeConfigsResult.class);
            when(admin.describeConfigs(eq(Set.of(resource)),
                    argThat(o -> !o.includeSynonyms() && o.timeoutMs() == 2300))).thenReturn(result);
            when(result.values()).thenReturn(Map.of(resource, KafkaFuture.completedFuture(new Config(List.of(entry)))));
            boolean logger = type == ConfigResource.Type.BROKER_LOGGER;
            var response = logger ? service.getBrokerLoggerConfig("12") : service.getBrokerConfig("12");
            assertEquals(List.of(ConfigEntryVO.from(entry)), response.getData());

            for (var action : AlterType.values()) {
                var expected = action == AlterType.SET ? new AlterConfigOp(entry, SET)
                        : new AlterConfigOp(new ConfigEntry("key", null), DELETE);
                var update = mock(AlterConfigsResult.class);
                when(update.all()).thenReturn(KafkaFuture.completedFuture(null));
                when(admin.incrementalAlterConfigs(eq(Map.of(resource, List.of(expected))),
                        argThat(o -> o.timeoutMs() == 2300))).thenReturn(update);
                var changed = logger ? service.alterBrokerLoggerConfig("12", entry, action)
                        : service.alterBrokerConfig("12", entry, action);
                assertEquals(0, changed.getCode());
            }
        }
    }

    @Test void invalidBrokerIdIsRejectedBeforeContactingKafka() {
        assertEquals(ResponseData.FAILED_CODE, service.getBrokerConfig("bad").getCode());
        assertEquals(ResponseData.FAILED_CODE,
                service.alterBrokerLoggerConfig("bad", new ConfigEntry("root", "INFO"), AlterType.SET).getCode());
        verifyNoInteractions(admin);
    }

    @Test void missingResourceAndDeniedBrokerQueriesAreFailures() {
        var result = mock(DescribeConfigsResult.class);
        when(result.values()).thenReturn(Map.of());
        when(admin.describeConfigs(anyCollection(), any())).thenReturn(result)
                .thenThrow(new ClusterAuthorizationException("denied"));
        assertEquals(ResponseData.FAILED_CODE, service.getBrokerConfig("3").getCode());
        assertEquals("Kafka 拒绝授权", service.getBrokerLoggerConfig("3").getMsg());
    }

    @Test void thresholdsUseOneIncrementalRequestWithoutRounding() {
        String max = Long.toString(Long.MAX_VALUE);
        expectUpdate(List.of(new AlterConfigOp(new ConfigEntry(MS, "-1"), SET),
                new AlterConfigOp(new ConfigEntry(BYTES, max), SET)), KafkaFuture.completedFuture(null));
        assertEquals(0, service.setRemoteCopyLag("orders", "-1", max).getCode());
    }

    @Test void singleEditLeavesOtherThresholdInheritedAndResetUsesDelete() {
        expectUpdate(List.of(new AlterConfigOp(new ConfigEntry(MS, "0"), SET)), KafkaFuture.completedFuture(null));
        assertEquals(0, service.setRemoteCopyLag("orders", "0", null).getCode());
        expectUpdate(List.of(new AlterConfigOp(new ConfigEntry(MS, null), DELETE)), KafkaFuture.completedFuture(null));
        assertEquals(0, service.alterTopicConfig("orders", new ConfigEntry(MS, "0"), AlterType.DELETE).getCode());
    }

    @Test void invalidLagNeverSendsAPartialChange() {
        for (String invalid : List.of("-2", "", "1.5", "9223372036854775808")) {
            assertEquals(ResponseData.FAILED_CODE, service.setRemoteCopyLag("orders", "0", invalid).getCode());
            assertEquals(ResponseData.FAILED_CODE,
                    service.alterTopicConfig("orders", new ConfigEntry(MS, invalid), AlterType.SET).getCode());
        }
        assertEquals(ResponseData.FAILED_CODE, service.setRemoteCopyLag("orders", null, null).getCode());
        verifyNoInteractions(admin);
    }

    @Test void ordinaryTopicSettingsKeepTheirOwnValueRules() {
        var entry = new ConfigEntry("local.retention.ms", "-2");
        expectUpdate(List.of(new AlterConfigOp(entry, SET)), KafkaFuture.completedFuture(null));
        assertEquals(0, service.alterTopicConfig("orders", entry, AlterType.SET).getCode());
    }

    @Test void kafkaRejectionIncludesCurrentRetentionLimit() {
        var failed = new KafkaFutureImpl<Void>();
        failed.completeExceptionally(new InvalidConfigurationException("Value must not exceed local.retention.bytes (effective value: 300)"));
        expectUpdate(List.of(new AlterConfigOp(new ConfigEntry(BYTES, "301"), SET)), failed);
        var response = service.setRemoteCopyLag("orders", null, "301");
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertTrue(response.getMsg().contains("local.retention.bytes"));
        assertTrue(response.getMsg().contains("300"));
    }

    private void expectUpdate(List<AlterConfigOp> operations, KafkaFuture<Void> future) {
        var result = mock(AlterConfigsResult.class);
        when(result.all()).thenReturn(future);
        when(admin.incrementalAlterConfigs(eq(Map.of(TOPIC, operations)), argThat(o -> o.timeoutMs() == 2300)))
                .thenReturn(result);
    }
}
