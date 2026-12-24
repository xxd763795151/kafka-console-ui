package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.AlterConfigsOptions;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.DescribeConfigsOptions;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.ConfigResource.Type;
import org.apache.kafka.common.internals.Topic;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public class ConfigConsole extends KafkaConsole {
    public ConfigConsole(KafkaConfig config) {
        super(config);
    }

    public List<ConfigEntry> getConfig(Type type, String name) {
        var resource = resource(type, name);
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DescribeConfigsOptions().includeSynonyms(type == Type.TOPIC));
            var future = admin.describeConfigs(Set.of(resource), options).values().get(resource);
            if (future == null) {
                throw new KafkaException("Missing configuration for " + resource);
            }
            return List.copyOf(await(future, options.timeoutMs()).entries());
        });
    }

    public void alterConfigs(Type type, String name, Collection<AlterConfigOp> changes) {
        var resource = resource(type, name);
        withAdminClient(admin -> {
            var options = withTimeoutMs(new AlterConfigsOptions());
            return await(admin.incrementalAlterConfigs(Map.of(resource, changes), options).all(), options.timeoutMs());
        });
    }

    private static ConfigResource resource(Type type, String name) {
        switch (type) {
            case TOPIC -> Topic.validate(name);
            case BROKER, BROKER_LOGGER -> {
                if (type == Type.BROKER || !name.isEmpty()) {
                    try {
                        Integer.parseInt(name);
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("Broker ID 必须是整数");
                    }
                }
            }
            default -> throw new IllegalArgumentException("Invalid entity type: " + type);
        }
        return new ConfigResource(type, name);
    }
}
