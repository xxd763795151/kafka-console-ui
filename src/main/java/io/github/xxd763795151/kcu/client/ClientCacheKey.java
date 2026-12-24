package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

/** 同一连接 ID 下，地址、认证或超时等有效配置变化后不再复用客户端。 */
public record ClientCacheKey(Long clusterId, Map<String, Object> settings) {
    private static final AtomicLong CONSUMER_SEQUENCE = new AtomicLong();

    public ClientCacheKey {
        settings = Map.copyOf(settings);
    }

    public static ClientCacheKey current() {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        return snapshot(context.getClusterInfoId(), KafkaConsole.brokerProperties(context));
    }

    static ClientCacheKey forConsumer(Properties extra) {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        var props = KafkaConsole.brokerProperties(context, extra);
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        return snapshot(context.getClusterInfoId(), props);
    }

    private static ClientCacheKey snapshot(Long clusterId, Properties props) {
        var settings = new HashMap<String, Object>();
        props.forEach((key, value) -> settings.put(key.toString(), value));
        return new ClientCacheKey(clusterId, settings);
    }

    ClientCacheKey forControllers(String addresses) {
        var controller = new HashMap<>(settings);
        controller.remove(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG);
        controller.put(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG, addresses);
        return new ClientCacheKey(clusterId, controller);
    }

    KafkaConsumer<byte[], byte[]> createConsumer() {
        var props = new HashMap<>(settings);
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "kcu-consumer-" + CONSUMER_SEQUENCE.incrementAndGet());
        return new KafkaConsumer<>(props, new ByteArrayDeserializer(), new ByteArrayDeserializer());
    }

    KafkaProducer<String, String> createProducer() {
        return new KafkaProducer<>(settings, new StringSerializer(), new StringSerializer());
    }

    @Override
    public String toString() {
        // settings 可能包含 SASL 凭据。
        return "cluster=" + clusterId;
    }
}
