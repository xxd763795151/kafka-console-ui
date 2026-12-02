package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.*;
import org.springframework.stereotype.Service;

import java.util.*;

import static com.xuxd.kafka.console.service.DiagnosticsService.await;

@Service
public class ShareGroupService extends KafkaConsole {
    public ShareGroupService(KafkaConfig config) {
        super(config);
    }

    public record Setting(String name, String value, String source, boolean editable, boolean overridden) {}
    public record OffsetInput(String topic, Integer partition, String offset) {}
    public record OffsetResult(String topic, int partition, String offset, boolean success, String error) {}
    public record TopicResult(String topic, boolean success, String error) {}

    private ShareGroupDescription describe(Admin admin, String groupId) {
        if (groupId == null || groupId.isBlank()) throw new IllegalArgumentException("请选择 Share 组");
        return await(admin.describeShareGroups(List.of(groupId), withTimeoutMs(new DescribeShareGroupsOptions()))
                .describedGroups().get(groupId));
    }

    private Config config(Admin admin, ConfigResource resource) {
        return await(admin.describeConfigs(List.of(resource), withTimeoutMs(new DescribeConfigsOptions()))
                .values().get(resource));
    }

    public List<Setting> settings(String groupId) {
        return withAdminClient(admin -> {
            describe(admin, groupId);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, groupId);
            return config(admin, resource).entries().stream().filter(e -> e.name().startsWith("share."))
                    .sorted(Comparator.comparing(ConfigEntry::name))
                    .map(e -> new Setting(e.name(), e.isSensitive() ? null : e.value(), e.source().name(),
                            !e.isReadOnly() && !e.isSensitive(), e.source() == ConfigEntry.ConfigSource.DYNAMIC_GROUP_CONFIG))
                    .toList();
        });
    }

    public void changeSetting(String groupId, String name, String value, AlterConfigOp.OpType operation) {
        if (name == null || !name.startsWith("share.")) throw new IllegalArgumentException("请选择 Share 组配置项");
        if (operation == AlterConfigOp.OpType.SET && (value == null || value.isBlank())) {
            throw new IllegalArgumentException("配置值不能为空");
        }
        withAdminClient(admin -> {
            describe(admin, groupId);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, groupId);
            var entry = config(admin, resource).get(name);
            if (entry == null || entry.isReadOnly() || entry.isSensitive()) throw new IllegalArgumentException("此配置项不可修改");
            var op = new AlterConfigOp(new ConfigEntry(name, value), operation);
            return await(admin.incrementalAlterConfigs(Map.of(resource, List.of(op)),
                    withTimeoutMs(new AlterConfigsOptions())).values().get(resource));
        });
    }

    public List<OffsetResult> reset(String groupId, List<OffsetInput> partitions) {
        var targets = parseOffsets(partitions);
        return withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            var result = admin.alterShareGroupOffsets(groupId, targets, withTimeoutMs(new AlterShareGroupOffsetsOptions()));
            var rows = new ArrayList<OffsetResult>();
            for (var target : targets.entrySet()) {
                var tp = target.getKey();
                String error = null;
                try {
                    await(result.partitionResult(tp));
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) throw ex;
                    error = failure(ex);
                }
                rows.add(new OffsetResult(tp.topic(), tp.partition(), target.getValue().toString(), error == null, error));
            }
            return rows;
        });
    }

    private void requireEmpty(Admin admin, String groupId) {
        if (describe(admin, groupId).groupState() != GroupState.EMPTY) {
            throw new IllegalArgumentException("请先停止消费，等待 Share 组进入 Empty 状态");
        }
    }

    public List<TopicResult> deleteOffsets(String groupId, List<String> topics) {
        if (topics == null || topics.isEmpty()) throw new IllegalArgumentException("请选择要删除位点的 Topic");
        var targets = new LinkedHashSet<String>();
        for (String topic : topics) {
            if (topic == null || topic.isBlank()) throw new IllegalArgumentException("Topic 名称不能为空");
            if (!targets.add(topic)) throw new IllegalArgumentException("请求中存在重复 Topic");
        }
        return withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            var result = admin.deleteShareGroupOffsets(groupId, targets, withTimeoutMs(new DeleteShareGroupOffsetsOptions()));
            var rows = new ArrayList<TopicResult>();
            for (String topic : targets) {
                try {
                    await(result.topicResult(topic));
                    rows.add(new TopicResult(topic, true, null));
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) throw ex;
                    String error = ex instanceof UnknownTopicOrPartitionException
                            ? "Topic 不存在或该组没有可删除的位点" : failure(ex);
                    rows.add(new TopicResult(topic, false, error));
                }
            }
            return rows;
        });
    }

    public void deleteGroup(String groupId) {
        withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            return await(admin.deleteShareGroups(List.of(groupId), withTimeoutMs(new DeleteShareGroupsOptions()))
                    .deletedGroups().get(groupId));
        });
    }

    static Map<TopicPartition, Long> parseOffsets(List<OffsetInput> inputs) {
        if (inputs == null || inputs.isEmpty()) throw new IllegalArgumentException("请选择要重置的分区");
        var targets = new LinkedHashMap<TopicPartition, Long>();
        for (var input : inputs) {
            if (input == null || input.topic() == null || input.topic().isBlank() || input.partition() == null || input.partition() < 0) {
                throw new IllegalArgumentException("Topic 或分区无效");
            }
            if (input.offset() == null || !input.offset().matches("[0-9]+")) throw new IllegalArgumentException("位点必须是非负整数");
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
        if (ex instanceof GroupNotEmptyException) return "组中仍有活跃成员";
        if (ex instanceof UnknownTopicOrPartitionException) return "Topic 或分区不存在";
        if (ex instanceof InvalidConfigurationException || ex instanceof InvalidRequestException || ex instanceof InvalidPartitionsException) {
            return "Kafka 拒绝参数：" + ex.getMessage();
        }
        if (ex instanceof TimeoutException) return "Kafka 请求超时，请刷新并核对实际结果";
        if (ex instanceof AuthorizationException || ex instanceof AuthenticationException ||
                ex instanceof UnsupportedVersionException || ex instanceof GroupIdNotFoundException) {
            return DiagnosticsService.reason(ex);
        }
        return "Kafka 操作失败（" + ex.getClass().getSimpleName() + "）";
    }
}
