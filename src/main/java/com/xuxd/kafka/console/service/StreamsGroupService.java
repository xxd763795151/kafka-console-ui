package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.TopicPartition;
import org.springframework.stereotype.Service;

import java.util.*;

import static com.xuxd.kafka.console.service.DiagnosticsService.await;
import static com.xuxd.kafka.console.service.GroupOffsets.*;

@Service
public class StreamsGroupService extends KafkaConsole {
    public StreamsGroupService(KafkaConfig config) {
        super(config);
    }

    private StreamsGroupDescription describe(Admin admin, String groupId) {
        if (groupId == null || groupId.isBlank()) throw new IllegalArgumentException("请选择 Streams 组");
        return await(admin.describeStreamsGroups(List.of(groupId), withTimeoutMs(new DescribeStreamsGroupsOptions()))
                .describedGroups().get(groupId));
    }

    public List<OffsetInput> offsets(String groupId) {
        return withAdminClient(admin -> {
            // OffsetFetch also accepts ordinary consumer groups. Verify the group type first.
            describe(admin, groupId);
            var result = admin.listStreamsGroupOffsets(Map.of(groupId, new ListStreamsGroupOffsetsSpec()),
                    withTimeoutMs(new ListStreamsGroupOffsetsOptions()).requireStable(true));
            return await(result.partitionsToOffsetAndMetadata(groupId)).entrySet().stream()
                    .filter(e -> e.getValue() != null)
                    .map(e -> new OffsetInput(e.getKey().topic(), e.getKey().partition(), Long.toString(e.getValue().offset())))
                    .sorted(Comparator.comparing(OffsetInput::topic).thenComparingInt(OffsetInput::partition)).toList();
        });
    }

    public List<OffsetResult> reset(String groupId, List<OffsetInput> partitions) {
        var targets = parseOffsets(partitions);
        return withAdminClient(admin -> {
            if (describe(admin, groupId).groupState() != GroupState.EMPTY) {
                throw new IllegalArgumentException("请先停止 Streams 应用，等待组进入 Empty 状态");
            }
            var offsets = new LinkedHashMap<TopicPartition, OffsetAndMetadata>();
            targets.forEach((tp, offset) -> offsets.put(tp, new OffsetAndMetadata(offset)));
            var result = admin.alterStreamsGroupOffsets(groupId, offsets, withTimeoutMs(new AlterStreamsGroupOffsetsOptions()));
            return partitionResults(targets, result::partitionResult);
        });
    }
}
