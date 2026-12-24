package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.ReplicaAssignment;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.enums.TopicThrottleSwitch;
import io.github.xxd763795151.kcu.beans.enums.TopicType;
import io.github.xxd763795151.kcu.beans.vo.TopicDescriptionVO;
import io.github.xxd763795151.kcu.beans.vo.TopicPartitionVO;
import io.github.xxd763795151.kcu.service.TopicService;
import io.github.xxd763795151.kcu.client.MessageConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.admin.NewPartitions;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-08 20:02:56
 **/
@Service
public class TopicServiceImpl implements TopicService {

    @Autowired
    private TopicConsole topicConsole;

    @Autowired
    private MessageConsole messageConsole;

    @Override public ResponseData getTopicNameList(boolean internal) {
        return ResponseData.create().data(topicConsole.getTopicNameList(internal)).success();
    }

    @Override public ResponseData getTopicList(String topic, TopicType type) {
        Set<String> names;
        if (StringUtils.isNotEmpty(topic)) {
            names = Set.of(topic);
        } else {
            names = type == TopicType.SYSTEM ? topicConsole.getInternalTopicNameList()
                    : topicConsole.getTopicNameList(type == TopicType.ALL);
        }
        var rows = topicConsole.getTopicList(names).stream()
                .filter(d -> type == TopicType.ALL || d.isInternal() == (type == TopicType.SYSTEM))
                .sorted(Comparator.comparing(TopicDescription::name))
                .map(TopicDescriptionVO::from);
        return ResponseData.create().data(rows).success();
    }

    @Override public ResponseData deleteTopics(Collection<String> topics) {
        return topicConsole.deleteTopics(topics).toResponse();
    }

    @Override public ResponseData getTopicPartitionInfo(String topic) {
        List<TopicDescription> list = topicConsole.getTopicList(Collections.singleton(topic));
        if (list.isEmpty()) {
            return ResponseData.create().success();
        }
        List<TopicPartitionVO> rows = list.get(0).partitions().stream().map(TopicPartitionVO::from).toList();
        loadPartitionOffsets(topic, rows);
        return ResponseData.create().data(rows).success();
    }

    private void loadPartitionOffsets(String topic, List<TopicPartitionVO> rows) {
        // A leaderless partition still has useful replica metadata, but cannot serve offset requests.
        Map<TopicPartition, TopicPartitionVO> online = new LinkedHashMap<>();
        for (var row : rows) {
            if (row.getLeader() != null) {
                online.put(new TopicPartition(topic, row.getPartition()), row);
            }
        }
        if (online.isEmpty()) {
            return;
        }

        var offsets = topicConsole.getTopicOffset(topic, new ArrayList<>(online.keySet()));
        Map<TopicPartition, Long> first = new HashMap<>();
        Map<TopicPartition, Long> last = new HashMap<>();
        online.forEach((partition, row) -> {
            Long begin = offsets.beginning().get(partition);
            Long end = offsets.end().get(partition);
            row.setBeginOffset(begin);
            row.setEndOffset(end);
            if (begin != null && end != null) {
                row.setDiff(end - begin);
                if (end > begin) {
                    first.put(partition, begin);
                    last.put(partition, end - 1);
                }
            }
        });

        if (!first.isEmpty()) {
            messageConsole.searchBy(first).forEach((partition, record) -> online.get(partition).setBeginTime(record.timestamp()));
            messageConsole.searchBy(last).forEach((partition, record) -> online.get(partition).setEndTime(record.timestamp()));
        }
    }

    @Override public ResponseData createTopic(NewTopic topic) {
        return topicConsole.createTopic(topic).toResponse();
    }

    @Override public ResponseData addPartitions(String topic, int addNum, List<List<Integer>> newAssignments) {
        List<TopicDescription> list = topicConsole.getTopicList(Collections.singleton(topic));
        if (list.isEmpty()) {
            return ResponseData.create().failed("topic not exist.");
        }
        int total = list.get(0).partitions().size() + addNum;
        var additions = newAssignments.isEmpty() ? NewPartitions.increaseTo(total)
                : NewPartitions.increaseTo(total, newAssignments);
        return topicConsole.createPartitions(Map.of(topic, additions)).toResponse();
    }

    @Override public ResponseData getCurrentReplicaAssignment(String topic) {
        return ResponseData.create().data(topicConsole.currentReplicaAssignment(topic)).success();
    }

    @Override public ResponseData updateReplicaAssignment(ReplicaAssignment assignment) {
        return topicConsole.updateReplicas(assignment).toResponse();
    }

    @Override
    public ResponseData configThrottle(String topic, List<Integer> partitions, TopicThrottleSwitch throttleSwitch) {
        return switch (throttleSwitch) {
            case ON -> topicConsole.configThrottle(topic, partitions).toResponse();
            case OFF -> topicConsole.clearThrottle(topic).toResponse();
        };
    }

    @Override public ResponseData sendStats(String topic) {
        Calendar calendar = Calendar.getInstance();
        long current = calendar.getTimeInMillis();

        calendar.set(Calendar.HOUR_OF_DAY, 0);
        calendar.set(Calendar.MINUTE, 0);
        calendar.set(Calendar.SECOND, 0);
        calendar.set(Calendar.MILLISECOND, 0);
        long today = calendar.getTimeInMillis();

        calendar.add(Calendar.DAY_OF_MONTH, -1);
        long yesterday = calendar.getTimeInMillis();

        Map<TopicPartition, Long> currentOffset = topicConsole.getOffsetForTimestamp(topic, current);
        Map<TopicPartition, Long> todayOffset = topicConsole.getOffsetForTimestamp(topic, today);
        Map<TopicPartition, Long> yesterdayOffset = topicConsole.getOffsetForTimestamp(topic, yesterday);

        if (!currentOffset.keySet().equals(todayOffset.keySet()) || !todayOffset.keySet().equals(yesterdayOffset.keySet())) {
            return ResponseData.create().failed("统计期间分区发生变化，请重新查询");
        }
        return ResponseData.create().data(Map.of(
                "yesterday", sendCount(yesterdayOffset, todayOffset),
                "today", sendCount(todayOffset, currentOffset))).success();
    }

    private Map<String, Object> sendCount(Map<TopicPartition, Long> start, Map<TopicPartition, Long> end) {
        long total = 0;
        List<Map<String, Object>> detail = new ArrayList<>(end.size());
        for (var entry : end.entrySet()) {
            long count = entry.getValue() - start.get(entry.getKey());
            total += count;
            detail.add(Map.of("partition", entry.getKey().partition(), "num", count));
        }
        return Map.of("detail", detail, "total", total);
    }
}
