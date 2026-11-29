package kafka.console

import org.apache.kafka.clients.NodeApiVersions
import org.apache.kafka.clients.admin.{Admin, DescribeClusterOptions, DescribeFeaturesOptions}
import org.apache.kafka.clients.admin.internals.InternalDescribeFeaturesResult
import org.apache.kafka.common.Node

import java.util
import java.util.concurrent.ExecutionException
import scala.jdk.CollectionConverters._

object BrokerApiVersion extends Logging {
    def listAllBrokerApiVersionInfo(admin: Admin, timeoutMs: Int): util.HashMap[Node, NodeApiVersions] = {
        val nodes = admin.describeCluster(new DescribeClusterOptions().timeoutMs(timeoutMs)).nodes().get()
        // Kafka's ClusterTool uses this node-specific result for the raw API version ranges.
        val requests = nodes.asScala.toList.map { node =>
            val options = new DescribeFeaturesOptions().nodeId(node.id()).timeoutMs(timeoutMs)
            val result = admin.describeFeatures(options).asInstanceOf[InternalDescribeFeaturesResult]
            node -> result.nodeApiVersions()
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
