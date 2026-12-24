package io.github.xxd763795151.kcu.client;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeFeaturesOptions;
import org.apache.kafka.clients.admin.internals.InternalDescribeFeaturesResult;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public final class BrokerApiVersion {
    private static final Logger LOG = LoggerFactory.getLogger(BrokerApiVersion.class);

    private BrokerApiVersion() {}

    public static KafkaFuture<NodeApiVersions> nodeApiVersions(Admin admin, int nodeId, int timeoutMs) {
        var options = new DescribeFeaturesOptions().nodeId(nodeId).timeoutMs(timeoutMs);
        // 与 Kafka ClusterTool 一致，公开的 FeatureMetadata 不含节点原始 API 版本范围。
        return ((InternalDescribeFeaturesResult) admin.describeFeatures(options)).nodeApiVersions();
    }

    public static Map<Node, NodeApiVersions> listAllBrokerApiVersionInfo(Admin admin, int timeoutMs) {
        var nodes = await(admin.describeCluster(new DescribeClusterOptions().timeoutMs(timeoutMs)).nodes());
        var requests = new LinkedHashMap<Node, KafkaFuture<NodeApiVersions>>();
        for (var node : nodes) {
            requests.put(node, nodeApiVersions(admin, node.id(), timeoutMs));
        }
        var versions = new HashMap<Node, NodeApiVersions>();
        for (var request : requests.entrySet()) {
            try {
                versions.put(request.getKey(), await(request.getValue()));
            } catch (KafkaException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
                LOG.warn("Cannot read API versions from {}: {}", request.getKey(), ex.getClass().getSimpleName());
            }
        }
        return versions;
    }
}
