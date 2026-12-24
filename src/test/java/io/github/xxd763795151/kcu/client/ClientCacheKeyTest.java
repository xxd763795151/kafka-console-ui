package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientCacheKeyTest {
    private final ContextConfig context = new ContextConfig();

    @BeforeEach
    void selectCluster() {
        context.setClusterInfoId(1L);
        context.setBootstrapServer("localhost:9092");
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach
    void clearContext() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test
    void credentialsAndClusterIdentityArePartOfTheKey() {
        context.getProperties().setProperty("sasl.jaas.config", "test-setting");
        ClientCacheKey first = ClientCacheKey.current();
        assertEquals(first, ClientCacheKey.current());
        assertEquals("cluster=1", first.toString());
        assertThrows(UnsupportedOperationException.class, () -> first.settings().clear());
        context.getProperties().setProperty("sasl.jaas.config", "changed-setting");
        assertNotEquals(first, ClientCacheKey.current());
        context.getProperties().setProperty("sasl.jaas.config", "test-setting");
        context.setClusterInfoId(2L);
        assertNotEquals(first, ClientCacheKey.current());
    }

    @Test
    void controllerAndBrokerUseSeparateEndpointsAndRetainClusterSettings() {
        context.getProperties().setProperty("bootstrap.controllers", "localhost:9093");
        context.getProperties().setProperty("security.protocol", "SSL");
        var broker = ClientCacheKey.current();
        var controller = broker.forControllers("localhost:9093");
        assertFalse(broker.settings().containsKey("bootstrap.controllers"));
        assertFalse(controller.settings().containsKey("bootstrap.servers"));
        assertEquals("localhost:9093", controller.settings().get("bootstrap.controllers"));
        assertEquals("SSL", controller.settings().get("security.protocol"));
        assertEquals(broker.clusterId(), controller.clusterId());
        assertNotEquals(broker, controller);
        assertEquals("localhost:9093", context.getProperties().getProperty("bootstrap.controllers"));
    }

    @Test
    void usesSnapshotOfEffectiveConsumerProperties() {
        var extra = new Properties();
        context.getProperties().setProperty("group.id", "default-group");
        extra.setProperty("group.id", "first-group");
        ClientCacheKey first = ClientCacheKey.forConsumer(extra);
        extra.setProperty("group.id", "second-group");
        assertNotEquals(first, ClientCacheKey.forConsumer(extra));
        extra.setProperty("group.id", "first-group");
        context.getProperties().setProperty("group.id", "other-default");
        assertEquals(first, ClientCacheKey.forConsumer(extra));
    }

    @Test
    void extraSettingsCannotRedirectConsumerOrEnableAutoCommit() {
        var extra = new Properties();
        extra.setProperty("bootstrap.servers", "other:9092");
        extra.setProperty("bootstrap.controllers", "other:9093");
        extra.setProperty("enable.auto.commit", "true");
        var key = ClientCacheKey.forConsumer(extra);
        assertEquals("localhost:9092", key.settings().get("bootstrap.servers"));
        assertFalse(key.settings().containsKey("bootstrap.controllers"));
        assertEquals("false", key.settings().get("enable.auto.commit"));
        assertEquals("true", extra.getProperty("enable.auto.commit"));
        assertTrue(context.getProperties().isEmpty());
    }
}
