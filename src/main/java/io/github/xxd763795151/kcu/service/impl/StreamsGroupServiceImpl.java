package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.StreamsGroupService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.config.ConfigResource;
import org.springframework.stereotype.Service;

import java.util.*;

import static io.github.xxd763795151.kcu.utils.GroupOffsets.*;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

@Service
public class StreamsGroupServiceImpl extends KafkaConsole implements StreamsGroupService {
    private static final String ASSIGNOR_NAME = "streams.assignor.name";

    public StreamsGroupServiceImpl(KafkaConfig config) {
        super(config);
    }

    private StreamsGroupDescription describe(Admin admin, String groupId) {
        if (groupId == null || groupId.isBlank()) {
            throw new IllegalArgumentException("请选择 Streams 组");
        }
        return await(admin.describeStreamsGroups(List.of(groupId), withTimeoutMs(new DescribeStreamsGroupsOptions()))
                .describedGroups().get(groupId));
    }

    private ConfigEntry assignorEntry(Admin admin, ConfigResource resource) {
        var config = await(admin.describeConfigs(List.of(resource), withTimeoutMs(new DescribeConfigsOptions()))
                .values().get(resource));
        var entry = config.get(ASSIGNOR_NAME);
        if (entry == null) {
            throw new IllegalArgumentException("集群未报告 " + ASSIGNOR_NAME + " 配置");
        }
        return entry;
    }

    @Override
    public AssignorConfig assignor(String groupId) {
        return withAdminClient(admin -> {
            var description = describe(admin, groupId);
            var entry = assignorEntry(admin, new ConfigResource(ConfigResource.Type.GROUP, groupId));
            return new AssignorConfig(entry.isSensitive() ? null : entry.value(), entry.source().name(),
                    entry.source() == ConfigEntry.ConfigSource.DYNAMIC_GROUP_CONFIG, !entry.isReadOnly() && !entry.isSensitive(),
                    description.assignorName().orElse(null));
        });
    }

    @Override
    public void changeAssignor(String groupId, String value, AlterConfigOp.OpType operation) {
        if (operation == AlterConfigOp.OpType.SET && (value == null || value.isBlank())) {
            throw new IllegalArgumentException("请输入 Broker 已注册的分配器短名");
        }
        withAdminClient(admin -> {
            describe(admin, groupId);
            var resource = new ConfigResource(ConfigResource.Type.GROUP, groupId);
            var entry = assignorEntry(admin, resource);
            if (entry.isReadOnly() || entry.isSensitive()) {
                throw new IllegalArgumentException("分配器配置不可修改");
            }
            var op = new AlterConfigOp(new ConfigEntry(ASSIGNOR_NAME, value), operation);
            return await(admin.incrementalAlterConfigs(Map.of(resource, List.of(op)), withTimeoutMs(new AlterConfigsOptions()))
                    .values().get(resource));
        });
    }

    @Override
    public List<GroupOffsetInput> offsets(String groupId) {
        return withAdminClient(admin -> {
            // OffsetFetch also accepts ordinary consumer groups. Verify the group type first.
            describe(admin, groupId);
            var result = admin.listStreamsGroupOffsets(Map.of(groupId, new ListStreamsGroupOffsetsSpec()),
                    withTimeoutMs(new ListStreamsGroupOffsetsOptions()).requireStable(true));
            return await(result.partitionsToOffsetAndMetadata(groupId)).entrySet().stream()
                    .filter(e -> e.getValue() != null)
                    .map(e -> new GroupOffsetInput(e.getKey().topic(), e.getKey().partition(), Long.toString(e.getValue().offset())))
                    .sorted(Comparator.comparing(GroupOffsetInput::topic).thenComparingInt(GroupOffsetInput::partition)).toList();
        });
    }

    @Override
    public List<GroupOffsetResult> reset(String groupId, List<GroupOffsetInput> partitions) {
        var targets = parseOffsets(partitions);
        return withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            var offsets = new LinkedHashMap<TopicPartition, OffsetAndMetadata>();
            targets.forEach((tp, offset) -> offsets.put(tp, new OffsetAndMetadata(offset)));
            var result = admin.alterStreamsGroupOffsets(groupId, offsets, withTimeoutMs(new AlterStreamsGroupOffsetsOptions()));
            return partitionResults(targets, result::partitionResult);
        });
    }

    @Override
    public void deleteGroup(String groupId) {
        withAdminClient(admin -> {
            requireEmpty(admin, groupId);
            return await(admin.deleteStreamsGroups(List.of(groupId), withTimeoutMs(new DeleteStreamsGroupsOptions()))
                    .deletedGroups().get(groupId));
        });
    }

    private void requireEmpty(Admin admin, String groupId) {
        if (describe(admin, groupId).groupState() != GroupState.EMPTY) {
            throw new IllegalArgumentException("请先停止 Streams 应用，等待组进入 Empty 状态");
        }
    }
}
