package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.CounterList;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.vo.ConsumerDetailVO;
import com.xuxd.kafka.console.beans.vo.ConsumerGroupVO;
import com.xuxd.kafka.console.beans.vo.ConsumerMemberVO;
import com.xuxd.kafka.console.service.ConsumerService;
import com.xuxd.kafka.console.service.TopicConsumerService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import kafka.console.ConsumerConsole;
import kafka.console.TopicConsole;
import org.apache.commons.collections.CollectionUtils;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.admin.MemberDescription;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.internals.Topic;
import org.apache.kafka.common.utils.Utils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import scala.Tuple2;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-10 19:40:10
 **/
@Service
public class ConsumerServiceImpl implements ConsumerService {

    @Autowired
    private ConsumerConsole consumerConsole;

    @Autowired
    private TopicConsole topicConsole;

    @Autowired
    private TopicConsumerService topicConsumerService;

    @Override public ResponseData getConsumerGroupList(List<String> groupIds, Set<GroupState> states) {
        String simulateGroup = "inner_xxx_not_exit_group_###" + System.currentTimeMillis();
        Set<String> groupList = new HashSet<>();
        if (groupIds != null && !groupIds.isEmpty()) {
            if (states != null && !states.isEmpty()) {
                Set<String> stateGroup = consumerConsole.getConsumerGroupIdList(states);
                Set<String> filterGroupList = groupIds.stream().filter(x -> stateGroup.contains(x)).collect(Collectors.toSet());
                if (filterGroupList.isEmpty()) {
                    return ResponseData.create().data(Collections.emptyList()).success();
                } else {
                    groupList.addAll(filterGroupList);
                }
            } else {
                groupList.addAll(groupIds);
            }
        } else {
            groupList.addAll(consumerConsole.getConsumerGroupIdList(states));
            if (groupList.isEmpty()) {
                // The consumer groupId that match the specified states could not find, so simulate an impossible groupId.
                groupList.add(simulateGroup);
            }
        }
        List<ConsumerGroupVO> consumerGroupVOS = consumerConsole.getConsumerGroupList(groupList).stream().map(c -> ConsumerGroupVO.from(c)).collect(Collectors.toList());
        if (consumerGroupVOS.size() == 1 && consumerGroupVOS.get(0).getGroupId().equals(simulateGroup)) {
            consumerGroupVOS.clear();
        }
        consumerGroupVOS.sort(Comparator.comparing(ConsumerGroupVO::getGroupId));
        return ResponseData.create().data(new CounterList<>(consumerGroupVOS)).success();
    }

    @Override public ResponseData deleteConsumerGroup(String groupId) {
        Tuple2<Object, String> tuple2 = consumerConsole.deleteConsumerGroups(Collections.singletonList(groupId));
        return (Boolean) tuple2._1 ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2);
    }

    @Override public ResponseData getConsumerMembers(String groupId) {
        Set<ConsumerGroupDescription> groupList = consumerConsole.getConsumerGroupList(Collections.singleton(groupId));
        if (CollectionUtils.isEmpty(groupList)) {
            return ResponseData.create().data(Collections.emptyList()).success();
        }
        Collection<MemberDescription> members = groupList.stream().findFirst().get().members();
        List<ConsumerMemberVO> vos = members.stream().map(ConsumerMemberVO::from).collect(Collectors.toList());
        vos.sort(Comparator.comparing(ConsumerMemberVO::getClientId));
        return ResponseData.create().data(vos).success();
    }

    @Override public ResponseData getConsumerDetail(String groupId) {
        Collection<ConsumerConsole.TopicPartitionConsumeInfo> consumerDetail;
        try {
            consumerDetail = consumerConsole.getConsumerDetail(groupId);
        } catch (KafkaException ex) {
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }

        List<ConsumerDetailVO> collect = consumerDetail.stream().map(ConsumerDetailVO::from).collect(Collectors.toList());
        Map<String, List<ConsumerDetailVO>> map = collect.stream().collect(Collectors.groupingBy(ConsumerDetailVO::getTopic));

        Map<String, Object> res = new HashMap<>();
        map.forEach((topic, list) -> {
            Map<String, Object> sorting = new HashMap<>();
            Collections.sort(list);
            sorting.put("data", list);
            sorting.put("lag", list.stream().map(ConsumerDetailVO::getLag).reduce(Long::sum));
            res.put(topic, sorting);
        });
        return ResponseData.create().data(res).success();
    }

    @Override public ResponseData addSubscription(String groupId, String topic, String groupType) {
        if (groupId == null || groupId.isBlank() || topic == null || topic.isBlank()) {
            return ResponseData.create().failed("请填写消费组并选择 Topic");
        }
        GroupType requested = groupType == null ? null : GroupType.parse(groupType);
        if (requested != null && requested != GroupType.CLASSIC && requested != GroupType.CONSUMER) {
            return ResponseData.create().failed("新增订阅仅支持 Classic 和 Consumer 类型");
        }
        var result = consumerConsole.addSubscription(groupId, topic, requested);
        return (boolean) result._1() ? ResponseData.create().success() : ResponseData.create().failed(result._2());
    }

    @Override public ResponseData resetOffsetToEndpoint(String groupId, String topic, OffsetSpec strategy) {
        Tuple2<Object, String> tuple2 = consumerConsole.resetOffsetToEndpoint(groupId, topic, strategy);
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData resetOffsetByDate(String groupId, String topic, String dateStr) {
        long timestamp = -1L;
        try {
            StringBuilder sb = new StringBuilder(dateStr.replace(" ", "T")).append(".000+08:00");//固定为utc+08:00东8区来计算
            timestamp = Utils.getDateTime(sb.toString());
        } catch (ParseException e) {
            throw new IllegalArgumentException(e);
        }
        List<TopicPartition> partitions = consumerConsole.listSubscribeTopics(groupId).get(topic);
        Tuple2<Object, String> tuple2 = consumerConsole.resetOffsetByTimestamp(groupId, partitions, timestamp);
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData resetPartitionToTargetOffset(String groupId, TopicPartition partition, long offset) {
        Tuple2<Object, String> tuple2 = consumerConsole.resetPartitionToTargetOffset(groupId, partition, offset);
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData getGroupIdList() {
        Set<String> stateGroup = consumerConsole.getConsumerGroupIdList(null);
        return ResponseData.create().data(stateGroup).success();
    }

    @Override public ResponseData getSubscribeTopicList(String groupId) {
        return ResponseData.create().data(consumerConsole.listSubscribeTopics(groupId).keySet()).success();
    }

    @Override public ResponseData getTopicSubscribedByGroups(String topic) {
        var detailResponse = topicConsumerService.getTopicConsumerDetail(topic, false);
        if (detailResponse.getCode() != ResponseData.SUCCESS_CODE) {
            return detailResponse;
        }
        var detail = detailResponse.getData();
        Map<String, Object> res = new LinkedHashMap<>();
        if (detail != null) {
            for (var group : detail.groups()) {
                List<ConsumerDetailVO> rows = new ArrayList<>(group.data().size());
                for (var row : group.data()) {
                    ConsumerDetailVO vo = new ConsumerDetailVO();
                    vo.setTopic(row.topic());
                    vo.setPartition(row.partition());
                    vo.setGroupId(row.groupId());
                    vo.setConsumerOffset(row.consumerOffset());
                    vo.setLogEndOffset(row.logEndOffset() == null ? -1L : row.logEndOffset());
                    vo.setLag(row.lag() == null ? -1L : row.lag());
                    vo.setConsumerId(row.consumerId());
                    vo.setClientId(row.clientId());
                    vo.setHost(row.host());
                    rows.add(vo);
                }
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("data", rows);
                entry.put("lag", group.lag());
                entry.put("lagComplete", group.lagComplete());
                if (group.warning() != null) {
                    entry.put("warning", group.warning());
                }
                res.put(group.groupId(), entry);
            }
        }
        var response = ResponseData.create().data(res);
        return detail != null && detail.warning() != null ? response.success(detail.warning()) : response.success();
    }

    @Override public ResponseData getOffsetPartition(String groupId) {
        List<TopicDescription> topicList = topicConsole.getTopicList(Collections.singleton(Topic.GROUP_METADATA_TOPIC_NAME));
        if (topicList.isEmpty()) {
            return ResponseData.create().failed(Topic.GROUP_METADATA_TOPIC_NAME + " is null.");
        }
        int size = topicList.get(0).partitions().size();
        return ResponseData.create().data(Utils.abs(groupId.hashCode()) % size);
    }

    @Override public ResponseData<Set<String>> getSubscribedGroups(String topic) {
        return topicConsumerService.getSubscribedGroups(topic);
    }
}
