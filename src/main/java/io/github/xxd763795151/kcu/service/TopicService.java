package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ReplicaAssignment;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.TopicThrottleSwitch;
import io.github.xxd763795151.kcu.beans.enums.TopicType;

import java.util.Collection;
import java.util.List;
import org.apache.kafka.clients.admin.NewTopic;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-08 20:01:49
 **/
public interface TopicService {

    ResponseData getTopicNameList(boolean internal);

    ResponseData getTopicList(String topic, TopicType type);

    ResponseData deleteTopics(Collection<String> topics);

    ResponseData getTopicPartitionInfo(String topic);

    ResponseData createTopic(NewTopic topic);

    ResponseData addPartitions(String topic, int addNum, List<List<Integer>> newAssignmentst);

    ResponseData getCurrentReplicaAssignment(String topic);

    ResponseData updateReplicaAssignment(ReplicaAssignment assignment);

    ResponseData configThrottle(String topic, List<Integer> partitions, TopicThrottleSwitch throttleSwitch);

    ResponseData sendStats(String topic);
}
