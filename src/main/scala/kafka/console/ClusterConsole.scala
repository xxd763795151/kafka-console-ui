package kafka.console

import com.xuxd.kafka.console.beans.{BrokerNode, ClusterInfo}
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import org.apache.kafka.clients.NodeApiVersions
import org.apache.kafka.clients.admin.{Admin, DescribeClusterOptions, DescribeClusterResult}
import org.apache.kafka.common.Node
import org.apache.kafka.common.errors.UnsupportedVersionException

import java.util.Collections
import java.util.concurrent.{ExecutionException, TimeUnit}
import scala.jdk.CollectionConverters.{CollectionHasAsScala, SetHasAsJava, SetHasAsScala}

/**
 * kafka-console-ui. cluster console.
 *
 * @author xuxd
 * @date 2021-10-08 10:55:56
 * */
class ClusterConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    def clusterInfo(): ClusterInfo = clusterInfo(includeFenced = false)

    def clusterInfo(includeFenced: Boolean): ClusterInfo = {
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            if (includeFenced) {
                try {
                    fetchClusterInfo(admin, includeFenced = true, timeoutMs)
                } catch {
                    case ex: ExecutionException if ex.getCause.isInstanceOf[UnsupportedVersionException] =>
                        log.info("DescribeCluster includeFencedBrokers is not supported by target cluster, falling back to online brokers.")
                        fetchClusterInfo(admin, includeFenced = false, timeoutMs)
                    case _: UnsupportedVersionException =>
                        log.info("DescribeCluster includeFencedBrokers is not supported by target cluster, falling back to online brokers.")
                        fetchClusterInfo(admin, includeFenced = false, timeoutMs)
                }
            } else {
                fetchClusterInfo(admin, includeFenced = false, timeoutMs)
            }
        }, eh => {
            log.error("get clusterInfo error.", eh)
            new ClusterInfo
        }).asInstanceOf[ClusterInfo]
    }

    private def fetchClusterInfo(admin: Admin, includeFenced: Boolean, timeoutMs: Int): ClusterInfo = {
        val options = new DescribeClusterOptions().timeoutMs(timeoutMs)
        if (includeFenced) {
            options.includeFencedBrokers(true)
        }
        val clusterResult: DescribeClusterResult = admin.describeCluster(options)
        val nodes = clusterResult.nodes().get(timeoutMs, TimeUnit.MILLISECONDS)
        val clusterInfo = new ClusterInfo
        clusterInfo.setClusterId(clusterResult.clusterId().get(timeoutMs, TimeUnit.MILLISECONDS))
        clusterInfo.setFencedBrokersSupported(includeFenced)
        val acls = clusterResult.authorizedOperations().get(timeoutMs, TimeUnit.MILLISECONDS)
        if (acls != null) {
            clusterInfo.setAuthorizedOperations(acls.asScala.map(_.toString).toSet[String].asJava)
        } else {
            clusterInfo.setAuthorizedOperations(Collections.emptySet())
        }
        clusterInfo.setNodes(nodes.asScala.map(BrokerNode.fromNode(_)).toSet[BrokerNode].asJava)
        val controller = clusterResult.controller().get(timeoutMs, TimeUnit.MILLISECONDS)
        if (controller != null) {
            val id = controller.id()
            clusterInfo.getNodes.asScala.foreach(n => {
                if (n.getId == id) {
                    n.setController(true)
                }
            })
        }
        clusterInfo
    }

    def listBrokerVersionInfo(): java.util.HashMap[Node, NodeApiVersions] = {
        withAdminClient(admin => BrokerApiVersion.listAllBrokerApiVersionInfo(admin,
            ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()))
    }
}
