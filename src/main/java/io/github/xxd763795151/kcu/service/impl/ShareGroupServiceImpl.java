package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ShareGroupService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.*;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.*;

import static io.github.xxd763795151.kcu.utils.GroupOffsets.*;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

@Service
public class ShareGroupServiceImpl extends KafkaConsole implements ShareGroupService {
    private static final Set<String> DLQ_SETTINGS = Set.of(
            "errors.deadletterqueue.topic.name", "errors.deadletterqueue.copy.record.enable");

    public ShareGroupServiceImpl(KafkaConfig config) {
        super(config);
    }

    private ShareGroupDescription describe(Admin admin, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            throw new IllegalArgumentException("请选择 Share 组");
        }
        return await(admin.describeShareGroups(List.of(groupId), withTimeoutMs(new DescribeShareGroupsOptions()))
                .describedGroups().get(groupId));
    }

    private Config config(Admin admin, ConfigResource resource) {
        return await(admin.describeConfigs(List.of(resource), withTimeoutMs(new DescribeConfigsOptions()))
                .values().get(resource));
    }

    @Override
    public List<Setting> settings(String groupId) {
        return settings(groupId, false);
    }

    @Override
    public List<Setting> dlqSettings(String groupId) {
        return settings(groupId, true);
    }

    private List<Setting> settings(String groupId, boolean dlq) {
        return withAdminClient(admin -> {
            if (dlq) {
                requireDlqFeature(admin);
            }
            describe(admin, groupId);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, groupId);
            return config(admin, resource).entries().stream()
                    .filter(e -> dlq ? DLQ_SETTINGS.contains(e.name()) : e.name().startsWith("share."))
                    .sorted(Comparator.comparing(ConfigEntry::name))
                    .map(e -> new Setting(e.name(), e.isSensitive() ? null : e.value(), e.source().name(),
                            !e.isReadOnly() && !e.isSensitive(), e.source() == ConfigEntry.ConfigSource.DYNAMIC_GROUP_CONFIG))
                    .toList();
        });
    }

    private void requireDlqFeature(Admin admin) {
        var metadata = await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata());
        if (metadata.finalizedFeaturesEpoch().isEmpty()) {
            throw new IllegalArgumentException("集群未报告 share.version 的生效级别，无法确认 Share 死信队列可用");
        }
        var version = metadata.finalizedFeatures().get("share.version");
        int level = version == null ? 0 : version.maxVersionLevel();
        if (level < 2) {
            throw new IllegalArgumentException("Share 死信队列需要 share.version ≥ 2，当前生效级别为 " + level);
        }
    }

    @Override
    public void changeSetting(String groupId, String name, String value, AlterConfigOp.OpType operation) {
        if (name == null || !(name.startsWith("share.") || DLQ_SETTINGS.contains(name))) {
            throw new IllegalArgumentException("请选择 Share 组配置项");
        }
        if (operation == AlterConfigOp.OpType.SET && (value == null || value.isBlank())) {
            throw new IllegalArgumentException("配置值不能为空");
        }
        withAdminClient(admin -> {
            if (DLQ_SETTINGS.contains(name)) {
                requireDlqFeature(admin);
            }
            describe(admin, groupId);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, groupId);
            var entry = config(admin, resource).get(name);
            if (entry == null || entry.isReadOnly() || entry.isSensitive()) {
                throw new IllegalArgumentException("此配置项不可修改");
            }
            var op = new AlterConfigOp(new ConfigEntry(name, value), operation);
            return await(admin.incrementalAlterConfigs(Map.of(resource, List.of(op)),
                    withTimeoutMs(new AlterConfigsOptions())).values().get(resource));
        });
    }

    @Override
    public List<GroupOffsetResult> reset(String groupId, List<GroupOffsetInput> partitions) {
        var targets = parseOffsets(partitions);
        return withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            return writeOffsets(admin, groupId, targets);
        });
    }

    @Override
    public List<GroupOffsetInput> committedOffsets(String sourceGroup) {
        if (sourceGroup == null || sourceGroup.isBlank()) {
            throw new IllegalArgumentException("请输入源消费组 ID");
        }
        return withAdminClient(admin -> {
            await(admin.describeConsumerGroups(List.of(sourceGroup), withTimeoutMs(new DescribeConsumerGroupsOptions()))
                    .describedGroups().get(sourceGroup));
            var offsets = await(admin.listConsumerGroupOffsets(Map.of(sourceGroup, new ListConsumerGroupOffsetsSpec()),
                    withTimeoutMs(new ListConsumerGroupOffsetsOptions()).requireStable(true)).partitionsToOffsetAndMetadata(sourceGroup));
            var rows = offsets.entrySet().stream().filter(e -> e.getValue() != null)
                    .map(e -> new GroupOffsetInput(e.getKey().topic(), e.getKey().partition(), Long.toString(e.getValue().offset())))
                    .sorted(Comparator.comparing(GroupOffsetInput::topic).thenComparingInt(GroupOffsetInput::partition)).toList();
            if (rows.isEmpty()) {
                throw new IllegalArgumentException("源消费组没有已提交位点");
            }
            return rows;
        });
    }

    @Override
    public List<GroupOffsetInput> offsetsFromCsv(String targetGroup, String csv) {
        if (targetGroup == null || targetGroup.isBlank()) {
            throw new IllegalArgumentException("请输入目标 Share 组 ID");
        }
        if (csv == null || csv.isBlank()) {
            throw new IllegalArgumentException("CSV 文件为空");
        }
        var rows = new ArrayList<GroupOffsetInput>();
        try (var parser = CSVParser.parse(csv.startsWith("\uFEFF") ? csv.substring(1) : csv, CSVFormat.DEFAULT)) {
            int columns = 0;
            for (var row : parser) {
                if (columns == 0) {
                    columns = row.size();
                }
                if ((columns != 3 && columns != 4) || row.size() != columns) {
                    throw new IllegalArgumentException("CSV 第 " + row.getRecordNumber() + " 条记录列数有误，请统一使用三列或四列");
                }
                if (columns == 4 && !targetGroup.equals(row.get(0))) {
                    continue;
                }
                String partition = row.get(columns - 2);
                try {
                    if (!partition.matches("[0-9]+")) {
                        throw new NumberFormatException();
                    }
                    rows.add(new GroupOffsetInput(row.get(columns - 3), Integer.parseInt(partition), row.get(columns - 1)));
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("CSV 第 " + row.getRecordNumber() + " 条记录分区号无效");
                }
            }
        } catch (IOException | UncheckedIOException ex) {
            throw new IllegalArgumentException("CSV 文件格式有误，请检查引号和分隔符", ex);
        }
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("CSV 中没有目标组可导入的分区");
        }
        parseOffsets(rows);
        return rows;
    }

    @Override
    public List<GroupOffsetResult> initialize(String groupId, List<GroupOffsetInput> partitions) {
        var targets = parseOffsets(partitions);
        return withAdminClient(admin -> {
            try {
                requireEmpty(admin, groupId);
            } catch (GroupIdNotFoundException missing) {
                // Kafka creates a missing Share group when it accepts the offsets.
            }
            return writeOffsets(admin, groupId, targets);
        });
    }

    private List<GroupOffsetResult> writeOffsets(Admin admin, String groupId, Map<TopicPartition, Long> targets) {
        var result = admin.alterShareGroupOffsets(groupId, targets, withTimeoutMs(new AlterShareGroupOffsetsOptions()));
        return partitionResults(targets, result::partitionResult);
    }

    private void requireEmpty(Admin admin, String groupId) {
        if (describe(admin, groupId).groupState() != GroupState.EMPTY) {
            throw new IllegalArgumentException("请先停止消费，等待 Share 组进入 Empty 状态");
        }
    }

    @Override
    public List<TopicResult> deleteOffsets(String groupId, List<String> topics) {
        if (topics == null || topics.isEmpty()) {
            throw new IllegalArgumentException("请选择要删除位点的 Topic");
        }
        var targets = new LinkedHashSet<String>();
        for (String topic : topics) {
            if (topic == null || topic.isBlank()) {
                throw new IllegalArgumentException("Topic 名称不能为空");
            }
            if (!targets.add(topic)) {
                throw new IllegalArgumentException("请求中存在重复 Topic");
            }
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
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    String error = ex instanceof UnknownTopicOrPartitionException
                            ? "Topic 不存在或该组没有可删除的位点" : failure(ex);
                    rows.add(new TopicResult(topic, false, error));
                }
            }
            return rows;
        });
    }

    @Override
    public void deleteGroup(String groupId) {
        withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            return await(admin.deleteShareGroups(List.of(groupId), withTimeoutMs(new DeleteShareGroupsOptions()))
                    .deletedGroups().get(groupId));
        });
    }

}
