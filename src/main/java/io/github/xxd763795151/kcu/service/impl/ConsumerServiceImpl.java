package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.CounterList;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.vo.ConsumerDetailVO;
import io.github.xxd763795151.kcu.beans.vo.ConsumerGroupVO;
import io.github.xxd763795151.kcu.beans.vo.ConsumerMemberVO;
import io.github.xxd763795151.kcu.service.ConsumerService;
import io.github.xxd763795151.kcu.service.TopicConsumerService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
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
import io.github.xxd763795151.kcu.client.ConsumerConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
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
import org.springframework.util.CollectionUtils;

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
        }
        if (groupList.isEmpty()) {
            return ResponseData.create().data(new CounterList<>(List.of())).success();
        }
        List<ConsumerGroupVO> consumerGroupVOS = consumerConsole.getConsumerGroupList(groupList).stream()
                .map(ConsumerGroupVO::from).collect(Collectors.toList());
        consumerGroupVOS.sort(Comparator.comparing(ConsumerGroupVO::getGroupId));
        return ResponseData.create().data(new CounterList<>(consumerGroupVOS)).success();
    }

    @Override public ResponseData deleteConsumerGroup(String groupId) {
        return consumerConsole.deleteConsumerGroups(Collections.singletonList(groupId)).toResponse();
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

        var topics = consumerDetail.stream().collect(Collectors.groupingBy(row -> row.topicPartition().topic()));
        Map<String, Object> res = new HashMap<>();
        topics.forEach((topic, rows) -> {
            var data = rows.stream().map(ConsumerDetailVO::from).sorted().toList();
            // 只要有分区缺少末端位点，就不能把它的 -1 加进总积压。
            long lag = rows.stream().anyMatch(row -> row.logEndOffset() == null)
                    ? -1L : rows.stream().mapToLong(ConsumerConsole.TopicPartitionConsumeInfo::lag).sum();
            res.put(topic, Map.of("data", data, "lag", lag));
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
        return consumerConsole.addSubscription(groupId, topic, requested).toResponse();
    }

    @Override public ResponseData resetOffsetToEndpoint(String groupId, String topic, OffsetSpec strategy) {
        return consumerConsole.resetOffsetToEndpoint(groupId, topic, strategy).toResponse();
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
        return consumerConsole.resetOffsetByTimestamp(groupId, partitions, timestamp).toResponse();
    }

    @Override public ResponseData resetPartitionToTargetOffset(String groupId, TopicPartition partition, long offset) {
        return consumerConsole.resetPartitionToTargetOffset(groupId, partition, offset).toResponse();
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
