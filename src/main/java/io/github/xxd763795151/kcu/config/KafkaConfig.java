package io.github.xxd763795151.kcu.config;

import java.util.Properties;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:21:12
 **/
@Configuration
@ConfigurationProperties(prefix = "kafka.config")
public class KafkaConfig {

    private String bootstrapServer;

    private String zookeeperAddr;

    private Properties properties;

    private boolean cacheAdminConnection;

    private boolean cacheProducerConnection;

    private boolean cacheConsumerConnection;

    private int consumerConfirmThreshold = 50;

    private Set<String> allowedBootstrapAddresses = Set.of();

    public Set<String> getAllowedBootstrapAddresses() {
        return allowedBootstrapAddresses;
    }

    public void setAllowedBootstrapAddresses(Set<String> addresses) {
        allowedBootstrapAddresses = Set.copyOf(addresses);
    }

    public int getConsumerConfirmThreshold() {
        return consumerConfirmThreshold;
    }

    public void setConsumerConfirmThreshold(int consumerConfirmThreshold) {
        if (consumerConfirmThreshold < 1) {
            throw new IllegalArgumentException("consumer-confirm-threshold 必须为正数");
        }
        this.consumerConfirmThreshold = consumerConfirmThreshold;
    }

    public String getBootstrapServer() {
        return bootstrapServer;
    }

    public void setBootstrapServer(String bootstrapServer) {
        this.bootstrapServer = bootstrapServer;
    }

    public String getZookeeperAddr() {
        return zookeeperAddr;
    }

    public void setZookeeperAddr(String zookeeperAddr) {
        this.zookeeperAddr = zookeeperAddr;
    }

    public Properties getProperties() {
        return properties;
    }

    public void setProperties(Properties properties) {
        this.properties = properties;
    }

    public boolean isCacheAdminConnection() {
        return cacheAdminConnection;
    }

    public void setCacheAdminConnection(boolean cacheAdminConnection) {
        this.cacheAdminConnection = cacheAdminConnection;
    }

    public boolean isCacheProducerConnection() {
        return cacheProducerConnection;
    }

    public void setCacheProducerConnection(boolean cacheProducerConnection) {
        this.cacheProducerConnection = cacheProducerConnection;
    }

    public boolean isCacheConsumerConnection() {
        return cacheConsumerConnection;
    }

    public void setCacheConsumerConnection(boolean cacheConsumerConnection) {
        this.cacheConsumerConnection = cacheConsumerConnection;
    }
}
