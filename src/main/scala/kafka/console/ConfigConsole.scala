package kafka.console

import java.util
import java.util.Collections
import java.util.concurrent.TimeUnit
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import com.xuxd.kafka.console.utils.KafkaAdminResults
import org.apache.kafka.common.config.ConfigResource.Type
import org.apache.kafka.clients.admin.{AlterConfigOp, AlterConfigsOptions, Config, ConfigEntry, DescribeConfigsOptions}
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.internals.Topic

import scala.jdk.CollectionConverters.{CollectionHasAsScala, MapHasAsJava, SeqHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-19 20:14:00
 * */
class ConfigConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    import java.util.List

    def getTopicConfig(topic: String): List[ConfigEntry] = withAdminClient { admin =>
        Topic.validate(topic)
        val resource = new ConfigResource(Type.TOPIC, topic)
        val options = withTimeoutMs(new DescribeConfigsOptions().includeSynonyms(true))
        val result = admin.describeConfigs(Collections.singleton(resource), options)
        new util.ArrayList(KafkaAdminResults.await(result.values().get(resource)).entries())
    }

    def alterTopicConfigs(topic: String, changes: util.Collection[AlterConfigOp]): Unit = withAdminClient { admin =>
        Topic.validate(topic)
        val resource = new ConfigResource(Type.TOPIC, topic)
        val result = admin.incrementalAlterConfigs(Collections.singletonMap(resource, changes),
            withTimeoutMs(new AlterConfigsOptions()))
        KafkaAdminResults.await(result.all())
    }

    def getBrokerConfig(broker: String): List[ConfigEntry] = {
        getConfig(Type.BROKER, broker)
    }

    def getBrokerLoggerConfig(broker: String): List[ConfigEntry] = {
        getConfig(Type.BROKER_LOGGER, broker)
    }

    def setBrokerConfig(broker: String, entry: ConfigEntry): (Boolean, String) = {
        alterConfig(Type.BROKER, broker, entry, AlterConfigOp.OpType.SET)
    }

    def deleteBrokerConfig(broker: String, entry: ConfigEntry): (Boolean, String) = {
        alterConfig(Type.BROKER, broker, entry, AlterConfigOp.OpType.DELETE)
    }

    def setBrokerLoggerConfig(topic: String, entry: ConfigEntry): (Boolean, String) = {
        alterConfig(Type.BROKER_LOGGER, topic, entry, AlterConfigOp.OpType.SET)
    }

    def deleteBrokerLoggerConfig(topic: String, entry: ConfigEntry): (Boolean, String) = {
        alterConfig(Type.BROKER_LOGGER, topic, entry, AlterConfigOp.OpType.DELETE)
    }

    def getConfig(entityType: Type, entityName: String): List[ConfigEntry] = {
        getResourceConfig(entityType, entityName, false).asJava
    }

    def alterConfig(entityType: Type, entityName: String, entry: ConfigEntry,
        opType: AlterConfigOp.OpType): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val configResource = new ConfigResource(getResourceTypeAndValidate(entityType, entityName), entityName)

            val config = Map(configResource -> Collections.singletonList(new AlterConfigOp(entry, opType)).asInstanceOf[util.Collection[AlterConfigOp]])
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            admin.incrementalAlterConfigs(config.asJava).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        }, e => {
            log.error("alter config error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    private def getResourceConfig(entityType: Type, entityName: String, includeSynonyms: Boolean) = {
        val configResourceType = getResourceTypeAndValidate(entityType, entityName)

        val configResource = new ConfigResource(configResourceType, entityName)
        val describeOptions = new DescribeConfigsOptions().includeSynonyms(includeSynonyms)
        val configs = withAdminClientAndCatchError(admin => Some(admin.describeConfigs(Collections.singleton(configResource), describeOptions)
            .all.get(30, TimeUnit.SECONDS)),
            e => {
                log.error("describeConfigs error.", e)
                None
            })

        configs match {
            case None => Seq.empty
            case Some(c: util.Map[ConfigResource, Config]) => c.get(configResource).entries.asScala.toSeq
        }

    }

    private def getResourceTypeAndValidate(entityType: Type, entityName: String): Type = {
        def validateBrokerId(): Unit = try entityName.toInt catch {
            case _: NumberFormatException =>
                throw new IllegalArgumentException(s"The entity name for $entityType must be a valid integer broker id, found: $entityName")
        }

        val configResourceType = entityType match {
            case Type.TOPIC =>
                if (!entityName.isEmpty) {
                    Topic.validate(entityName)
                }
                ConfigResource.Type.TOPIC
            case Type.BROKER =>
                validateBrokerId()
                ConfigResource.Type.BROKER
            case Type.BROKER_LOGGER =>
                if (!entityName.isEmpty) {
                    validateBrokerId()
                }
                ConfigResource.Type.BROKER_LOGGER
            case entityType => throw new IllegalArgumentException(s"Invalid entity type: $entityType")
        }
        configResourceType
    }
}
