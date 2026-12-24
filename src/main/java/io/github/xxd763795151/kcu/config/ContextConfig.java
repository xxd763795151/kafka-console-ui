package io.github.xxd763795151.kcu.config;

import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import java.util.Properties;
import org.apache.kafka.clients.CommonClientConfigs;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-30 15:46:55
 **/
public class ContextConfig {

    public static final int DEFAULT_REQUEST_TIMEOUT_MS = 5000;

    private Long clusterInfoId;

    private String connectionVersion;

    private String clusterName;

    private String bootstrapServer;

    private int requestTimeoutMs = DEFAULT_REQUEST_TIMEOUT_MS;

    private Properties properties = new Properties();

    public static ContextConfig from(ClusterInfoDO cluster) {
        ContextConfig context = new ContextConfig();
        context.setClusterInfoId(cluster.getId());
        context.connectionVersion = cluster.getUpdateTime();
        context.setClusterName(cluster.getClusterName());
        context.setBootstrapServer(cluster.getAddress());
        context.setProperties(ConvertUtil.toProperties(cluster.getProperties()));
        return context;
    }

    public String getBootstrapServer() {
        return bootstrapServer;
    }

    public void setBootstrapServer(String bootstrapServer) {
        this.bootstrapServer = bootstrapServer;
    }

    public int getRequestTimeoutMs() {
        return properties.containsKey(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG) ?
            Integer.parseInt(properties.getProperty(CommonClientConfigs.REQUEST_TIMEOUT_MS_CONFIG)) : requestTimeoutMs;
    }

    public void setRequestTimeoutMs(int requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
    }

    public Properties getProperties() {
        return properties;
    }

    public Long getClusterInfoId() {
        return clusterInfoId;
    }

    public String getConnectionVersion() {
        return connectionVersion;
    }

    public void setClusterInfoId(Long clusterInfoId) {
        this.clusterInfoId = clusterInfoId;
    }

    public String getClusterName() {
        return clusterName;
    }

    public void setClusterName(String clusterName) {
        this.clusterName = clusterName;
    }

    public void setProperties(Properties properties) {
        this.properties = properties;
    }

    @Override public String toString() {
        return "KafkaContextConfig{clusterInfoId=" + clusterInfoId + '}';
    }
}
