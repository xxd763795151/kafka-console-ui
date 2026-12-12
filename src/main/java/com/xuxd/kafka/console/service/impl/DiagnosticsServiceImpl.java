package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.vo.StreamsTopology;
import com.xuxd.kafka.console.config.KafkaConfig;
import com.xuxd.kafka.console.service.DiagnosticsService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import kafka.console.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.KafkaStorageException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.xuxd.kafka.console.utils.KafkaAdminResults.await;
import static com.xuxd.kafka.console.utils.KafkaAdminResults.reason;

@Service
public class DiagnosticsServiceImpl extends KafkaConsole implements DiagnosticsService {
    public DiagnosticsServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public Features features() {
        return withAdminClient(admin -> {
            var metadata = featureMetadata(admin);
            var finalized = metadata.finalizedFeatures();
            var supported = metadata.supportedFeatures();
            var names = new TreeSet<>(supported.keySet());
            names.addAll(finalized.keySet());
            var features = names.stream().map(name -> {
                var f = finalized.get(name);
                var s = supported.get(name);
                return new Feature(name, f == null ? null : f.minVersionLevel(), f == null ? null : f.maxVersionLevel(),
                        s == null ? null : s.minVersion(), s == null ? null : s.maxVersion());
            }).toList();
            return new Features(metadata.finalizedFeaturesEpoch().map(Object::toString).orElse(null), features);
        });
    }

    private FeatureMetadata featureMetadata(Admin admin) {
        return await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata());
    }

    @Override
    public Quorum quorum() {
        return withAdminClient(admin -> {
            var q = await(admin.describeMetadataQuorum(withTimeoutMs(new DescribeMetadataQuorumOptions())).quorumInfo());
            var replicas = Stream.concat(q.voters().stream().map(r -> replica(r, "Voter")),
                    q.observers().stream().map(r -> replica(r, "Observer"))).toList();
            return new Quorum(q.leaderId(), Long.toString(q.leaderEpoch()), Long.toString(q.highWatermark()), replicas);
        });
    }

    private static Replica replica(QuorumInfo.ReplicaState replica, String role) {
        return new Replica(replica.replicaId(), role, Long.toString(replica.logEndOffset()),
                replica.lastFetchTimestamp().stream().boxed().findFirst().orElse(null),
                replica.lastCaughtUpTimestamp().stream().boxed().findFirst().orElse(null));
    }

    @Override
    public List<LogDirectory> brokerLogDirs(int brokerId) {
        return withAdminClient(admin -> {
            var result = admin.describeLogDirs(List.of(brokerId), withTimeoutMs(new DescribeLogDirsOptions()));
            var dirs = await(result.descriptions().get(brokerId));
            return dirs.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(entry -> logDirectory(entry.getKey(), entry.getValue())).toList();
        });
    }

    private static LogDirectory logDirectory(String path, LogDirDescription dir) {
        if (dir.error() != null) {
            String error = dir.error() instanceof KafkaStorageException ? "目录离线" : reason(dir.error());
            return new LogDirectory(path, null, null, false, error, List.of());
        }
        var replicas = dir.replicaInfos().entrySet().stream()
                .map(entry -> logReplica(entry.getKey(), entry.getValue()))
                .sorted(Comparator.comparing(LogReplica::topic).thenComparingInt(LogReplica::partition))
                .toList();
        // Capacity describes the backing volume. Several paths may share it.
        return new LogDirectory(path, bytes(dir.totalBytes()), bytes(dir.usableBytes()), dir.isCordoned(), null, replicas);
    }

    private static String bytes(OptionalLong value) {
        return value.isPresent() ? Long.toString(value.getAsLong()) : null;
    }

    private static LogReplica logReplica(TopicPartition tp, ReplicaInfo info) {
        return new LogReplica(tp.topic(), tp.partition(), Long.toString(info.size()),
                info.offsetLag() == -1 ? null : Long.toString(info.offsetLag()), info.isFuture());
    }

    @Override
    public List<TieredPartition> tieredOffsets(String topic) {
        return withAdminClient(admin -> {
            var description = await(admin.describeTopics(List.of(topic), withTimeoutMs(new DescribeTopicsOptions()))
                    .topicNameValues().get(topic));
            var partitions = description.partitions().stream()
                    .sorted(Comparator.comparingInt(TopicPartitionInfo::partition)).toList();
            var online = partitions.stream().filter(p -> p.leader() != null && !p.leader().isEmpty())
                    .map(p -> new TopicPartition(topic, p.partition())).toList();

            // Submit both batches before waiting. A broker may support only one of the two offset specs.
            var uploaded = requestOffsets(admin, online, OffsetSpec.latestTiered());
            var pending = requestOffsets(admin, online, OffsetSpec.earliestPendingUpload());
            return partitions.stream().map(p -> {
                var tp = new TopicPartition(topic, p.partition());
                return new TieredPartition(p.partition(), uploaded.apply(tp), pending.apply(tp));
            }).toList();
        });
    }

    private Function<TopicPartition, TieredOffset> requestOffsets(Admin admin, List<TopicPartition> online, OffsetSpec spec) {
        var requests = new HashMap<TopicPartition, OffsetSpec>();
        online.forEach(tp -> requests.put(tp, spec));
        var noLeader = new TieredOffset(null, "分区无 Leader");
        if (requests.isEmpty()) {
            return tp -> noLeader;
        }
        ListOffsetsResult result;
        try {
            result = admin.listOffsets(requests, withTimeoutMs(new ListOffsetsOptions()));
        } catch (KafkaException ex) {
            var failed = offsetFailure(ex);
            return tp -> requests.containsKey(tp) ? failed : noLeader;
        }
        return tp -> {
            if (!requests.containsKey(tp)) {
                return noLeader;
            }
            try {
                long offset = await(result.partitionResult(tp)).offset();
                return new TieredOffset(offset < 0 ? null : Long.toString(offset), null);
            } catch (KafkaException ex) {
                return offsetFailure(ex);
            }
        };
    }

    private static TieredOffset offsetFailure(KafkaException ex) {
        if (Thread.currentThread().isInterrupted()) {
            throw ex;
        }
        if (ex instanceof UnsupportedVersionException) {
            return new TieredOffset(null, "Broker 不支持此位点查询");
        }
        if (ex instanceof TopicAuthorizationException) {
            return new TieredOffset(null, "缺少 Topic 的 DESCRIBE 权限");
        }
        return new TieredOffset(null, reason(ex));
    }

    private record Summary(int members, Node coordinator, String assignor) {}

    @Override
    public Groups groups(String id, Set<GroupState> states, GroupType type) {
        return withAdminClient(admin -> {
            var options = new ListGroupsOptions().inGroupStates(states);
            if (type != null) {
                options.withTypes(Set.of(type));
            }
            var result = admin.listGroups(withTimeoutMs(options));
            var listings = await(result.valid()).stream().filter(g -> id == null || id.isBlank() || id.equals(g.groupId()))
                    .sorted(Comparator.comparing(GroupListing::groupId)).toList();
            var warnings = new ArrayList<>(await(result.errors()).stream().map(KafkaAdminResults::reason).distinct().toList());
            var summaries = describeSummaries(admin, listings);
            var rows = new ArrayList<GroupRow>();
            for (var listing : listings) {
                var future = summaries.get(listing.groupId());
                Summary summary = null;
                String error = null;
                try {
                    if (future != null) {
                        summary = await(future);
                    }
                } catch (KafkaException ex) {
                    error = reason(ex);
                }
                rows.add(new GroupRow(listing.groupId(), groupType(listing).toString(), listing.groupState().orElse(GroupState.UNKNOWN).toString(),
                        summary == null ? null : summary.members(),
                        summary == null || summary.coordinator() == null ? null : summary.coordinator().toString(),
                        summary == null ? null : summary.assignor(), isConsumer(listing), error));
            }
            if (rows.isEmpty() && type != null) {
                checkGroupFeature(admin, type, warnings);
            }
            return new Groups(rows, warnings);
        });
    }

    private void checkGroupFeature(Admin admin, GroupType type, List<String> warnings) {
        String feature = switch (type) {
            case CONSUMER -> "group.version";
            case SHARE -> "share.version";
            case STREAMS -> "streams.version";
            default -> null;
        };
        if (feature == null) {
            return;
        }
        try {
            var metadata = featureMetadata(admin);
            var range = metadata.finalizedFeatures().get(feature);
            if (metadata.finalizedFeaturesEpoch().isEmpty()) {
                warnings.add("集群未报告 " + feature + " 的生效版本");
            } else if (range == null || range.maxVersionLevel() == 0) {
                warnings.add("集群未启用 " + feature);
            }
        } catch (KafkaException ex) {
            warnings.add("无法确认 " + feature + " 的生效版本：" + reason(ex));
        }
    }

    private static GroupType groupType(GroupListing listing) {
        return listing.type().orElse(GroupType.UNKNOWN);
    }

    private static boolean isConsumer(GroupListing listing) {
        return groupType(listing) == GroupType.CONSUMER ||
                ((groupType(listing) == GroupType.CLASSIC || listing.type().isEmpty())
                        && (listing.protocol().isEmpty() || listing.protocol().equals("consumer")));
    }

    private Map<String, KafkaFuture<Summary>> describeSummaries(Admin admin, List<GroupListing> listings) {
        var results = new HashMap<String, KafkaFuture<Summary>>();
        var consumers = listings.stream().filter(DiagnosticsServiceImpl::isConsumer).map(GroupListing::groupId).toList();
        if (!consumers.isEmpty()) {
            admin.describeConsumerGroups(consumers, withTimeoutMs(new DescribeConsumerGroupsOptions())).describedGroups()
                    .forEach((id, f) -> results.put(id, f.thenApply(g -> new Summary(g.members().size(), g.coordinator(), g.partitionAssignor()))));
        }
        var shares = groupIds(listings, GroupType.SHARE);
        if (!shares.isEmpty()) {
            admin.describeShareGroups(shares, withTimeoutMs(new DescribeShareGroupsOptions())).describedGroups()
                    .forEach((id, f) -> results.put(id, f.thenApply(g -> new Summary(g.members().size(), g.coordinator(), null))));
        }
        var streams = groupIds(listings, GroupType.STREAMS);
        if (!streams.isEmpty()) {
            admin.describeStreamsGroups(streams, withTimeoutMs(new DescribeStreamsGroupsOptions())).describedGroups()
                    .forEach((id, f) -> results.put(id, f.thenApply(g -> new Summary(g.members().size(), g.coordinator(), g.assignorName().orElse(null)))));
        }
        return results;
    }

    private static List<String> groupIds(List<GroupListing> listings, GroupType type) {
        return listings.stream().filter(g -> groupType(g) == type).map(GroupListing::groupId).toList();
    }

    @Override
    public StreamsTopology streamsTopology(String id) {
        return withAdminClient(admin -> {
            var options = new DescribeStreamsGroupsOptions().includeTopologyDescription(true);
            return StreamsTopology.from(await(admin.describeStreamsGroups(List.of(id), withTimeoutMs(options))
                    .describedGroups().get(id)));
        });
    }

    @Override
    public List<Member> members(String id, GroupType type) {
        return withAdminClient(admin -> {
            Stream<Member> members = switch (type) {
                case SHARE -> await(admin.describeShareGroups(List.of(id), withTimeoutMs(new DescribeShareGroupsOptions()))
                        .describedGroups().get(id)).members().stream().map(m ->
                        new Member(m.consumerId(), m.clientId(), m.host(), null, m.memberEpoch(),
                                partitions(m.assignment().topicPartitions()), null, null, null));
                case STREAMS -> await(admin.describeStreamsGroups(List.of(id), withTimeoutMs(new DescribeStreamsGroupsOptions()))
                        .describedGroups().get(id)).members().stream().map(m ->
                        new Member(m.memberId(), m.clientId(), m.clientHost(), m.instanceId().orElse(null), m.memberEpoch(),
                                null, null, tasks(m.assignment()), tasks(m.targetAssignment())));
                default -> await(admin.describeConsumerGroups(List.of(id), withTimeoutMs(new DescribeConsumerGroupsOptions()))
                        .describedGroups().get(id)).members().stream().map(m ->
                        new Member(m.consumerId(), m.clientId(), m.host(), m.groupInstanceId().orElse(null), m.memberEpoch().orElse(null),
                                partitions(m.assignment().topicPartitions()), m.targetAssignment().map(a -> partitions(a.topicPartitions())).orElse(null),
                                null, null));
            };
            return members.sorted(Comparator.comparing(Member::memberId)).toList();
        });
    }

    private static List<String> partitions(Set<TopicPartition> partitions) {
        return partitions.stream().sorted(Comparator.comparing(TopicPartition::topic).thenComparingInt(TopicPartition::partition))
                .map(p -> p.topic() + ":" + p.partition()).toList();
    }

    private static Tasks tasks(StreamsGroupMemberAssignment assignment) {
        return new Tasks(taskIds(assignment.activeTasks()), taskIds(assignment.standbyTasks()), taskIds(assignment.warmupTasks()));
    }

    private static List<String> taskIds(List<StreamsGroupMemberAssignment.TaskIds> tasks) {
        return tasks.stream().sorted(Comparator.comparing(StreamsGroupMemberAssignment.TaskIds::subtopologyId))
                .flatMap(t -> t.partitions().stream().sorted().map(p -> t.subtopologyId() + ":" + p)).toList();
    }

    @Override
    public List<ShareOffset> shareOffsets(String id) {
        return withAdminClient(admin -> await(admin.listShareGroupOffsets(Map.of(id, new ListShareGroupOffsetsSpec()),
                withTimeoutMs(new ListShareGroupOffsetsOptions())).partitionsToOffsetInfo(id)).entrySet().stream()
                .map(e -> new ShareOffset(e.getKey().topic(), e.getKey().partition(),
                        e.getValue() == null ? null : Long.toString(e.getValue().startOffset())))
                .sorted(Comparator.comparing(ShareOffset::topic).thenComparingInt(ShareOffset::partition)).toList());
    }
}
