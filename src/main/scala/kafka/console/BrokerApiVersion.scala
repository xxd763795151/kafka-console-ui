package kafka.console

import org.apache.kafka.clients.NodeApiVersions
import org.apache.kafka.clients.admin.{Admin, DescribeClusterOptions, DescribeFeaturesOptions}
import org.apache.kafka.clients.admin.internals.InternalDescribeFeaturesResult
import org.apache.kafka.common.{KafkaFuture, Node}

import java.util
import java.util.concurrent.ExecutionException
import scala.jdk.CollectionConverters._

object BrokerApiVersion extends Logging {
    // Kafka's ClusterTool uses this node-specific result for the raw API version ranges.
    def nodeApiVersions(admin: Admin, nodeId: Int, timeoutMs: Int): KafkaFuture[NodeApiVersions] = {
        val options = new DescribeFeaturesOptions().nodeId(nodeId).timeoutMs(timeoutMs)
        admin.describeFeatures(options).asInstanceOf[InternalDescribeFeaturesResult].nodeApiVersions()
    }

    def listAllBrokerApiVersionInfo(admin: Admin, timeoutMs: Int): util.HashMap[Node, NodeApiVersions] = {
        val nodes = admin.describeCluster(new DescribeClusterOptions().timeoutMs(timeoutMs)).nodes().get()
        val requests = nodes.asScala.toList.map { node =>
            node -> nodeApiVersions(admin, node.id(), timeoutMs)
        }
        val versions = new util.HashMap[Node, NodeApiVersions]()
        requests.foreach { case (node, future) =>
            try versions.put(node, future.get())
            catch {
                case e: ExecutionException => log.warn(s"Cannot read API versions from $node", e.getCause)
            }
        }
        versions
    }
}
