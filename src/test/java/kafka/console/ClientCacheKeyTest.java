package kafka.console;

import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import java.util.Properties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ClientCacheKeyTest {
    private final ContextConfig context = new ContextConfig();
    private final Properties extra = new Properties();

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
        ClientCacheKey first = ClientCacheKey.current(extra);
        assertEquals(first, ClientCacheKey.current(extra));
        assertFalse(first.toString().contains("test-setting"));
        context.getProperties().setProperty("sasl.jaas.config", "changed-setting");
        assertNotEquals(first, ClientCacheKey.current(extra));
        context.getProperties().setProperty("sasl.jaas.config", "test-setting");
        context.setClusterInfoId(2L);
        assertNotEquals(first, ClientCacheKey.current(extra));
    }

    @Test
    void controllerAndBrokerUseSeparateEndpointsAndRetainClusterSettings() {
        context.getProperties().setProperty("bootstrap.controllers", "localhost:9093");
        context.getProperties().setProperty("security.protocol", "SSL");
        var broker = ClientCacheKey.current(extra);
        var controller = broker.forControllers("localhost:9093");
        assertFalse(broker.settings().contains("bootstrap.controllers"));
        assertFalse(controller.settings().contains("bootstrap.servers"));
        assertEquals("localhost:9093", controller.settings().apply("bootstrap.controllers"));
        assertEquals("SSL", controller.settings().apply("security.protocol"));
        assertEquals(broker.clusterId(), controller.clusterId());
        assertNotEquals(broker, controller);
        assertEquals("localhost:9093", context.getProperties().getProperty("bootstrap.controllers"));
    }

    @Test
    void usesSnapshotOfEffectiveConsumerProperties() {
        context.getProperties().setProperty("group.id", "default-group");
        extra.setProperty("group.id", "first-group");
        ClientCacheKey first = ClientCacheKey.current(extra);
        extra.setProperty("group.id", "second-group");
        assertNotEquals(first, ClientCacheKey.current(extra));
        extra.setProperty("group.id", "first-group");
        context.getProperties().setProperty("group.id", "other-default");
        assertEquals(first, ClientCacheKey.current(extra));
    }
}
