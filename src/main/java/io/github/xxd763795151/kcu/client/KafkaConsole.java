package io.github.xxd763795151.kcu.client;

import com.google.common.cache.CacheLoader;
import com.google.common.cache.RemovalListeners;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import io.github.xxd763795151.kcu.cache.TimeBasedCache;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.time.Duration;
import java.util.Properties;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.Function;
import org.apache.kafka.clients.admin.AbstractOptions;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 管理当前连接的 Kafka 客户端。Admin 和字符串 Producer 可缓存，Consumer 始终按次独占。 */
public class KafkaConsole {
    private static final Logger LOG = LoggerFactory.getLogger(KafkaConsole.class);
    private static final Duration CONSUMER_CLOSE_TIMEOUT = Duration.ofSeconds(3);
    private static final Executor CLOSER = Executors.newFixedThreadPool(2,
            new ThreadFactoryBuilder().setDaemon(true).setNameFormat("kcu-client-close-%d").build());
    private static final TimeBasedCache<ClientCacheKey, Admin> ADMINS =
            clientCache("admin", key -> Admin.create(key.settings()));
    private static final TimeBasedCache<ClientCacheKey, KafkaProducer<String, String>> PRODUCERS =
            clientCache("producer", ClientCacheKey::createProducer);

    private final KafkaConfig config;

    public KafkaConsole(KafkaConfig config) {
        this.config = config;
    }

    private static <C extends AutoCloseable> TimeBasedCache<ClientCacheKey, C> clientCache(
            String name, Function<ClientCacheKey, C> factory) {
        return new TimeBasedCache<>(CacheLoader.from(factory::apply), RemovalListeners.asynchronous(notification -> {
            try {
                notification.getValue().close();
                LOG.info("Closed expired {} connection: {}", name, notification.getKey());
            } catch (Exception ex) {
                LOG.warn("Cannot close expired {} connection {}: {}", name, notification.getKey(),
                        ex.getClass().getSimpleName());
            }
        }, CLOSER));
    }

    public static Properties getProps() {
        return brokerProperties(ContextConfigHolder.CONTEXT_CONFIG.get());
    }

    public static Properties brokerProperties(ContextConfig context) {
        return brokerProperties(context, null);
    }

    static Properties brokerProperties(ContextConfig context, Properties extra) {
        var props = new Properties();
        props.putAll(context.getProperties());
        if (extra != null) {
            props.putAll(extra);
        }
        props.remove(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG);
        // 以连接记录的地址为准，避免附加属性将请求重定向到其他集群。
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, context.getBootstrapServer());
        props.putIfAbsent(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, context.getRequestTimeoutMs());
        return props;
    }

    protected static int requestTimeoutMs() {
        return ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs();
    }

    protected <T extends AbstractOptions<T>> T withTimeoutMs(T options) {
        return options.timeoutMs(requestTimeoutMs());
    }

    public <T> T withAdminClient(Function<Admin, T> operation) {
        return useAdmin(ClientCacheKey.current(), operation);
    }

    protected <T> T withControllerAdmin(String addresses, Function<Admin, T> operation) {
        return useAdmin(ClientCacheKey.current().forControllers(addresses), operation);
    }

    private <T> T useAdmin(ClientCacheKey key, Function<Admin, T> operation) {
        if (config.isCacheAdminConnection()) {
            return operation.apply(ADMINS.get(key));
        }
        try (var admin = Admin.create(key.settings())) {
            return operation.apply(admin);
        }
    }

    protected <T> T withAdminClientAndCatchError(Function<Admin, ? extends T> operation,
                                                 Function<Exception, ? extends T> onError) {
        try {
            return withAdminClient(operation);
        } catch (Exception ex) {
            return onError.apply(ex);
        }
    }

    protected KafkaConsumer<byte[], byte[]> createConsumer(ClientCacheKey key) {
        return key.createConsumer();
    }

    protected void closeConsumer(KafkaConsumer<byte[], byte[]> consumer) {
        boolean interrupted = Thread.interrupted();
        try {
            consumer.close(CloseOptions.timeout(CONSUMER_CLOSE_TIMEOUT));
        } catch (Exception ex) {
            LOG.warn("Close consumer failed: {}", ex.getClass().getSimpleName());
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    protected <T> T withConsumerAndCatchError(Function<KafkaConsumer<byte[], byte[]>, ? extends T> operation,
                                              Function<Exception, ? extends T> onError, Properties extra) {
        var consumer = createConsumer(ClientCacheKey.forConsumer(extra));
        try {
            return operation.apply(consumer);
        } catch (Exception ex) {
            return onError.apply(ex);
        } finally {
            closeConsumer(consumer);
        }
    }

    protected <T> T withProducerAndCatchError(Function<KafkaProducer<String, String>, T> operation,
                                              Function<Exception, ? extends T> onError) {
        var key = ClientCacheKey.current();
        boolean cached = config.isCacheProducerConnection();
        var producer = cached ? PRODUCERS.get(key) : key.createProducer();
        try {
            return operation.apply(producer);
        } catch (Exception ex) {
            return onError.apply(ex);
        } finally {
            if (!cached) {
                producer.close();
            }
        }
    }

    protected <T> T withByteProducerAndCatchError(Function<KafkaProducer<byte[], byte[]>, T> operation,
                                                  Function<Exception, ? extends T> onError) {
        var producer = new KafkaProducer<>(getProps(), new ByteArraySerializer(), new ByteArraySerializer());
        try {
            return operation.apply(producer);
        } catch (Exception ex) {
            return onError.apply(ex);
        } finally {
            producer.close();
        }
    }
}
