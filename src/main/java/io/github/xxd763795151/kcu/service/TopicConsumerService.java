package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;

import java.util.List;
import java.util.Set;

public interface TopicConsumerService {
    record PartitionDetail(
            String topic,
            int partition,
            String groupId,
            long consumerOffset,
            String committedOffset,
            Long logEndOffset,
            Long lag,
            String consumerId,
            String clientId,
            String host,
            String error
    ) {}

    record GroupDetail(
            String groupId,
            List<PartitionDetail> data,
            Long lag,
            boolean lagComplete,
            Long partialLag,
            List<Integer> missingCommittedPartitions,
            List<Integer> missingEndOffsetPartitions,
            String memberWarning,
            String warning
    ) {}

    record Detail(
            String topic,
            boolean fromCache,
            int totalPartitions,
            int visibleGroups,
            int matchedGroups,
            List<GroupDetail> groups,
            List<Integer> missingEndOffsetPartitions,
            String warning
    ) {}

    ResponseData<Detail> getTopicConsumerDetail(String topic, boolean refresh);

    ResponseData<Set<String>> getSubscribedGroups(String topic);
}
