package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.*;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;

@Service
public class DiagnosticsService extends KafkaConsole {
    public DiagnosticsService(KafkaConfig config) {
        super(config);
    }

    public record Feature(String name, Short finalizedMin, Short finalizedMax, Short supportedMin, Short supportedMax) {}
    public record Features(String epoch, List<Feature> features) {}
    public record Replica(int id, String role, String logEndOffset, Long lastFetch, Long lastCaughtUp) {}
    public record Quorum(int leaderId, String leaderEpoch, String highWatermark, List<Replica> replicas) {}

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

    public record GroupRow(String groupId, String type, String state, Integer members, String coordinator,
                           String partitionAssignor, boolean consumer, String error) {}
    public record Groups(List<GroupRow> list, List<String> warnings) {}
    private record Summary(int members, Node coordinator, String assignor) {}

    public Groups groups(String id, Set<GroupState> states, GroupType type) {
        return withAdminClient(admin -> {
            var options = new ListGroupsOptions().inGroupStates(states);
            if (type != null) {
                options.withTypes(Set.of(type));
            }
            var result = admin.listGroups(withTimeoutMs(options));
            var listings = await(result.valid()).stream().filter(g -> id == null || id.isBlank() || id.equals(g.groupId()))
                    .sorted(Comparator.comparing(GroupListing::groupId)).toList();
            var warnings = new ArrayList<>(await(result.errors()).stream().map(DiagnosticsService::reason).distinct().toList());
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
        var consumers = listings.stream().filter(DiagnosticsService::isConsumer).map(GroupListing::groupId).toList();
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

    public record Member(String memberId, String clientId, String host, String instanceId, Integer epoch,
                         List<String> partitions, List<String> targetPartitions, Tasks tasks, Tasks targetTasks) {}
    public record Tasks(List<String> active, List<String> standby, List<String> warmup) {}

    public StreamsTopology streamsTopology(String id) {
        return withAdminClient(admin -> {
            var options = new DescribeStreamsGroupsOptions().includeTopologyDescription(true);
            return StreamsTopology.from(await(admin.describeStreamsGroups(List.of(id), withTimeoutMs(options))
                    .describedGroups().get(id)));
        });
    }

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

    public record ShareOffset(String topic, int partition, String startOffset) {}
    public List<ShareOffset> shareOffsets(String id) {
        return withAdminClient(admin -> await(admin.listShareGroupOffsets(Map.of(id, new ListShareGroupOffsetsSpec()),
                withTimeoutMs(new ListShareGroupOffsetsOptions())).partitionsToOffsetInfo(id)).entrySet().stream()
                .map(e -> new ShareOffset(e.getKey().topic(), e.getKey().partition(),
                        e.getValue() == null ? null : Long.toString(e.getValue().startOffset())))
                .sorted(Comparator.comparing(ShareOffset::topic).thenComparingInt(ShareOffset::partition)).toList());
    }

    static <T> T await(KafkaFuture<T> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new KafkaException("Interrupted", ex);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof KafkaException kafka) {
                throw kafka;
            }
            throw new KafkaException(ex.getCause());
        }
    }

    public static String reason(Throwable error) {
        if (error instanceof AuthorizationException) {
            return "Kafka 拒绝授权";
        }
        if (error instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (error instanceof UnsupportedVersionException) {
            return "当前集群不支持此 API 或未启用对应特性";
        }
        if (error instanceof GroupIdNotFoundException) {
            return "组不存在或已删除";
        }
        if (error instanceof TimeoutException) {
            return "Kafka 请求超时";
        }
        return "Kafka 查询失败（" + error.getClass().getSimpleName() + "）";
    }
}
