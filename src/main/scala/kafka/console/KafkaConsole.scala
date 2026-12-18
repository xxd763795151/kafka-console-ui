package kafka.console

import com.google.common.cache.{CacheLoader, RemovalListener, RemovalNotification}
import com.xuxd.kafka.console.cache.TimeBasedCache
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import org.apache.kafka.clients.admin._
import org.apache.kafka.clients.consumer.{ConsumerConfig, KafkaConsumer, OffsetAndMetadata}
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.requests.ListOffsetsResponse
import org.apache.kafka.common.serialization.{ByteArrayDeserializer, ByteArraySerializer, StringSerializer}
import org.slf4j.{Logger, LoggerFactory}

import java.util.Properties
import java.util.concurrent.Executors
import scala.collection.{Map, Seq}
import scala.concurrent.{ExecutionContext, Future}
import scala.jdk.CollectionConverters._

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:56:48
 * */
class KafkaConsole(config: KafkaConfig) {

//    protected val timeoutMs: Int = config.getRequestTimeoutMs

    protected def withAdminClient[T](f: Admin => T): T = useAdmin(ClientCacheKey.current())(f)

    protected def withControllerAdmin[T](bootstrapControllers: String)(f: Admin => T): T =
        useAdmin(ClientCacheKey.current().forControllers(bootstrapControllers))(f)

    private def useAdmin[T](key: ClientCacheKey)(f: Admin => T): T = {
        val admin = if (config.isCacheAdminConnection) {
            AdminCache.cache.get(key)
        } else {
            Admin.create(key.settings.asJava)
        }
        try {
            f(admin)
        } finally {
            if (!config.isCacheAdminConnection) {
                admin.close()
            }
        }
    }

    protected def withAdminClientAndCatchError(f: Admin => Any, eh: Exception => Any): Any = {
        try {
            withAdminClient(f)
        } catch {
            case er: Exception => eh(er)
        }
    }

    protected def withConsumerAndCatchError(f: KafkaConsumer[Array[Byte], Array[Byte]] => Any, eh: Exception => Any,
        extra: Properties = new Properties()): Any = {
        val key = ClientCacheKey.current(extra)
        val consumer = if (config.isCacheConsumerConnection) {
            ConsumerCache.cache.get(key)
        } else {
            key.createConsumer()
        }

        try {
            f(consumer)
        } catch {
            case er: Exception => eh(er)
        }
        finally {
            if (!config.isCacheConsumerConnection) {
                consumer.close()
            }
        }
    }

    protected def withProducerAndCatchError(f: KafkaProducer[String, String] => Any, eh: Exception => Any,
        extra: Properties = new Properties()): Any = {

        val key = ClientCacheKey.current(extra)
        val producer = if (config.isCacheProducerConnection) {
            ProducerCache.cache.get(key)
        } else {
            key.createProducer()
        }
        try {
            f(producer)
        } catch {
            case er: Exception => eh(er)
        }
        finally {
            if (!config.isCacheProducerConnection) {
                producer.close()
            }
        }
    }

    protected def withByteProducerAndCatchError(f: KafkaProducer[Array[Byte], Array[Byte]] => Any, eh: Exception => Any,
        extra: Properties = new Properties()): Any = {
        val props = getProps()
        props.putAll(extra)
        val producer = new KafkaProducer[Array[Byte], Array[Byte]](props, new ByteArraySerializer, new ByteArraySerializer)
        try {
            f(producer)
        } catch {
            case er: Exception => eh(er)
        }
        finally {
            producer.close()
        }
    }

    protected def createAdminClient(props: Properties): Admin = {
        Admin.create(KafkaConsole.brokerProperties(props))
    }

    protected def withTimeoutMs[T <: AbstractOptions[T]](options: T) = {
        options.timeoutMs(ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs())
    }

    private def getProps(): Properties = {
        KafkaConsole.getProps()
    }
}

object KafkaConsole {
    val log: Logger = LoggerFactory.getLogger(this.getClass)

    def createAdminClient(): Admin = {
        Admin.create(getProps())
    }

    def createByteArrayStringProducer(extra: Properties) : KafkaProducer[Array[Byte], Array[Byte]] = {
        val props = getProps()
        props.putAll(extra)
        new KafkaProducer(props, new ByteArraySerializer, new ByteArraySerializer)
    }

    def getProps(): Properties = {
        val context = ContextConfigHolder.CONTEXT_CONFIG.get()
        val props = brokerProperties(context.getProperties())
        // 连接记录的地址优先，附加属性不能将请求重定向到其他集群。
        props.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, context.getBootstrapServer())
        props.putIfAbsent(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, context.getRequestTimeoutMs())
        props
    }

    private[console] def brokerProperties(source: Properties): Properties = {
        val props = new Properties()
        props.putAll(source)
        props.remove(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG)
        props
    }

    def getCommittedOffsets(admin: Admin, groupId: String,
        timeoutMs: Integer): Map[TopicPartition, OffsetAndMetadata] = {
        admin.listConsumerGroupOffsets(
            groupId, new ListConsumerGroupOffsetsOptions().timeoutMs(timeoutMs)
        ).partitionsToOffsetAndMetadata.get.asScala
    }

    def getLogTimestampOffsets(admin: Admin, topicPartitions: Seq[TopicPartition],
        timestamp: java.lang.Long, timeoutMs: Integer): Map[TopicPartition, OffsetAndMetadata] = {
        val timestampOffsets = topicPartitions.map { topicPartition =>
            topicPartition -> OffsetSpec.forTimestamp(timestamp)
        }.toMap
        val offsets = admin.listOffsets(
            timestampOffsets.asJava,
            new ListOffsetsOptions().timeoutMs(timeoutMs)
        ).all.get
        val (successfulOffsetsForTimes, unsuccessfulOffsetsForTimes) =
            offsets.asScala.partition(_._2.offset != ListOffsetsResponse.UNKNOWN_OFFSET)

        val successfulLogTimestampOffsets = successfulOffsetsForTimes.map {
            case (topicPartition, listOffsetsResultInfo) => topicPartition -> new OffsetAndMetadata(listOffsetsResultInfo.offset)
        }.toMap

//        unsuccessfulOffsetsForTimes.foreach { entry =>
//            log.warn(s"\nWarn: Partition " + entry._1.partition() + " from topic " + entry._1.topic() +
//                " is empty. Falling back to latest known offset.")
//        }

        successfulLogTimestampOffsets ++ getLogEndOffsets(admin, unsuccessfulOffsetsForTimes.keySet.toSeq, timeoutMs)
    }

    def getLogEndOffsets(admin: Admin,
        topicPartitions: Seq[TopicPartition], timeoutMs: Integer): Predef.Map[TopicPartition, OffsetAndMetadata] = {
        val endOffsets = topicPartitions.map { topicPartition =>
            topicPartition -> OffsetSpec.latest
        }.toMap
        val offsets = admin.listOffsets(
            endOffsets.asJava,
            new ListOffsetsOptions().timeoutMs(timeoutMs)
        ).all.get
        val res = topicPartitions.map { topicPartition =>
            Option(offsets.get(topicPartition)) match {
                case Some(listOffsetsResultInfo) => topicPartition -> new OffsetAndMetadata(listOffsetsResultInfo.offset)
                case _ =>
                    throw new IllegalArgumentException
            }
        }.toMap
        res
    }
    implicit val ec = ExecutionContext.fromExecutorService(Executors.newFixedThreadPool(2))
}

private[console] final case class ClientCacheKey(clusterId: java.lang.Long, settings: scala.collection.immutable.Map[String, Object]) {
    def forControllers(addresses: String): ClientCacheKey = copy(settings =
        (settings - AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG).updated(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG, addresses))

    def createConsumer(): KafkaConsumer[Array[Byte], Array[Byte]] = {
        val props = settings.updated(ConsumerConfig.CLIENT_ID_CONFIG, System.currentTimeMillis().toString)
        new KafkaConsumer(props.asJava, new ByteArrayDeserializer, new ByteArrayDeserializer)
    }

    def createProducer(): KafkaProducer[String, String] =
        new KafkaProducer(settings.asJava, new StringSerializer, new StringSerializer)

    // The settings can contain SASL credentials. Cache diagnostics only need the cluster ID.
    override def toString: String = s"cluster=$clusterId"
}

private[console] object ClientCacheKey {
    def current(extra: Properties = new Properties()): ClientCacheKey = {
        val props = KafkaConsole.getProps()
        props.putAll(extra)
        ClientCacheKey(ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId,
            props.entrySet().asScala.iterator.map(e => e.getKey.toString -> e.getValue).toMap)
    }
}

object AdminCache {

    private val log: Logger = LoggerFactory.getLogger(this.getClass)

    private val cacheLoader = new CacheLoader[ClientCacheKey, Admin] {
        override def load(key: ClientCacheKey): Admin = Admin.create(key.settings.asJava)
    }

    private val removeListener = new RemovalListener[ClientCacheKey, Admin] {
        override def onRemoval(notification: RemovalNotification[ClientCacheKey, Admin]): Unit = {
            Future {
                log.warn("Close expired admin connection: {}", notification.getKey)
                notification.getValue.close()
                log.warn("Close expired admin connection complete: {}", notification.getKey)
            }(KafkaConsole.ec)

        }
    }
    val cache = new TimeBasedCache[ClientCacheKey, Admin](cacheLoader, removeListener)
}

object ConsumerCache {

    private val log: Logger = LoggerFactory.getLogger(this.getClass)

    private val cacheLoader = new CacheLoader[ClientCacheKey, KafkaConsumer[Array[Byte], Array[Byte]]] {
        override def load(key: ClientCacheKey): KafkaConsumer[Array[Byte], Array[Byte]] = key.createConsumer()
    }

    private val removeListener = new RemovalListener[ClientCacheKey, KafkaConsumer[Array[Byte], Array[Byte]]] {
        override def onRemoval(notification: RemovalNotification[ClientCacheKey, KafkaConsumer[Array[Byte], Array[Byte]]]): Unit = {
            Future {
                log.warn("Close expired consumer connection: {}", notification.getKey)
                notification.getValue.close()
                log.warn("Close expired consumer connection complete: {}", notification.getKey)
            }(KafkaConsole.ec)

        }
    }
    val cache = new TimeBasedCache[ClientCacheKey, KafkaConsumer[Array[Byte], Array[Byte]]](cacheLoader, removeListener)

}

object ProducerCache {

    private val log: Logger = LoggerFactory.getLogger(this.getClass)

    private val cacheLoader = new CacheLoader[ClientCacheKey, KafkaProducer[String, String]] {
        override def load(key: ClientCacheKey): KafkaProducer[String, String] = key.createProducer()
    }

    private val removeListener = new RemovalListener[ClientCacheKey, KafkaProducer[String, String]] {
        override def onRemoval(notification: RemovalNotification[ClientCacheKey, KafkaProducer[String, String]]): Unit = {
            Future {
                log.warn("Close expired producer connection: {}", notification.getKey)
                notification.getValue.close()
                log.warn("Close expired producer connection complete: {}", notification.getKey)
            }(KafkaConsole.ec)

        }
    }
    val cache = new TimeBasedCache[ClientCacheKey, KafkaProducer[String, String]](cacheLoader, removeListener)

}
