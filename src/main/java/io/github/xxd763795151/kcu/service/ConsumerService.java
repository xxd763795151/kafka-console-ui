package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import java.util.List;
import java.util.Set;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.TopicPartition;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-10 19:39:26
 **/
public interface ConsumerService {

    ResponseData getConsumerGroupList(List<String> groupIds, Set<GroupState> states);

    ResponseData deleteConsumerGroup(String groupId);

    ResponseData getConsumerMembers(String groupId);

    ResponseData getConsumerDetail(String groupId);

    ResponseData addSubscription(String groupId, String topic, String groupType);

    ResponseData resetOffsetToEndpoint(String groupId, String topic, OffsetSpec strategy);

    ResponseData resetOffsetByDate(String groupId, String topic, String dateStr);

    ResponseData resetPartitionToTargetOffset(String groupId, TopicPartition partition, long offset);

    ResponseData getGroupIdList();

    ResponseData getSubscribeTopicList(String groupId);

    ResponseData getTopicSubscribedByGroups(String topic);

    ResponseData getOffsetPartition(String groupId);

    ResponseData<Set<String>> getSubscribedGroups(String topic);
}
