package com.xuxd.kafka.console.service;

import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.*;

import java.util.*;
import java.util.function.Function;

import static com.xuxd.kafka.console.service.DiagnosticsService.await;

public final class GroupOffsets {
    private GroupOffsets() {}

    public record OffsetInput(String topic, Integer partition, String offset) {}
    public record OffsetResult(String topic, int partition, String offset, boolean success, String error) {}

    static List<OffsetResult> partitionResults(Map<TopicPartition, Long> targets,
                                               Function<TopicPartition, KafkaFuture<Void>> partitionResult) {
        var rows = new ArrayList<OffsetResult>();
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
            rows.add(new OffsetResult(tp.topic(), tp.partition(), target.getValue().toString(), error == null, error));
        }
        return rows;
    }

    static Map<TopicPartition, Long> parseOffsets(List<OffsetInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException("请选择要重置的分区");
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
            return DiagnosticsService.reason(ex);
        }
        return "Kafka 操作失败（" + ex.getClass().getSimpleName() + "）";
    }
}
