package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.dto.GroupOffsetInput;
import com.xuxd.kafka.console.beans.vo.GroupOffsetResult;
import org.apache.kafka.clients.admin.AlterConfigOp;

import java.util.List;

public interface ShareGroupService {
    record Setting(String name, String value, String source, boolean editable, boolean overridden) {}
    record TopicResult(String topic, boolean success, String error) {}

    List<Setting> settings(String groupId);

    List<Setting> dlqSettings(String groupId);

    void changeSetting(String groupId, String name, String value, AlterConfigOp.OpType operation);

    List<GroupOffsetResult> reset(String groupId, List<GroupOffsetInput> partitions);

    List<GroupOffsetInput> committedOffsets(String sourceGroup);

    List<GroupOffsetInput> offsetsFromCsv(String targetGroup, String csv);

    List<GroupOffsetResult> initialize(String groupId, List<GroupOffsetInput> partitions);

    List<TopicResult> deleteOffsets(String groupId, List<String> topics);

    void deleteGroup(String groupId);
}
