package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.beans.vo.GroupOffsetResult;

import java.util.List;

public interface ConsumerOffsetService {
    record Deletion(String connectionId, String groupId, String type, List<GroupOffsetInput> partitions,
                    String confirmation) {}

    List<GroupOffsetResult> deleteOffsets(Deletion request);
}
