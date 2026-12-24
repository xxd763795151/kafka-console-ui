package io.github.xxd763795151.kcu.utils;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.*;

import java.util.*;
import java.util.function.Function;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public final class GroupOffsets {
    private GroupOffsets() {}

    public static List<GroupOffsetResult> partitionResults(Map<TopicPartition, Long> targets,
                                               Function<TopicPartition, KafkaFuture<Void>> partitionResult) {
        var rows = new ArrayList<GroupOffsetResult>();
        for (var target : targets.entrySet()) {
            var tp = target.getKey();
            String error = null;
            try {
                await(partitionResult.apply(tp));
            } catch (KafkaException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
                error = failure(ex);
            }
            rows.add(new GroupOffsetResult(tp.topic(), tp.partition(), target.getValue().toString(), error == null, error));
        }
        return rows;
    }

    public static Map<TopicPartition, Long> parseOffsets(List<GroupOffsetInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException("请选择分区");
        }
        var targets = new LinkedHashMap<TopicPartition, Long>();
        for (var input : inputs) {
            if (input == null || input.topic() == null || input.topic().isBlank() || input.partition() == null || input.partition() < 0) {
                throw new IllegalArgumentException("Topic 或分区无效");
            }
            if (input.offset() == null || !input.offset().matches("[0-9]+")) {
                throw new IllegalArgumentException("位点必须是非负整数");
            }
            long offset;
            try {
                offset = Long.parseLong(input.offset());
            } catch (NumberFormatException ex) {
                throw new IllegalArgumentException("位点超过 64 位整数范围");
            }
            if (targets.put(new TopicPartition(input.topic(), input.partition()), offset) != null) {
                throw new IllegalArgumentException("请求中存在重复分区");
            }
        }
        return targets;
    }

    public static String failure(KafkaException ex) {
        if (ex instanceof GroupNotEmptyException) {
            return "组中仍有活跃成员";
        }
        if (ex instanceof UnknownTopicOrPartitionException) {
            return "Topic 或分区不存在";
        }
        if (ex instanceof InvalidConfigurationException || ex instanceof InvalidRequestException || ex instanceof InvalidPartitionsException) {
            return "Kafka 拒绝参数：" + ex.getMessage();
        }
        if (ex instanceof TimeoutException) {
            return "Kafka 请求超时，请刷新并核对实际结果";
        }
        if (ex instanceof AuthorizationException || ex instanceof AuthenticationException ||
                ex instanceof UnsupportedVersionException || ex instanceof GroupIdNotFoundException) {
            return KafkaAdminResults.reason(ex);
        }
        return "Kafka 操作失败（" + ex.getClass().getSimpleName() + "）";
    }
}
