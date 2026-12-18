package kafka.console

import com.xuxd.kafka.console.config.KafkaConfig
import org.apache.kafka.clients.admin.{ElectLeadersOptions, ListPartitionReassignmentsOptions, PartitionReassignment}
import org.apache.kafka.common.{ElectionType, TopicPartition}

import java.util
import java.util.Collections
import scala.jdk.CollectionConverters.{CollectionHasAsScala, ListHasAsScala, SetHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-24 23:23:30
 * */
class OperationConsole(config: KafkaConfig, topicConsole: TopicConsole)
    extends KafkaConsole(config: KafkaConfig) with Logging {

    def electPreferredLeader(partitions: util.Set[TopicPartition]): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            admin.electLeaders(ElectionType.PREFERRED, partitions, withTimeoutMs(new ElectLeadersOptions)).all().get()
            (true, "")
        }, e => {
            log.error("electLeaders error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def getTopicPartitions(topic: String): util.Set[TopicPartition] = {
        val topicList = topicConsole.getTopicList(Collections.singleton(topic))
        topicList.asScala.flatMap(_.partitions().asScala.map(t => new TopicPartition(topic, t.partition()))).toSet.asJava
    }

    def modifyInterBrokerThrottle(reassigningBrokers: util.Set[Integer],
        interBrokerThrottle: Long): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            ReplicaReassignments.brokerThrottle(admin, reassigningBrokers, interBrokerThrottle.toString)
            (true, "")
        }, e => {
            log.error("modifyInterBrokerThrottle error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    def clearBrokerLevelThrottles(brokers: util.Set[Integer]): (Boolean, String) = {
        withAdminClientAndCatchError(admin => {
            ReplicaReassignments.brokerThrottle(admin, brokers, null)
            (true, "")
        }, e => {
            log.error("clearBrokerLevelThrottles error.", e)
            (false, e.getMessage)
        }).asInstanceOf[(Boolean, String)]
    }

    /**
     * current reassigning is active.
     */
    def currentReassignments(): util.Map[TopicPartition, PartitionReassignment] = {
        withAdminClientAndCatchError(admin => {
            admin.listPartitionReassignments(withTimeoutMs(new ListPartitionReassignmentsOptions)).reassignments().get()
        }, e => {
            log.error("listPartitionReassignments error.", e)
            Collections.emptyMap()
        }).asInstanceOf[util.Map[TopicPartition, PartitionReassignment]]
    }

    def cancelPartitionReassignments(reassignments: util.Set[TopicPartition]): util.Map[TopicPartition, Throwable] = {
        withAdminClientAndCatchError(admin => {
            ReplicaReassignments.cancel(admin, reassignments)
        }, e => {
            log.error("cancelPartitionReassignments error.", e)
            throw e
        }).asInstanceOf[util.Map[TopicPartition, Throwable]]
    }

    def proposedAssignments(topic: String, brokers: util.List[Integer]): util.Map[TopicPartition, util.List[Integer]] = {
        withAdminClient(admin => ReplicaReassignments.propose(admin, topic, brokers))
    }
}
