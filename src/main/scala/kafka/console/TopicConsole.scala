package kafka.console

import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import com.xuxd.kafka.console.beans.ReplicaAssignment
import org.apache.kafka.clients.admin._
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException
import org.apache.kafka.common.TopicPartition

import java.time.Duration
import java.util
import java.util.concurrent.{ExecutionException, TimeUnit}
import java.util.{Collections, List, Properties, Set}
import scala.collection.{Map, Seq}
import scala.jdk.CollectionConverters.{CollectionHasAsScala, MapHasAsJava, MapHasAsScala, SeqHasAsJava, SetHasAsJava}

/**
 * kafka topic console.
 *
 * @author xuxd
 * @date 2021-09-08 19:52:27
 * */
class TopicConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    /**
     * get all topic name set.
     *
     * @return all topic name set.
     */
    def getTopicNameList(internal: Boolean = true): Set[String] = {
        val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
        withAdminClientAndCatchError(admin => admin.listTopics(new ListTopicsOptions().listInternal(internal)).names()
            .get(timeoutMs, TimeUnit.MILLISECONDS),
            e => {
                log.error("listTopics error.", e)
                Collections.emptySet()
            }).asInstanceOf[Set[String]]
    }

    /**
     * get all internal topic name set.
     *
     * @return internal topic name set.
     */
    def getInternalTopicNameList(): Set[String] = {
        val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
        withAdminClientAndCatchError(admin => admin.listTopics(new ListTopicsOptions().listInternal(true)).listings()
            .get(timeoutMs, TimeUnit.MILLISECONDS).asScala.filter(_.isInternal).map(_.name()).toSet[String].asJava,
            e => {
                log.error("listInternalTopics error.", e)
                Collections.emptySet()
            }).asInstanceOf[Set[String]]
    }

    /**
     * get topic list by topic name list.
     *
     * @param topics topic name list.
     * @return topic list.
     */
    def getTopicList(topics: Set[String]): List[TopicDescription] = {
        if (topics == null || topics.isEmpty) {
            Collections.emptyList()
        } else {
            withAdminClientAndCatchError(admin => new util.ArrayList[TopicDescription](admin.describeTopics(topics).allTopicNames().get().values()), e => {
                log.error("describeTopics error.", e)
                Collections.emptyList()
            }).asInstanceOf[List[TopicDescription]]
        }
    }

    /**
     * delete topic by topic name.
     *
     * @param topics topic name list.
     * @return result or : fail message.
     */
    def deleteTopics(topics: util.Collection[String]): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            admin.deleteTopics(topics, new DeleteTopicsOptions().retryOnQuotaViolation(false)).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        },
            e => {
                log.error("delete topic error, topic: " + topics, e)
                (false, e.getMessage)
            }).asInstanceOf[(Boolean, String)]
    }

    /**
     * get topic begin offset and end offset.
     *
     * @param topic      topic name.
     * @param partitions topic partition info list.
     * @return partition ->  begin offset and end offset.
     */
    def getTopicOffset(topic: String,
        partitions: List[TopicPartition]): (util.Map[TopicPartition, Long], util.Map[TopicPartition, Long]) = {
        val props = new Properties()
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        val timeoutMs = Math.max(1L, ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs().toLong)
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        withConsumerAndCatchError(consumer => {
            val beginTimeout = Duration.ofMillis(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())))
            val beginOffsets = consumer.beginningOffsets(partitions, beginTimeout)
            val endTimeout = Duration.ofMillis(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime())))
            val endOffsets = consumer.endOffsets(partitions, endTimeout)
            (beginOffsets, endOffsets)
        }, e => {
            log.error("getTopicOffset error, topic: " + topic, e)
            (Collections.emptyMap(), Collections.emptyMap())
        }, props).asInstanceOf[(util.Map[TopicPartition, Long], util.Map[TopicPartition, Long])]
    }

    /**
     * create topic.
     */
    def createTopic(topic: NewTopic): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            val createResult = admin.createTopics(Collections.singleton(topic), new CreateTopicsOptions().retryOnQuotaViolation(false))
            createResult.all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        }, e => {
            log.error("create topic error, topic: " + topic.name(), e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    /**
     * create new partition.
     */
    def createPartitions(newPartitions: util.Map[String, NewPartitions]): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            admin.createPartitions(newPartitions,
                new CreatePartitionsOptions().retryOnQuotaViolation(false)).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        }, e => {
            log.error("create partition error, ", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def currentReplicaAssignment(topic: String): ReplicaAssignment = {
        withAdminClient(admin => ReplicaReassignments.current(admin, topic))
    }

    def updateReplicas(assignment: ReplicaAssignment): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            ReplicaReassignments.execute(admin, assignment, ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs())
            (true, "")
        }, e => {
            log.error("updateReplicas error", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def configThrottle(topic: String, partitions: util.List[Integer]): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val throttle = {
                if (partitions.get(0) == -1) {
                    "*"
                } else {
                    val topicDescription = admin.describeTopics(Collections.singleton(topic), withTimeoutMs(new DescribeTopicsOptions))
                        .allTopicNames().get().values().asScala.toList

                    def convert(partition: Integer, replicas: scala.List[Int]): String = {
                        replicas.map("%d:%d".format(partition, _)).toSet.mkString(",")
                    }

                    val ptor = topicDescription.head.partitions().asScala.map(info => (info.partition(), info.replicas().asScala.map(_.id()))).toMap
                    val conf = partitions.asScala.map(partition => convert(partition, ptor.get(partition) match {
                        case Some(v) => v.toList
                        case None => throw new IllegalArgumentException
                    })).toList
                    conf.mkString(",")
                }
            }
            ReplicaReassignments.topicThrottle(admin, topic, throttle, throttle)
            (true, "")
        }, e => {
            log.error("configThrottle error, ", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def clearThrottle(topic: String): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            ReplicaReassignments.topicThrottle(admin, topic, null, null)
            (true, "")
        }, e => {
            log.error("clearThrottle error, ", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def getOffsetForTimestamp(topic: String, timestamp: java.lang.Long): util.Map[TopicPartition, java.lang.Long] = {
        withAdminClientAndCatchError(admin => {
            val partitions = describeTopics(admin, Collections.singleton(topic)).get(topic) match {
                case Some(topicDescription: TopicDescription) => topicDescription.partitions()
                    .asScala.map(info => new TopicPartition(topic, info.partition())).toSeq
                case None => throw new IllegalArgumentException("topic is not exist.")
            }
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            val offsetMap = TimestampOffsets.resolve(admin, partitions.asJava, timestamp, timeoutMs)
            offsetMap.asScala.map { case (tp, offset) => tp -> offset.offset() }.toMap.asJava
        }, e => {
            log.error("clearThrottle error, ", e)
            Collections.emptyMap()
        }).asInstanceOf[util.Map[TopicPartition, java.lang.Long]]
    }

    private def describeTopics(adminClient: Admin,
        topics: Set[String])
    : Map[String, TopicDescription] = {
        adminClient.describeTopics(topics).topicNameValues().asScala.map { case (topicName, topicDescriptionFuture) =>
            try topicName -> topicDescriptionFuture.get
            catch {
                case t: ExecutionException if t.getCause.isInstanceOf[UnknownTopicOrPartitionException] =>
                    throw new ExecutionException(
                        new UnknownTopicOrPartitionException(s"Topic $topicName not found."))
            }
        }
    }
}
