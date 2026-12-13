package com.xuxd.kafka.console.service.impl;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.xuxd.kafka.console.beans.vo.StreamsTopology;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import com.xuxd.kafka.console.filter.CredentialsContext;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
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
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.InvalidUpdateVersionException;
import org.apache.kafka.common.errors.KafkaStorageException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.xuxd.kafka.console.utils.KafkaAdminResults.await;
import static com.xuxd.kafka.console.utils.KafkaAdminResults.reason;

@Service
public class DiagnosticsServiceImpl extends KafkaConsole implements DiagnosticsService {
    private final ClusterRoleRelationService clusterRoles;
    private enum FeatureStep { VALIDATE, UPGRADE }
    private record PlanKey(String id, String username, String connectionId, String clusterId) {}
    private record PreparedUpgrade(List<FeatureTarget> targets, FeatureMetadata snapshot) {}
    private final Cache<PlanKey, PreparedUpgrade> upgradePlans = CacheBuilder.newBuilder()
            .maximumSize(512).expireAfterWrite(10, TimeUnit.MINUTES).build();
    private final Set<String> upgrading = ConcurrentHashMap.newKeySet();

    public DiagnosticsServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles) {
        super(config);
        this.clusterRoles = clusterRoles;
    }

    @Override
    public Features features() {
        return withAdminClient(admin -> features(featureMetadata(admin)));
    }

    private static Features features(FeatureMetadata metadata) {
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
    }

    private FeatureMetadata featureMetadata(Admin admin) {
        return await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata());
    }

    private void requireConnection(String connectionId) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        clusterRoles.requireClusterAccess(connection);
        if (connection == null || !connection.toString().equals(connectionId)) {
            throw new IllegalArgumentException("集群连接已变化，请刷新页面后重新核对");
        }
    }

    @Override
    public FeatureReport validateFeatures(FeatureValidationRequest request) {
        requireConnection(request.connectionId());
        if (request.targets() == null || request.targets().isEmpty()) {
            throw new IllegalArgumentException("请填写至少一项特性的目标级别");
        }
        return withAdminClient(admin -> {
            var before = featureMetadata(admin);
            var updates = featureUpdates(request.targets(), before);
            // Controller 根据同一批请求的目标级别校验依赖，不能拆成逐项请求。
            var results = updateBatch(admin, updates, FeatureStep.VALIDATE);
            var candidate = !hasErrors(results) && onlyUpgrades(updates) ? request : null;
            return readBackFeatures(admin, before, results, false, candidate);
        });
    }

    private static PlanKey planKey(String id, String connectionId, String clusterId) {
        var credentials = CredentialsContext.get();
        return new PlanKey(id, credentials == null ? null : credentials.getUsername(), connectionId, clusterId);
    }

    private String clusterId(Admin admin) {
        return await(admin.describeCluster(withTimeoutMs(new DescribeClusterOptions())).clusterId());
    }

    private FeatureUpgradePlan prepareUpgrade(Admin admin, FeatureValidationRequest request, FeatureMetadata snapshot) {
        String clusterId;
        try {
            clusterId = clusterId(admin);
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) throw ex;
            return new FeatureUpgradePlan(null, null, "无法核对 Kafka 集群 ID，仅可预检（" + reason(ex) + "）");
        }
        if (clusterId == null || clusterId.isBlank()) {
            return new FeatureUpgradePlan(null, null, "Kafka 未返回集群 ID，仅可预检");
        }
        String id = UUID.randomUUID().toString();
        upgradePlans.put(planKey(id, request.connectionId(), clusterId),
                new PreparedUpgrade(List.copyOf(request.targets()), snapshot));
        return new FeatureUpgradePlan(id, clusterId, null);
    }

    @Override
    public FeatureReport upgradeFeatures(FeatureUpgradeRequest request) {
        requireConnection(request.connectionId());
        var key = planKey(request.planId(), request.connectionId(), request.confirmation());
        // 只消费当前账号在此连接上预检通过的一次性方案，升级接口不接受新的目标级别。
        var plan = upgradePlans.asMap().remove(key);
        if (plan == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或预检结果已失效，请重新预检");
        }
        if (!upgrading.add(key.clusterId())) {
            throw new IllegalArgumentException("此集群正在升级特性级别，请稍后刷新核对");
        }
        try {
            return withAdminClient(admin -> {
                requireClusterId(admin, key.clusterId());
                var before = featureMetadata(admin);
                requireSameLevels(plan.snapshot(), before);
                var updates = featureUpdates(plan.targets(), before);
                if (!onlyUpgrades(updates)) {
                    throw new IllegalArgumentException("升级请求不能包含降级或停用");
                }
                var checked = updateBatch(admin, updates, FeatureStep.VALIDATE);
                if (hasErrors(checked)) {
                    return readBackFeatures(admin, before, checked, false, null);
                }
                // Kafka 没有按 Epoch 条件写入的参数，尽量缩短复核和提交之间的窗口。
                var latest = featureMetadata(admin);
                requireSameLevels(before, latest);
                var results = updateBatch(admin, updates, FeatureStep.UPGRADE);
                return readBackFeatures(admin, latest, results, true, null);
            });
        } finally {
            upgrading.remove(key.clusterId());
        }
    }

    private void requireClusterId(Admin admin, String expected) {
        if (expected == null || expected.isBlank() || !expected.equals(clusterId(admin))) {
            throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
        }
    }

    @Override
    public Features verifyFeatureUpgrade(String connectionId, String clusterId) {
        requireConnection(connectionId);
        return withAdminClient(admin -> {
            requireClusterId(admin, clusterId);
            return features(featureMetadata(admin));
        });
    }

    private static void requireSameLevels(FeatureMetadata expected, FeatureMetadata actual) {
        if (actual.finalizedFeaturesEpoch().orElse(-1L) < expected.finalizedFeaturesEpoch().orElseThrow()
                || !expected.finalizedFeatures().equals(actual.finalizedFeatures())) {
            throw new IllegalArgumentException("特性生效级别已变化或快照过旧，已阻止升级，请刷新后重新预检");
        }
    }

    private static boolean onlyUpgrades(Map<String, FeatureUpdate> updates) {
        return updates.values().stream().allMatch(u -> u.upgradeType() == FeatureUpdate.UpgradeType.UPGRADE);
    }

    private static boolean hasErrors(List<FeatureResult> results) {
        return results.stream().anyMatch(r -> r.error() != null);
    }

    private FeatureReport readBackFeatures(Admin admin, FeatureMetadata before, List<FeatureResult> results,
                                           boolean submitted, FeatureValidationRequest candidate) {
        FeatureMetadata after;
        try {
            after = featureMetadata(admin);
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) throw ex;
            return new FeatureReport(results, null, null, reason(ex), null, submitted);
        }
        if (after.finalizedFeaturesEpoch().isEmpty()) {
            return new FeatureReport(results, null, null, "回读时 Kafka 未报告特性 Epoch", null, submitted);
        }
        // 两次 describeFeatures 可能由不同 Broker 响应。Epoch 可随其他元数据推进，但不能用旧快照确认结果。
        if (after.finalizedFeaturesEpoch().get() < before.finalizedFeaturesEpoch().orElseThrow()) {
            return new FeatureReport(results, null, null, "回读的特性 Epoch 早于操作前，请等待元数据同步", null, submitted);
        }
        var original = before.finalizedFeatures();
        var current = after.finalizedFeatures();
        var changed = new TreeSet<>(original.keySet());
        changed.addAll(current.keySet());
        changed.removeIf(name -> Objects.equals(original.get(name), current.get(name)));
        var plan = candidate != null && changed.isEmpty() ? prepareUpgrade(admin, candidate, after) : null;
        return new FeatureReport(results, features(after), List.copyOf(changed), null, plan, submitted);
    }

    private static Map<String, FeatureUpdate> featureUpdates(List<FeatureTarget> targets, FeatureMetadata metadata) {
        if (metadata.finalizedFeaturesEpoch().isEmpty()) {
            throw new IllegalArgumentException("Kafka 未报告生效级别，无法判断升级或降级");
        }
        var supported = metadata.supportedFeatures();
        var finalized = metadata.finalizedFeatures();
        var updates = new LinkedHashMap<String, FeatureUpdate>();
        for (var target : targets) {
            if (target == null || target.name() == null || target.name().isBlank() || !supported.containsKey(target.name())) {
                throw new IllegalArgumentException("特性不存在或响应节点未报告支持范围，请刷新后重新选择");
            }
            var name = target.name();
            if (updates.containsKey(name)) {
                throw new IllegalArgumentException(name + " 不能重复提交");
            }
            var range = supported.get(name);
            var level = target.targetLevel();
            int to = level != null && level.matches("[0-9]{1,5}") ? Integer.parseInt(level) : -1;
            if (to < range.minVersion() || to > range.maxVersion()) {
                throw new IllegalArgumentException(name + " 目标级别须为 " + range.minVersion() + " 至 " + range.maxVersion() + " 之间的整数");
            }
            var current = finalized.get(name);
            if (!Objects.equals(target.finalizedMax(), current == null ? null : current.maxVersionLevel())) {
                throw new IllegalArgumentException(name + " 生效级别已变化，请刷新后重新核对");
            }
            // 有生效快照但未列出的特性在 Controller 中按 0 处理。
            short from = current == null ? 0 : current.maxVersionLevel();
            if (from == to) {
                throw new IllegalArgumentException(name + " 目标级别与当前相同");
            }
            updates.put(name, new FeatureUpdate((short) to, to > from
                    ? FeatureUpdate.UpgradeType.UPGRADE : FeatureUpdate.UpgradeType.SAFE_DOWNGRADE));
        }
        return updates;
    }

    private List<FeatureResult> updateBatch(Admin admin, Map<String, FeatureUpdate> updates, FeatureStep step) {
        boolean validateOnly = step != FeatureStep.UPGRADE;
        var options = withTimeoutMs(new UpdateFeaturesOptions().validateOnly(validateOnly));
        Map<String, KafkaFuture<Void>> futures;
        try {
            futures = admin.updateFeatures(updates, options).values();
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) throw ex;
            return updates.entrySet().stream().map(entry -> new FeatureResult(entry.getKey(),
                    entry.getValue().maxVersionLevel(), featureError(ex, validateOnly))).toList();
        }
        return updates.entrySet().stream().map(entry -> {
            var name = entry.getKey();
            var future = futures.get(name);
            String error = null;
            try {
                if (future == null) error = "Kafka 未返回操作结果";
                else await(future);
            } catch (KafkaException ex) {
                if (Thread.currentThread().isInterrupted()) throw ex;
                error = featureError(ex, validateOnly);
            }
            return new FeatureResult(name, entry.getValue().maxVersionLevel(), error);
        }).toList();
    }

    private static String featureError(KafkaException ex, boolean validateOnly) {
        if (ex instanceof InvalidUpdateVersionException) {
            return ex.getMessage() == null || ex.getMessage().isBlank() ? "Kafka 拒绝目标级别" : ex.getMessage();
        }
        if (ex instanceof ClusterAuthorizationException) {
            return (validateOnly ? "预检" : "升级") + "需要 Kafka 集群级 ALTER 权限";
        }
        return validateOnly ? reason(ex) : "升级结果未确认（" + reason(ex) + "），请先核对生效级别，勿重复提交";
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
