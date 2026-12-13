package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.vo.StreamsTopology;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;

import java.util.List;
import java.util.Set;

public interface DiagnosticsService {
    record Feature(String name, Short finalizedMin, Short finalizedMax, Short supportedMin, Short supportedMax) {}
    record Features(String epoch, List<Feature> features) {}
    record FeatureTarget(String name, Short finalizedMax, String targetLevel) {}
    record FeatureValidationRequest(String connectionId, List<FeatureTarget> targets) {}
    record FeatureResult(String name, short targetLevel, String error) {}
    record FeatureUpgradePlan(String id, String clusterId, String error) {}
    record FeatureUpgradeRequest(String connectionId, String planId, String confirmation) {}
    record FeatureReport(List<FeatureResult> results, Features readback, List<String> changed, String readbackError,
                         FeatureUpgradePlan upgrade, boolean submitted) {}
    record Replica(int id, String role, String logEndOffset, Long lastFetch, Long lastCaughtUp) {}
    record Quorum(int leaderId, String leaderEpoch, String highWatermark, List<Replica> replicas) {}
    record LogDirectory(String path, String totalBytes, String usableBytes, boolean cordoned,
                        String error, List<LogReplica> replicas) {}
    record LogReplica(String topic, int partition, String sizeBytes, String offsetLag, boolean future) {}
    record TieredOffset(String offset, String error) {}
    record TieredPartition(int partition, TieredOffset latestTiered, TieredOffset earliestPendingUpload) {}
    record GroupRow(String groupId, String type, String state, Integer members, String coordinator,
                    String partitionAssignor, boolean consumer, String error) {}
    record Groups(List<GroupRow> list, List<String> warnings) {}
    record Member(String memberId, String clientId, String host, String instanceId, Integer epoch,
                  List<String> partitions, List<String> targetPartitions, Tasks tasks, Tasks targetTasks) {}
    record Tasks(List<String> active, List<String> standby, List<String> warmup) {}
    record ShareOffset(String topic, int partition, String startOffset) {}

    Features features();

    FeatureReport validateFeatures(FeatureValidationRequest request);

    FeatureReport upgradeFeatures(FeatureUpgradeRequest request);

    Features verifyFeatureUpgrade(String connectionId, String clusterId);

    Quorum quorum();

    List<LogDirectory> brokerLogDirs(int brokerId);

    List<TieredPartition> tieredOffsets(String topic);

    Groups groups(String id, Set<GroupState> states, GroupType type);

    StreamsTopology streamsTopology(String id);

    List<Member> members(String id, GroupType type);

    List<ShareOffset> shareOffsets(String id);
}
