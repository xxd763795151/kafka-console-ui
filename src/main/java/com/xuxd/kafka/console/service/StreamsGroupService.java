package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.dto.GroupOffsetInput;
import com.xuxd.kafka.console.beans.vo.GroupOffsetResult;
import org.apache.kafka.clients.admin.AlterConfigOp;

import java.util.List;

public interface StreamsGroupService {
    record AssignorConfig(String value, String source, boolean overridden, boolean editable, String nextAssignor) {}

    AssignorConfig assignor(String groupId);

    void changeAssignor(String groupId, String value, AlterConfigOp.OpType operation);

    List<GroupOffsetInput> offsets(String groupId);

    List<GroupOffsetResult> reset(String groupId, List<GroupOffsetInput> partitions);

    void deleteGroup(String groupId);
}
