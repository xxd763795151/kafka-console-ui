package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.vo.StreamsTopology;
import org.apache.kafka.clients.admin.QuorumInfo;
import org.apache.kafka.clients.admin.RaftVoterEndpoint;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.Uuid;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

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
    record Replica(int id, String role, String directoryId, List<String> endpoints,
                   String logEndOffset, Long lastFetch, Long lastCaughtUp) {}
    record Quorum(int leaderId, String leaderEpoch, String highWatermark, List<Replica> replicas) {
        public static Quorum from(QuorumInfo info) {
            var nodes = info.nodes() == null ? java.util.Map.<Integer, QuorumInfo.Node>of() : info.nodes();
            var voters = info.voters().stream()
                    .sorted(Comparator.comparingInt(QuorumInfo.ReplicaState::replicaId))
                    .map(r -> replica(r, "Voter", nodes.get(r.replicaId())));
            var observers = info.observers().stream()
                    .sorted(Comparator.comparingInt(QuorumInfo.ReplicaState::replicaId)
                            .thenComparing(r -> directoryId(r.replicaDirectoryId()), Comparator.nullsLast(String::compareTo)))
                    .map(r -> replica(r, "Observer", null));
            var replicas = Stream.concat(voters, observers).toList();
            return new Quorum(info.leaderId(), Long.toString(info.leaderEpoch()), Long.toString(info.highWatermark()), replicas);
        }

        private static Replica replica(QuorumInfo.ReplicaState state, String role, QuorumInfo.Node node) {
            List<String> endpoints = node == null ? List.of() : node.endpoints().stream()
                    .map(RaftVoterEndpoint::toString).sorted().toList();
            return new Replica(state.replicaId(), role, directoryId(state.replicaDirectoryId()), endpoints,
                    Long.toString(state.logEndOffset()),
                    state.lastFetchTimestamp().stream().boxed().findFirst().orElse(null),
                    state.lastCaughtUpTimestamp().stream().boxed().findFirst().orElse(null));
        }

        private static String directoryId(Uuid id) {
            return id == null || Uuid.ZERO_UUID.equals(id) ? null : id.toString();
        }
    }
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
