package kafka.console

import org.apache.kafka.clients.NodeApiVersions
import org.apache.kafka.server.common.MetadataVersion
import scala.jdk.CollectionConverters._

/**
 * broker version with api version.
 *
 * @author: xuxd
 * @since: 2024/8/29 16:12
 * */
class BrokerVersion(val apiVersion: Int, val brokerVersion: String)

object BrokerVersion {

  val define: List[BrokerVersion] = List(
    new BrokerVersion(33, "0.11"),
    new BrokerVersion(37, "1.0"),
    new BrokerVersion(42, "1.1"),
    new BrokerVersion(43, "2.2"),
    new BrokerVersion(44, "2.3"),
    new BrokerVersion(47, "2.4~2.5"),
    new BrokerVersion(49, "2.6"),
    new BrokerVersion(57, "2.7"),
    new BrokerVersion(64, "2.8"),
    new BrokerVersion(67, "3.0~3.4"),
    new BrokerVersion(68, "3.5~3.6"),
    new BrokerVersion(74, "3.7"),
    new BrokerVersion(75, "3.8")
  )

  def getDefineWithJavaList(): java.util.List[BrokerVersion] = {
    define.toBuffer.asJava
  }

  def guessBrokerVersion(nodeVersion: NodeApiVersions): String = {
    val supported = nodeVersion.supportedFeatures().get(MetadataVersion.FEATURE_NAME)
    if (supported != null && supported.max() >= MetadataVersion.MINIMUM_VERSION.featureLevel()) {
      if (supported.max() > MetadataVersion.latestTesting().featureLevel()) {
        return "> " + MetadataVersion.latestTesting().shortVersion()
      }
      return MetadataVersion.fromFeatureLevel(supported.max()).shortVersion()
    }
    val ids = nodeVersion.allSupportedApiVersions().keySet().asScala.map(_.id)
    if (ids.isEmpty) {
      return "unknown"
    }
    val highest = ids.max
    if (highest < define.head.apiVersion) {
      "< " + define.head.brokerVersion
    } else {
      define.find(_.apiVersion >= highest).map(_.brokerVersion).getOrElse("> " + define.last.brokerVersion)
    }
  }
}
