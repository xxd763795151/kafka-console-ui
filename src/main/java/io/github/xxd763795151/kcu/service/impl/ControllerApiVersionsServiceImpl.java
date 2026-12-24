package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ControllerApiVersionsService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import io.github.xxd763795151.kcu.client.BrokerApiVersion;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.protocol.ApiKeys;
import org.apache.kafka.common.utils.Utils;
import org.springframework.stereotype.Service;

import java.util.*;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

@Service
public class ControllerApiVersionsServiceImpl extends KafkaConsole implements ControllerApiVersionsService {

    public ControllerApiVersionsServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public List<ControllerApis> list() {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        return withAdminClient(broker -> {
            var clusterId = await(broker.describeCluster(withTimeoutMs(new DescribeClusterOptions())).clusterId());
            var addresses = context.getProperties().getProperty(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG);
            if (addresses == null || addresses.isBlank()) {
                var quorum = await(broker.describeMetadataQuorum(withTimeoutMs(new DescribeMetadataQuorumOptions())).quorumInfo());
                addresses = bootstrapAddresses(quorum);
            }
            return withControllerAdmin(addresses, controller -> {
                var cluster = controller.describeCluster(withTimeoutMs(new DescribeClusterOptions()));
                try {
                    var controllerClusterId = await(cluster.clusterId());
                    if (clusterId == null || !clusterId.equals(controllerClusterId)) {
                        throw new IllegalArgumentException("Controller 集群 ID 与所选集群不匹配，请核对 Controller 地址");
                    }
                } catch (ClusterAuthorizationException ex) {
                    throw new IllegalArgumentException("Kafka 拒绝读取 Controller 列表，该操作需要集群级 ALTER 权限", ex);
                }
                return describeNodes(controller, await(cluster.nodes()), context.getRequestTimeoutMs());
            });
        });
    }

    static String bootstrapAddresses(QuorumInfo quorum) {
        var addresses = new TreeSet<String>();
        var listeners = new HashSet<String>();
        for (var node : quorum.nodes().values()) {
            for (var endpoint : node.endpoints()) {
                addresses.add(Utils.formatAddress(endpoint.host(), endpoint.port()));
                listeners.add(endpoint.listener());
            }
        }
        if (addresses.isEmpty()) {
            throw new IllegalArgumentException("仲裁未报告 Controller 地址，请在当前集群的连接属性中设置 bootstrap.controllers");
        }
        if (listeners.size() > 1) {
            throw new IllegalArgumentException("仲裁报告了多个 Controller 监听器，请在 bootstrap.controllers 中指定与当前连接配置匹配的地址");
        }
        return String.join(",", addresses);
    }

    static List<ControllerApis> describeNodes(Admin controller, Collection<Node> nodes, int timeoutMs) {
        Map<Node, KafkaFuture<NodeApiVersions>> requests = new LinkedHashMap<>();
        nodes.stream().sorted(Comparator.comparingInt(Node::id)).forEach(node ->
                requests.put(node, BrokerApiVersion.nodeApiVersions(controller, node.id(), timeoutMs)));
        var rows = new ArrayList<ControllerApis>();
        requests.forEach((node, future) -> {
            String address = Utils.formatAddress(node.host(), node.port());
            try {
                var details = BrokerApiVersionVO.apiDetails(await(future), ApiKeys.controllerApis());
                rows.add(new ControllerApis(node.id(), address, details, null));
            } catch (KafkaException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
                rows.add(new ControllerApis(node.id(), address, List.of(), KafkaAdminResults.reason(ex)));
            }
        });
        return rows;
    }
}
