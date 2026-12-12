package kafka.console

import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo
import org.apache.kafka.clients.admin._
import org.apache.kafka.clients.consumer.{ConsumerConfig, OffsetAndMetadata}
import org.apache.kafka.common.errors.GroupIdNotFoundException
import org.apache.kafka.common.requests.ListOffsetsResponse
import org.apache.kafka.common.{GroupState, GroupType, TopicPartition}

import java.time.Duration
import java.util
import java.util.concurrent.{ExecutionException, TimeUnit}
import java.util.{Collections, Locale, Properties, Set}
import scala.beans.BeanProperty
import scala.collection.{Map, Seq, mutable}
import scala.jdk.CollectionConverters._
import scala.concurrent.duration.DurationInt
import scala.util.Using

/**
 * kafka-console-ui. kafka consumer console.
 *
 * @author xuxd
 * @date 2021-09-10 17:19:31
 * */
class ConsumerConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    def getConsumerGroupIdList(states: Set[GroupState]): Set[String] = {

        withAdminClientAndCatchError(admin => admin.listGroups(ListGroupsOptions.forConsumerGroups().inGroupStates(states)).all().get()
            .asScala.map(_.groupId()).toSet.asJava,
            e => {
                log.error("listConsumerGroups error.", e)
                Collections.emptySet()
            }).asInstanceOf[Set[String]]
    }

    def getConsumerGroupList(groupIds: util.Collection[String]): Set[ConsumerGroupDescription] = {
        val searchGroupIds: Set[String] = if (groupIds == null || groupIds.isEmpty) {
            getConsumerGroupIdList(null)
        } else {
            new util.HashSet[String](groupIds)
        }
        withAdminClientAndCatchError(admin => new util.HashSet[ConsumerGroupDescription](admin.describeConsumerGroups(searchGroupIds).all().get().values()),
            e => {
                log.error("listConsumerGroups error.", e)
                Collections.emptySet()
            }).asInstanceOf[Set[ConsumerGroupDescription]]
    }

    def deleteConsumerGroups(groupIds: util.Collection[String]): (Boolean, String) = {
        if (groupIds == null || groupIds.isEmpty) {
            (false, "group id is empty.")
        } else {
            withAdminClientAndCatchError(admin => {
                admin.deleteConsumerGroups(groupIds, new DeleteConsumerGroupsOptions).all().get()
                (true, "")
            }
                , e => {
                    log.error("deleteConsumerGroups error.", e)
                    (false, e.getMessage)
                }).asInstanceOf[(Boolean, String)]
        }
    }

    def getConsumerDetail(groupIds: util.Set[String]): util.Collection[TopicPartitionConsumeInfo] = {
        // (groupId -> consumerGroup)
        val consumerGroups = describeConsumerGroups(groupIds)

        val groupOffsets = for ((groupId, consumerGroup) <- consumerGroups) yield {
            // consumer group commit offset
            val commitOffsets = getCommittedOffsets(groupId)

            // get topic offset
            def getPartitionOffset(
                tp: TopicPartition): Option[Long] = commitOffsets.get(tp).filter(_ != null).map(_.offset)

            //            val topicOffsets = Map[TopicPartition, Option[Long]]() ++ (for ((t, o) <- commitOffsets) yield t -> o.offset())

            val endOffsets = withAdminClientAndCatchError(admin => {
                val endOffsets = commitOffsets.keySet.map { topicPartition =>
                    topicPartition -> OffsetSpec.latest
                }.toMap
                val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
                admin.listOffsets(endOffsets.asJava).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            }, e => {
                log.error("listOffsets error.", e)
                Collections.emptyMap()
            }).asInstanceOf[util.Map[TopicPartition, ListOffsetsResultInfo]].asScala

            val topicPartitionConsumeInfoMap = commitOffsets.keySet.map(topicPartition => {
                val t = new TopicPartitionConsumeInfo
                t.topicPartition = topicPartition
                t.groupId = consumerGroup.groupId()
                t.consumerOffset = getPartitionOffset(t.topicPartition).get
                endOffsets.get(t.topicPartition) match {
                    case None => t.lag = -1
                    case Some(v) => {
                        t.logEndOffset = v.offset()
                        t.lag = t.logEndOffset - t.consumerOffset
                    }
                }
//                t.lag = t.logEndOffset - t.consumerOffset
                (topicPartition, t)
            }).toMap

            consumerGroup.members().asScala.filter(!_.assignment().topicPartitions().isEmpty).foreach(m => {
                m.assignment().topicPartitions().asScala.foreach(topicPartition => {
                    topicPartitionConsumeInfoMap.get(topicPartition) match {
                        case None =>
                        case Some(t) => {
                            t.clientId = m.clientId()
                            t.consumerId = m.consumerId()
                            t.host = m.host()
                        }
                    }

                })
            })

            topicPartitionConsumeInfoMap.map(_._2).asInstanceOf[List[TopicPartitionConsumeInfo]]
        }
        val res = new util.ArrayList[TopicPartitionConsumeInfo]()
        groupOffsets.flatMap(_.toList).foreach(res.add(_))

        res
    }

    def addSubscription(groupId: String, topic: String, requestedType: GroupType): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val existing = try {
                val description = admin.describeConsumerGroups(Collections.singleton(groupId), withTimeoutMs(new DescribeConsumerGroupsOptions))
                    .describedGroups().get(groupId).get()
                Option.when(description.groupState() != GroupState.DEAD)(description)
            } catch {
                case e: ExecutionException if e.getCause.isInstanceOf[GroupIdNotFoundException] => None
            }
            existing match {
                case Some(group) if requestedType != null && group.`type`() != requestedType =>
                    (false, s"消费组已存在，实际类型为 ${group.`type`()}，所选类型为 $requestedType")
                case Some(_) =>
                    val offsets = topicEndpointOffsets(admin, topic, OffsetSpec.earliest())
                    val spec = new ListConsumerGroupOffsetsSpec().topicPartitions(offsets.keySet())
                    val committed = admin.listConsumerGroupOffsets(Collections.singletonMap(groupId, spec),
                        withTimeoutMs(new ListConsumerGroupOffsetsOptions)).partitionsToOffsetAndMetadata(groupId).get()
                    val missing = offsets.asScala.filter { case (tp, _) => committed.get(tp) == null }
                    if (missing.isEmpty) {
                        (false, "该消费组已存在此 Topic 的订阅")
                    } else {
                        admin.alterConsumerGroupOffsets(groupId, missing.asJava, withTimeoutMs(new AlterConsumerGroupOffsetsOptions)).all().get()
                        (true, "")
                    }
                case None =>
                    initializeSubscription(groupId, topic, requestedType, topicEndpointOffsets(admin, topic, OffsetSpec.earliest()))
                    (true, "")
            }
        }, e => {
            log.error("addSubscription error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    private def initializeSubscription(groupId: String, topic: String, requestedType: GroupType,
                                       offsets: util.Map[TopicPartition, OffsetAndMetadata]): Unit = {
        val props = new Properties()
        props.put(ConsumerConfig.GROUP_ID_CONFIG, groupId)
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        Option(requestedType).foreach(t => props.put(ConsumerConfig.GROUP_PROTOCOL_CONFIG, t.name().toLowerCase(Locale.ROOT)))
        // This member must leave the group once its initial offsets have been committed.
        Using.resource(ClientCacheKey.current(props).createConsumer()) { consumer =>
            consumer.subscribe(Collections.singletonList(topic))
            val deadline = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs().millis.fromNow
            while (!consumer.assignment().containsAll(offsets.keySet()) && deadline.hasTimeLeft()) {
                consumer.poll(Duration.ofMillis(deadline.timeLeft.toMillis.max(0L).min(250L)))
            }
            if (!consumer.assignment().containsAll(offsets.keySet())) {
                throw new IllegalStateException("等待 Topic 分区分配超时，未提交初始位点")
            }
            consumer.commitSync(offsets)
        }
    }

    def resetOffsetToEndpoint(groupId: String, topic: String, endpoint: OffsetSpec): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val offsets = topicEndpointOffsets(admin, topic, endpoint)
            admin.alterConsumerGroupOffsets(groupId, offsets, withTimeoutMs(new AlterConsumerGroupOffsetsOptions)).all().get()
            (true, "")
        }, e => {
            log.error("resetOffsetToEndpoint error", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    private def topicEndpointOffsets(admin: Admin, topic: String, endpoint: OffsetSpec): util.Map[TopicPartition, OffsetAndMetadata] = {
        val description = admin.describeTopics(Collections.singleton(topic), withTimeoutMs(new DescribeTopicsOptions))
            .topicNameValues().get(topic).get()
        val requests = description.partitions().asScala.map(p => new TopicPartition(topic, p.partition()) -> endpoint).toMap
        val positions = admin.listOffsets(requests.asJava, withTimeoutMs(new ListOffsetsOptions)).all().get()
        positions.asScala.iterator.map { case (tp, result) => tp -> new OffsetAndMetadata(result.offset()) }.toMap.asJava
    }

    def resetPartitionToTargetOffset(groupId: String, partition: TopicPartition, offset: Long): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            admin.alterConsumerGroupOffsets(groupId, Map(partition -> new OffsetAndMetadata(offset)).asJava).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        }, e => {
            log.error("resetPartitionToTargetOffset error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def resetOffsetByTimestamp(groupId: String, topicPartitions: util.List[TopicPartition],
        timestamp: java.lang.Long): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            val logOffsets = getLogTimestampOffsets(admin, groupId, topicPartitions.asScala, timestamp)
            val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
            admin.alterConsumerGroupOffsets(groupId, logOffsets.asJava).all().get(timeoutMs, TimeUnit.MILLISECONDS)
            (true, "")
        }, e => {
            log.error("resetOffsetByTimestamp error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    /**
     *
     * @return k: topic, v: list[topic].
     */
    def listSubscribeTopics(groupId: String): util.Map[String, util.List[TopicPartition]] = {
        val commitOffs = getCommittedOffsets(groupId)
        val map: util.Map[String, util.List[TopicPartition]] = new util.HashMap[String, util.List[TopicPartition]]()
        for (t <- commitOffs.keySet) {
            if (!map.containsKey(t.topic())) {
                map.put(t.topic(), new util.ArrayList[TopicPartition]())
            }
            map.get(t.topic()).add(t)
        }
        map
    }

    /**
     *
     * @return k: groupId, v: list[topic].
     */
    def listSubscribeTopics(groups: util.Set[String]): util.Map[String, util.List[TopicPartition]] = {
        val map: util.Map[String, util.List[TopicPartition]] = new util.HashMap[String, util.List[TopicPartition]]()
        withAdminClientAndCatchError(admin => {
            for (groupId <- groups.asScala) {
                val commitOffs = admin.listConsumerGroupOffsets(
                    groupId
                ).partitionsToOffsetAndMetadata.get.asScala

                for (t <- commitOffs.keySet) {
                    if (!map.containsKey(groupId)) {
                        map.put(groupId, new util.ArrayList[TopicPartition]())
                    }
                    map.get(groupId).add(t)
                }
            }
            map
        }, e => {
            log.error("listSubscribeTopics error.", e)
            map
        }).asInstanceOf[util.Map[String, util.List[TopicPartition]]]
    }

    private def describeConsumerGroups(groupIds: util.Set[String]): mutable.Map[String, ConsumerGroupDescription] = {
        withAdminClientAndCatchError(admin => {
            admin.describeConsumerGroups(groupIds).describedGroups().asScala.map {
                case (groupId, groupDescriptionFuture) => (groupId, groupDescriptionFuture.get())
            }
        }, e => {
            log.error("describeConsumerGroups error.", e)
            mutable.Map.empty
        }).asInstanceOf[mutable.Map[String, ConsumerGroupDescription]]
    }

    private def getCommittedOffsets(groupId: String): Map[TopicPartition, OffsetAndMetadata] = {
        withAdminClientAndCatchError(admin => {
            admin.listConsumerGroupOffsets(
                groupId
            ).partitionsToOffsetAndMetadata.get.asScala
        }, e => {
            log.error("describeConsumerGroups error.", e)
            mutable.Map.empty
        }).asInstanceOf[Map[TopicPartition, OffsetAndMetadata]]
    }

    private def getLogTimestampOffsets(admin: Admin, groupId: String, topicPartitions: Seq[TopicPartition],
        timestamp: java.lang.Long): Map[TopicPartition, OffsetAndMetadata] = {
        val timestampOffsets = topicPartitions.map { topicPartition =>
            topicPartition -> OffsetSpec.forTimestamp(timestamp)
        }.toMap
        val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
        val offsets = admin.listOffsets(
            timestampOffsets.asJava,
            new ListOffsetsOptions().timeoutMs(timeoutMs)
        ).all.get
        val (successfulOffsetsForTimes, unsuccessfulOffsetsForTimes) =
            offsets.asScala.partition(_._2.offset != ListOffsetsResponse.UNKNOWN_OFFSET)

        val successfulLogTimestampOffsets = successfulOffsetsForTimes.map {
            case (topicPartition, listOffsetsResultInfo) => topicPartition -> new OffsetAndMetadata(listOffsetsResultInfo.offset)
        }.toMap

        unsuccessfulOffsetsForTimes.foreach { entry =>
            log.warn(s"\nWarn: Partition " + entry._1.partition() + " from topic " + entry._1.topic() +
                " is empty. Falling back to latest known offset.")
        }

        successfulLogTimestampOffsets ++ getLogEndOffsets(admin, unsuccessfulOffsetsForTimes.keySet.toSeq)
    }

    private def getLogEndOffsets(admin: Admin,
        topicPartitions: Seq[TopicPartition]): Predef.Map[TopicPartition, OffsetAndMetadata] = {
        val endOffsets = topicPartitions.map { topicPartition =>
            topicPartition -> OffsetSpec.latest
        }.toMap
        val timeoutMs = ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs()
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

    class TopicPartitionConsumeInfo {

        @BeanProperty
        var topicPartition: TopicPartition = null

        @BeanProperty
        var groupId = ""

        @BeanProperty
        var consumerOffset: Long = 0L

        @BeanProperty
        var logEndOffset: Long = 0L

        @BeanProperty
        var lag = 0L

        @BeanProperty
        var consumerId = ""

        @BeanProperty
        var clientId = ""

        @BeanProperty
        var host = ""
    }

}
