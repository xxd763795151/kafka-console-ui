package io.github.xxd763795151.kcu.service.impl;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.BrokerAdminService;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.*;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.reason;

@Service
public class BrokerAdminServiceImpl extends KafkaConsole implements BrokerAdminService {
    private static final int TOPIC_DESCRIBE_BATCH_SIZE = 200;
    private static final int MAX_SAMPLE_PARTITIONS = 50;

    private final ClusterRoleRelationService clusterRoles;

    private record PlanKey(String id, String username, String connectionId, String confirmation) {}

    private record PreparedUnregisterBroker(String clusterId, int brokerId, String host, Integer port, String rack,
                                            boolean fencedConfirmed, boolean riskConfirmationRequired,
                                            String replicaStatus, int affectedPartitionCount,
                                            int ongoingReassignmentCount, int singleReplicaPartitionCount,
                                            int soleCandidatePartitionCount) {}

    private final Cache<PlanKey, PreparedUnregisterBroker> plans = CacheBuilder.newBuilder()
            .maximumSize(512).expireAfterWrite(10, TimeUnit.MINUTES).build();
    private final Set<String> mutating = ConcurrentHashMap.newKeySet();

    public BrokerAdminServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles) {
        super(config);
        this.clusterRoles = clusterRoles;
    }

    @Override
    public UnregisterBrokerPlan previewUnregisterBroker(UnregisterBrokerPreviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请指定需要注销的 Broker ID");
        }
        requireConnection(request.connectionId());
        int brokerId = parseBrokerId(request.brokerId());

        return withAdminClient(admin -> {
            BrokerSnapshot snapshot = describeRegisteredBrokers(admin);
            RegisteredBroker target = validateTargetBroker(snapshot, brokerId, false);
            boolean fencedConfirmed = target != null && target.fenced();

            ReplicaCheck replicaCheck = inspectReplicas(admin, brokerId);
            boolean inQuorumVoters = isQuorumVoter(admin, brokerId);

            int onlineCount = (int) snapshot.brokers().stream().filter(b -> !b.fenced()).count();
            int fencedCount = snapshot.brokers().size() - onlineCount;

            var warnings = buildWarnings(brokerId, snapshot.fencedBrokersSupported(), fencedConfirmed,
                    inQuorumVoters, replicaCheck);
            boolean riskConfirmationRequired = !fencedConfirmed
                    || !"CLEAR".equals(replicaCheck.status())
                    || replicaCheck.affectedPartitionCount() > 0
                    || replicaCheck.ongoingReassignmentCount() > 0;

            String host = target == null ? null : target.host();
            Integer port = target == null ? null : target.port();
            String rack = target == null ? null : target.rack();

            String planId = UUID.randomUUID().toString();
            plans.put(planKey(planId, request.connectionId(), snapshot.clusterId()),
                    new PreparedUnregisterBroker(snapshot.clusterId(), brokerId, host, port, rack,
                            fencedConfirmed, riskConfirmationRequired, replicaCheck.status(),
                            replicaCheck.affectedPartitionCount(), replicaCheck.ongoingReassignmentCount(),
                            replicaCheck.singleReplicaPartitionCount(), replicaCheck.soleCandidatePartitionCount()));
            return new UnregisterBrokerPlan(planId, snapshot.clusterId(), brokerId, host, port, rack,
                    snapshot.fencedBrokersSupported(), fencedConfirmed, onlineCount, fencedCount,
                    inQuorumVoters, replicaCheck, riskConfirmationRequired, List.copyOf(warnings));
        });
    }

    @Override
    public UnregisterBrokerReport unregisterBroker(UnregisterBrokerRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请先核对目标 Broker 信息");
        }
        requireConnection(request.connectionId());
        var key = planKey(request.planId(), request.connectionId(), request.confirmation());
        var existing = plans.getIfPresent(key);
        if (existing == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (existing.riskConfirmationRequired() && !request.acknowledgeRisk()) {
            throw new IllegalArgumentException("目标 Broker 仍存在副本或未完整核对风险，请先勾选风险确认后再提交");
        }
        // 原子消费一次性方案，避免参数篡改或并发重复提交。
        var plan = plans.asMap().remove(key);
        if (plan == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (!mutating.add(plan.clusterId())) {
            throw new IllegalArgumentException("此集群正在执行 Broker 注销操作，请稍后刷新核对");
        }
        try {
            return withAdminClient(admin -> {
                BrokerSnapshot before = describeRegisteredBrokers(admin);
                if (!plan.clusterId().equals(before.clusterId())) {
                    throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
                }
                validateTargetBroker(before, plan.brokerId(), true);

                ReplicaCheck recheck = inspectReplicas(admin, plan.brokerId());
                verifyReplicaRiskUnchanged(plan, recheck, request.acknowledgeRisk());

                String error = null;
                boolean accepted = false;
                try {
                    var options = withTimeoutMs(new UnregisterBrokerOptions());
                    await(admin.unregisterBroker(plan.brokerId(), options).all());
                    accepted = true;
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    error = unregisterError(ex, plan.brokerId());
                }
                return readBackBrokers(admin, plan, accepted, error);
            });
        } finally {
            mutating.remove(plan.clusterId());
        }
    }

    @Override
    public BrokerSnapshot verifyBrokers(String connectionId, String clusterId) {
        requireConnection(connectionId);
        return withAdminClient(admin -> {
            BrokerSnapshot snapshot = describeRegisteredBrokers(admin);
            if (clusterId == null || clusterId.isBlank() || !clusterId.equals(snapshot.clusterId())) {
                throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
            }
            return snapshot;
        });
    }

    private void requireConnection(String connectionId) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        clusterRoles.requireClusterAccess(connection);
        if (connection == null || !connection.toString().equals(connectionId)) {
            throw new IllegalArgumentException("集群连接已变化，请刷新页面后重新核对");
        }
    }

    private static PlanKey planKey(String id, String connectionId, String clusterId) {
        var credentials = CredentialsContext.get();
        return new PlanKey(id, credentials == null ? null : credentials.getUsername(), connectionId, clusterId);
    }

    private BrokerSnapshot describeRegisteredBrokers(Admin admin) {
        try {
            return fetchBrokers(admin, true);
        } catch (UnsupportedVersionException ex) {
            return fetchBrokers(admin, false);
        }
    }

    private BrokerSnapshot fetchBrokers(Admin admin, boolean includeFenced) {
        var options = withTimeoutMs(new DescribeClusterOptions());
        if (includeFenced) {
            options.includeFencedBrokers(true);
        }
        try {
            var result = admin.describeCluster(options);
            Collection<Node> nodes = await(result.nodes());
            String clusterId = await(result.clusterId());
            if (clusterId == null || clusterId.isBlank()) {
                throw new IllegalArgumentException("Kafka 未返回集群 ID，无法核对目标集群");
            }
            Node controller = await(result.controller());
            int controllerId = controller == null ? -1 : controller.id();
            List<RegisteredBroker> brokers = (nodes == null ? List.<Node>of() : nodes).stream()
                    .map(n -> new RegisteredBroker(n.id(), n.host(), n.port(), n.rack(),
                            n.isFenced(), n.id() == controllerId))
                    .sorted(Comparator.comparingInt(RegisteredBroker::id))
                    .toList();
            return new BrokerSnapshot(clusterId, includeFenced, brokers);
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("读取集群 Broker 列表需要 Kafka 集群级 DESCRIBE 权限");
        }
    }

    private static RegisteredBroker validateTargetBroker(BrokerSnapshot snapshot, int brokerId, boolean recheck) {
        RegisteredBroker target = snapshot.brokers().stream()
                .filter(b -> b.id() == brokerId)
                .findFirst()
                .orElse(null);
        if (snapshot.fencedBrokersSupported()) {
            if (target == null) {
                throw new IllegalArgumentException(recheck
                        ? "Broker " + brokerId + " 已不在集群注册列表中，无需重复注销"
                        : "Broker " + brokerId + " 未在当前集群注册，可能已注销或 ID 不存在");
            }
            if (!target.fenced()) {
                throw new IllegalArgumentException(recheck
                        ? "Broker " + brokerId + " 当前已恢复在线（非隔离状态），已阻止注销"
                        : "Broker " + brokerId + " 当前处于在线状态，不能直接注销；请先迁出副本并停止该 Broker，待其进入已隔离（离线）状态后再注销");
            }
            return target;
        }
        if (target != null) {
            throw new IllegalArgumentException(recheck
                    ? "Broker " + brokerId + " 当前已恢复在线，已阻止注销"
                    : "Broker " + brokerId + " 当前处于在线状态，不能直接注销；请先迁出副本并停止该 Broker 后再注销");
        }
        return null;
    }

    private ReplicaCheck inspectReplicas(Admin admin, int brokerId) {
        var reassigningMap = new LinkedHashMap<TopicPartition, PartitionReassignment>();
        boolean reassignmentCheckFailed = false;
        String reassignmentError = null;
        try {
            Map<TopicPartition, PartitionReassignment> all = await(
                    admin.listPartitionReassignments(withTimeoutMs(new ListPartitionReassignmentsOptions())).reassignments());
            if (all != null) {
                for (var entry : all.entrySet()) {
                    var value = entry.getValue();
                    if (value == null) {
                        continue;
                    }
                    if (containsId(value.replicas(), brokerId)
                            || containsId(value.addingReplicas(), brokerId)
                            || containsId(value.removingReplicas(), brokerId)) {
                        reassigningMap.put(entry.getKey(), value);
                    }
                }
            }
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            reassignmentCheckFailed = true;
            reassignmentError = ex instanceof ClusterAuthorizationException
                    ? "缺少集群级 DESCRIBE 权限" : reason(ex);
        }

        List<String> topicNames;
        try {
            Set<String> names = await(admin.listTopics(withTimeoutMs(new ListTopicsOptions().listInternal(true))).names());
            topicNames = names == null ? List.of() : names.stream().sorted().toList();
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            String note = "无法列举 Topic（" + reason(ex) + "），未能确认该 Broker 是否仍承载分区副本";
            if (reassignmentCheckFailed) {
                note += "；且未能核查进行中的副本重分配（" + reassignmentError + "）";
            }
            return buildFallbackReplicaCheck(reassigningMap, brokerId, note);
        }

        int inspectedTopics = 0;
        int failedTopics = 0;
        var affectedTopics = new LinkedHashSet<String>();
        var seenPartitions = new HashSet<TopicPartition>();
        int affectedPartitions = 0;
        int isrPartitions = 0;
        int elrPartitions = 0;
        int leaderPartitions = 0;
        int singleReplicaPartitions = 0;
        int soleCandidatePartitions = 0;
        int ongoingReassignments = 0;
        var samples = new ArrayList<AffectedPartition>();

        for (int start = 0; start < topicNames.size(); start += TOPIC_DESCRIBE_BATCH_SIZE) {
            List<String> batch = topicNames.subList(start, Math.min(start + TOPIC_DESCRIBE_BATCH_SIZE, topicNames.size()));
            Map<String, org.apache.kafka.common.KafkaFuture<TopicDescription>> futures =
                    admin.describeTopics(batch, withTimeoutMs(new DescribeTopicsOptions())).topicNameValues();
            for (String topic : batch) {
                var future = futures == null ? null : futures.get(topic);
                if (future == null) {
                    failedTopics++;
                    continue;
                }
                TopicDescription desc;
                try {
                    desc = await(future);
                } catch (UnknownTopicOrPartitionException ex) {
                    continue;
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    failedTopics++;
                    continue;
                }
                inspectedTopics++;
                List<TopicPartitionInfo> partitions = desc.partitions() == null ? List.of()
                        : desc.partitions().stream().sorted(Comparator.comparingInt(TopicPartitionInfo::partition)).toList();
                for (TopicPartitionInfo p : partitions) {
                    List<Integer> replicas = p.replicas() == null ? List.of()
                            : p.replicas().stream().map(Node::id).toList();
                    boolean inReplicas = replicas.contains(brokerId);
                    boolean inIsr = p.isr() != null && p.isr().stream().anyMatch(n -> n.id() == brokerId);
                    boolean inElr = p.elr() != null && p.elr().stream().anyMatch(n -> n.id() == brokerId);
                    boolean leader = p.leader() != null && p.leader().id() == brokerId;
                    var tp = new TopicPartition(desc.name(), p.partition());
                    boolean reassigning = reassigningMap.containsKey(tp);
                    if (!inReplicas && !inIsr && !inElr && !leader && !reassigning) {
                        continue;
                    }
                    seenPartitions.add(tp);
                    affectedTopics.add(desc.name());
                    affectedPartitions++;
                    if (inIsr) {
                        isrPartitions++;
                    }
                    if (inElr) {
                        elrPartitions++;
                    }
                    if (leader) {
                        leaderPartitions++;
                    }
                    boolean singleReplica = inReplicas && replicas.size() == 1;
                    if (singleReplica) {
                        singleReplicaPartitions++;
                    }
                    boolean soleCandidate = isSoleCandidate(p, brokerId, inIsr, inElr);
                    if (soleCandidate) {
                        soleCandidatePartitions++;
                    }
                    if (reassigning) {
                        ongoingReassignments++;
                    }
                    if (samples.size() < MAX_SAMPLE_PARTITIONS) {
                        samples.add(new AffectedPartition(desc.name(), p.partition(), desc.isInternal(),
                                inIsr, inElr, leader, singleReplica, soleCandidate, reassigning, replicas));
                    }
                }
            }
        }

        // 若存在因 Topic ACL 不可见但仍在重分配中的分区，一并计入风险样本。
        for (var entry : reassigningMap.entrySet()) {
            TopicPartition tp = entry.getKey();
            if (seenPartitions.contains(tp)) {
                continue;
            }
            PartitionReassignment r = entry.getValue();
            List<Integer> replicas = r.replicas() == null ? List.of() : List.copyOf(r.replicas());
            affectedTopics.add(tp.topic());
            affectedPartitions++;
            ongoingReassignments++;
            if (samples.size() < MAX_SAMPLE_PARTITIONS) {
                samples.add(new AffectedPartition(tp.topic(), tp.partition(), false,
                        false, false, false, false, false, true, replicas));
            }
        }

        String status;
        if (affectedPartitions > 0 || ongoingReassignments > 0) {
            status = "HAS_REPLICAS";
        } else if (failedTopics > 0 || reassignmentCheckFailed) {
            status = "PARTIAL";
        } else {
            status = "CLEAR";
        }

        var notes = new ArrayList<String>();
        if (failedTopics > 0) {
            notes.add("有 " + failedTopics + " 个 Topic 无法读取分区详情");
        }
        if (reassignmentCheckFailed) {
            notes.add("未能核查进行中的副本重分配（" + reassignmentError + "）");
        }
        String note = notes.isEmpty() ? null : String.join("；", notes);
        return new ReplicaCheck(status, topicNames.size(), inspectedTopics, failedTopics,
                affectedTopics.size(), affectedPartitions, isrPartitions, elrPartitions, leaderPartitions,
                singleReplicaPartitions, soleCandidatePartitions, ongoingReassignments,
                List.copyOf(samples), affectedPartitions > samples.size(), note);
    }

    private static ReplicaCheck buildFallbackReplicaCheck(Map<TopicPartition, PartitionReassignment> reassigningMap,
                                                          int brokerId, String note) {
        var topics = new LinkedHashSet<String>();
        var samples = new ArrayList<AffectedPartition>();
        for (var entry : reassigningMap.entrySet()) {
            TopicPartition tp = entry.getKey();
            PartitionReassignment r = entry.getValue();
            List<Integer> replicas = r.replicas() == null ? List.of() : List.copyOf(r.replicas());
            topics.add(tp.topic());
            if (samples.size() < MAX_SAMPLE_PARTITIONS) {
                samples.add(new AffectedPartition(tp.topic(), tp.partition(), false,
                        false, false, false, false, false, true, replicas));
            }
        }
        int count = reassigningMap.size();
        return new ReplicaCheck("FAILED", 0, 0, 0, topics.size(), count,
                0, 0, 0, 0, 0, count, List.copyOf(samples), count > samples.size(), note);
    }

    private static boolean containsId(List<Integer> ids, int brokerId) {
        return ids != null && ids.contains(brokerId);
    }

    private static boolean isSoleCandidate(TopicPartitionInfo p, int brokerId, boolean inIsr, boolean inElr) {
        if (!inIsr && !inElr) {
            return false;
        }
        boolean otherInIsr = p.isr() != null && p.isr().stream().anyMatch(n -> n.id() != brokerId);
        boolean otherInElr = p.elr() != null && p.elr().stream().anyMatch(n -> n.id() != brokerId);
        return !otherInIsr && !otherInElr;
    }

    private boolean isQuorumVoter(Admin admin, int brokerId) {
        try {
            QuorumInfo quorum = await(admin.describeMetadataQuorum(withTimeoutMs(new DescribeMetadataQuorumOptions())).quorumInfo());
            return quorum != null && quorum.voters() != null
                    && quorum.voters().stream().anyMatch(v -> v.replicaId() == brokerId);
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return false;
        }
    }

    private static List<String> buildWarnings(int brokerId, boolean fencedBrokersSupported, boolean fencedConfirmed,
                                              boolean inQuorumVoters, ReplicaCheck check) {
        var warnings = new ArrayList<String>();
        if (!fencedBrokersSupported || !fencedConfirmed) {
            warnings.add("当前集群不支持查询已隔离 Broker 列表（需支持 DescribeCluster v2），无法在提交前核实 Broker "
                    + brokerId + " 是否仍处于注册状态；若未注册，Kafka 将拒绝注销");
        }
        if (check.affectedPartitionCount() > 0) {
            warnings.add("目标 Broker 仍出现在 " + check.affectedTopicCount() + " 个 Topic 的 "
                    + check.affectedPartitionCount() + " 个分区副本分配中。unregisterBroker 不会修改分区副本分配，建议先通过副本重分配将全部分区迁出后再注销");
        }
        if (check.isrPartitionCount() > 0 || check.elrPartitionCount() > 0) {
            warnings.add("目标 Broker 当前仍在 " + check.isrPartitionCount() + " 个分区的 ISR 和 "
                    + check.elrPartitionCount() + " 个分区的 ELR 中；注销会将其移出 ISR，但不会自动迁出副本或清理 ELR 候选记录");
        }
        if (check.singleReplicaPartitionCount() > 0 || check.soleCandidatePartitionCount() > 0) {
            warnings.add("其中包含 " + check.singleReplicaPartitionCount() + " 个单副本分区、"
                    + check.soleCandidatePartitionCount() + " 个仅存 ISR/ELR 候选的分区；强行注销可能导致相关分区长期缺副本或无可用干净 Leader");
        }
        if (check.ongoingReassignmentCount() > 0) {
            warnings.add("当前有 " + check.ongoingReassignmentCount()
                    + " 个分区正在进行涉及该 Broker 的副本重分配，建议等待完成或取消重分配后再注销");
        }
        if ("FAILED".equals(check.status()) || "PARTIAL".equals(check.status())) {
            warnings.add(check.note() != null ? check.note() : "未能完整核查全部 Topic 的副本分布，请人工确认无残留副本后再继续");
        } else if (check.note() != null) {
            warnings.add(check.note());
        }
        if (inQuorumVoters) {
            warnings.add("节点 " + brokerId + " 同时在 KRaft 仲裁 Voter 列表中。注销 Broker 不会将其移出仲裁 Voter，也不会注销 Controller；如该节点整体退役，请另行移除 Voter 并注销 Controller");
        }
        return warnings;
    }

    private static void verifyReplicaRiskUnchanged(PreparedUnregisterBroker plan, ReplicaCheck recheck,
                                                   boolean acknowledgeRisk) {
        boolean hasRiskNow = !"CLEAR".equals(recheck.status())
                || recheck.affectedPartitionCount() > 0
                || recheck.ongoingReassignmentCount() > 0;
        if (!acknowledgeRisk && hasRiskNow) {
            throw new IllegalArgumentException("提交前复核发现该 Broker 存在未迁出副本、重分配任务或核查不完整，已阻止注销，请重新核对");
        }
        if (acknowledgeRisk) {
            boolean worsened = recheck.affectedPartitionCount() > plan.affectedPartitionCount()
                    || recheck.ongoingReassignmentCount() > plan.ongoingReassignmentCount()
                    || recheck.singleReplicaPartitionCount() > plan.singleReplicaPartitionCount()
                    || recheck.soleCandidatePartitionCount() > plan.soleCandidatePartitionCount()
                    || (!"FAILED".equals(plan.replicaStatus()) && "FAILED".equals(recheck.status()));
            if (worsened) {
                throw new IllegalArgumentException("提交前复核发现该 Broker 的副本或重分配风险已扩大，已阻止注销，请重新核对");
            }
        }
    }

    private UnregisterBrokerReport readBackBrokers(Admin admin, PreparedUnregisterBroker plan,
                                                   boolean accepted, String error) {
        BrokerSnapshot after;
        try {
            after = describeRegisteredBrokers(admin);
        } catch (IllegalArgumentException ex) {
            return new UnregisterBrokerReport(plan.brokerId(), plan.host(), plan.port(), plan.rack(),
                    accepted, error, null, false, false, ex.getMessage());
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return new UnregisterBrokerReport(plan.brokerId(), plan.host(), plan.port(), plan.rack(),
                    accepted, error, null, false, false, reason(ex));
        }
        RegisteredBroker match = after.brokers().stream()
                .filter(b -> b.id() == plan.brokerId())
                .findFirst().orElse(null);
        boolean brokerUnregistered = after.fencedBrokersSupported() && match == null;
        boolean targetOnline = match != null && !match.fenced();
        return new UnregisterBrokerReport(plan.brokerId(), plan.host(), plan.port(), plan.rack(),
                accepted, error, after, brokerUnregistered, targetOnline, null);
    }

    private static int parseBrokerId(String value) {
        if (value == null || !(value.equals("0") || value.matches("[1-9][0-9]{0,9}"))) {
            throw new IllegalArgumentException("Broker ID 须为非负整数");
        }
        long parsed = Long.parseLong(value);
        if (parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Broker ID 超出整数范围");
        }
        return (int) parsed;
    }

    private static String unregisterError(KafkaException ex, int brokerId) {
        if (ex instanceof ClusterAuthorizationException) {
            return "注销退役 Broker 需要 Kafka 集群级 ALTER 权限";
        }
        if (ex instanceof BrokerIdNotRegisteredException) {
            return "Broker " + brokerId + " 未在当前集群注册，可能已被注销";
        }
        if (ex instanceof UnsupportedVersionException) {
            return "当前集群不支持退役 Broker 注销 API（unregisterBroker）";
        }
        if (ex instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (ex instanceof InvalidRequestException) {
            return ex.getMessage() == null || ex.getMessage().isBlank()
                    ? "Kafka 拒绝该注销请求，请核对目标 Broker ID"
                    : "Kafka 拒绝该注销请求：" + ex.getMessage();
        }
        if (ex instanceof NotControllerException || ex instanceof NotLeaderOrFollowerException) {
            return "Controller Leader 正在切换或未就绪，请先核对集群 Broker 列表后再决定是否重试";
        }
        if (ex instanceof TimeoutException) {
            return "注销 Broker 请求超时（变更可能仍在提交），请先核对集群 Broker 列表，勿重复提交";
        }
        return "注销 Broker 结果未确认（" + reason(ex) + "），请先核对集群 Broker 列表，勿重复提交";
    }
}
