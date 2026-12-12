package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.dto.GroupOffsetInput;
import com.xuxd.kafka.console.beans.vo.GroupOffsetResult;

import java.util.List;

public interface ConsumerOffsetService {
    record Deletion(String connectionId, String groupId, String type, List<GroupOffsetInput> partitions,
                    String confirmation) {}

    List<GroupOffsetResult> deleteOffsets(Deletion request);
}
