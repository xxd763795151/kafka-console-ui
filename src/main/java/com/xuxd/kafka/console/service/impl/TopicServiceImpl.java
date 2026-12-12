package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.ReplicaAssignment;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.enums.TopicThrottleSwitch;
import com.xuxd.kafka.console.beans.enums.TopicType;
import com.xuxd.kafka.console.beans.vo.TopicDescriptionVO;
import com.xuxd.kafka.console.beans.vo.TopicPartitionVO;
import com.xuxd.kafka.console.service.TopicService;
import kafka.console.MessageConsole;
import kafka.console.TopicConsole;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.admin.NewPartitions;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import scala.Tuple2;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-08 20:02:56
 **/
@Slf4j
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
        Set<String> topicSet = new HashSet<>();
        switch (type) {
            case SYSTEM:
                Set<String> internalTopicSet = topicConsole.getInternalTopicNameList();
                if (StringUtils.isEmpty(topic)) {
                    topicSet.addAll(internalTopicSet);
                } else {
                    if (internalTopicSet.contains(topic)) {
                        topicSet.add(topic);
                    } else {
                        return ResponseData.create().data(Collections.emptyList()).success();
                    }
                }
                break;
            case NORMAL:
                Set<String> internalTopicS = topicConsole.getInternalTopicNameList();
                if (internalTopicS.contains(topic)) {
                    return ResponseData.create().data(Collections.emptyList()).success();
                }
                topicSet.addAll(StringUtils.isEmpty(topic) ? topicConsole.getTopicNameList(false) : Collections.singleton(topic));
                break;
            default:
                topicSet.addAll(StringUtils.isEmpty(topic) ? topicConsole.getTopicNameList(true) : Collections.singleton(topic));
                break;
        }
        List<TopicDescription> topicDescriptions = topicConsole.getTopicList(topicSet);
        topicDescriptions.sort(Comparator.comparing(TopicDescription::name));

        return ResponseData.create().data(topicDescriptions.stream().map(d -> TopicDescriptionVO.from(d))).success();
    }

    @Override public ResponseData deleteTopics(Collection<String> topics) {
        Tuple2<Object, String> tuple2 = topicConsole.deleteTopics(topics);
        return (Boolean) tuple2._1 ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2);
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
        Map<TopicPartition, Object> first = new HashMap<>();
        Map<TopicPartition, Object> last = new HashMap<>();
        online.forEach((partition, row) -> {
            Long begin = (Long) offsets._1().get(partition);
            Long end = (Long) offsets._2().get(partition);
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
        Tuple2<Object, String> createResult = topicConsole.createTopic(topic);
        return (boolean) createResult._1 ? ResponseData.create().success() : ResponseData.create().failed(String.valueOf(createResult._2));
    }

    @Override public ResponseData addPartitions(String topic, int addNum, List<List<Integer>> newAssignments) {
        List<TopicDescription> list = topicConsole.getTopicList(Collections.singleton(topic));
        if (list.isEmpty()) {
            return ResponseData.create().failed("topic not exist.");
        }
        TopicDescription topicDescription = list.get(0);

        Map<String, NewPartitions> param = new HashMap<>();
        param.put(topic, (newAssignments.size() > 0 ? NewPartitions.increaseTo(topicDescription.partitions().size() + addNum, newAssignments) :
            NewPartitions.increaseTo(topicDescription.partitions().size() + addNum)));

        Tuple2<Object, String> tuple2 = topicConsole.createPartitions(param);
        boolean success = (boolean) tuple2._1();

        return success ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData getCurrentReplicaAssignment(String topic) {
        try {
            return ResponseData.create().data(topicConsole.currentReplicaAssignment(topic)).success();
        } catch (Exception e) {
            log.error("Failed to read replica assignment for {}", topic, e);
            return ResponseData.create().failed(e.getMessage());
        }
    }

    @Override public ResponseData updateReplicaAssignment(ReplicaAssignment assignment) {
        Tuple2<Object, String> tuple2 = topicConsole.updateReplicas(assignment);
        boolean success = (boolean) tuple2._1();
        return success ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override
    public ResponseData configThrottle(String topic, List<Integer> partitions, TopicThrottleSwitch throttleSwitch) {
        Tuple2<Object, String> tuple2 = null;
        switch (throttleSwitch) {
            case ON:
                tuple2 = topicConsole.configThrottle(topic, partitions);
                break;
            case OFF:
                tuple2 = topicConsole.clearThrottle(topic);
                break;
            default:
                throw new IllegalArgumentException("switch is unknown.");
        }
        boolean success = (boolean) tuple2._1();
        return success ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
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

        Map<String, Object> res = new HashMap<>();

        // 昨天的消息数是今天减去昨天的
        AtomicLong yesterdayTotal = new AtomicLong(0L), todayTotal = new AtomicLong(0L);
        Map<Integer, Long> yesterdayDetail = new HashMap<>(), todayDetail = new HashMap<>();
        todayOffset.forEach(((partition, aLong) -> {
            Long last = yesterdayOffset.get(partition);
            long diff = last == null ? aLong : aLong - last;
            yesterdayDetail.put(partition.partition(), diff);
            yesterdayTotal.addAndGet(diff);
        }));
        currentOffset.forEach(((partition, aLong) -> {
            Long last = todayOffset.get(partition);
            long diff = last == null ? aLong : aLong - last;
            todayDetail.put(partition.partition(), diff);
            todayTotal.addAndGet(diff);
        }));

        Map<String, Object> yes = new HashMap<>(), to = new HashMap<>();
        yes.put("detail", convertList(yesterdayDetail));
        yes.put("total", yesterdayTotal.get());
        to.put("detail", convertList(todayDetail));
        to.put("total", todayTotal.get());

        res.put("yesterday", yes);
        res.put("today", to);
        // 今天的消息数是现在减去今天0时的
        return ResponseData.create().data(res).success();
    }

    private List<Map<String, Object>> convertList(Map<Integer, Long> source) {
        List<Map<String, Object>> collect = source.entrySet().stream().map(entry -> {
            Map<String, Object> map = new HashMap<>(3, 1.0f);
            map.put("partition", entry.getKey());
            map.put("num", entry.getValue());
            return map;
        }).collect(Collectors.toList());

        return collect;
    }
}
