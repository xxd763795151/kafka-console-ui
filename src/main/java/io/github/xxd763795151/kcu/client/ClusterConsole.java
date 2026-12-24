package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.BrokerNode;
import io.github.xxd763795151.kcu.beans.ClusterInfo;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.UnsupportedVersionException;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public class ClusterConsole extends KafkaConsole {
    public ClusterConsole(KafkaConfig config) {
        super(config);
    }

    public ClusterInfo clusterInfo() {
        return clusterInfo(false);
    }

    public ClusterInfo clusterInfo(boolean includeFenced) {
        return withAdminClient(admin -> {
            if (includeFenced) {
                try {
                    return describeCluster(admin, true);
                } catch (UnsupportedVersionException ignored) {
                    // 旧 Broker 不支持 includeFencedBrokers，仍可查询在线节点。
                }
            }
            return describeCluster(admin, false);
        });
    }

    private ClusterInfo describeCluster(Admin admin, boolean includeFenced) {
        var options = withTimeoutMs(new DescribeClusterOptions().includeFencedBrokers(includeFenced));
        var result = admin.describeCluster(options);
        var nodes = await(result.nodes(), options.timeoutMs());
        var info = new ClusterInfo();
        info.setClusterId(await(result.clusterId(), options.timeoutMs()));
        info.setFencedBrokersSupported(includeFenced);
        var operations = await(result.authorizedOperations(), options.timeoutMs());
        info.setAuthorizedOperations(operations == null ? Set.of()
                : operations.stream().map(Object::toString).collect(Collectors.toSet()));
        var controller = await(result.controller(), options.timeoutMs());
        var brokers = new LinkedHashSet<BrokerNode>();
        for (var node : nodes) {
            var broker = BrokerNode.fromNode(node);
            broker.setController(controller != null && node.id() == controller.id());
            brokers.add(broker);
        }
        info.setNodes(brokers);
        return info;
    }

    public Map<Node, NodeApiVersions> listBrokerVersionInfo() {
        return withAdminClient(admin -> BrokerApiVersion.listAllBrokerApiVersionInfo(admin,
                ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()));
    }
}
