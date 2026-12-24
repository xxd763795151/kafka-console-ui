package io.github.xxd763795151.kcu.service.impl;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.net.InetAddresses;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.DiagnosticsService;
import io.github.xxd763795151.kcu.service.QuorumVoterService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.errors.*;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.reason;

@Service
public class QuorumVoterServiceImpl extends KafkaConsole implements QuorumVoterService {
    private static final String KRAFT_VERSION = "kraft.version";
    private static final Pattern LISTENER = Pattern.compile("[A-Z0-9._-]+");
    private static final int MAX_ENDPOINTS = 32;

    private final ClusterRoleRelationService clusterRoles;

    private record PlanKey(String id, String username, String connectionId, String confirmation) {}

    private record PreparedAddVoter(int voterId, Uuid directoryId, Set<RaftVoterEndpoint> endpoints,
                                    List<String> formattedEndpoints) {}

    private record PreparedRemoveVoter(String clusterId, int voterId, Uuid directoryId) {}

    private final Cache<PlanKey, PreparedAddVoter> addPlans = CacheBuilder.newBuilder()
            .maximumSize(512).expireAfterWrite(10, TimeUnit.MINUTES).build();
    private final Cache<PlanKey, PreparedRemoveVoter> removePlans = CacheBuilder.newBuilder()
            .maximumSize(512).expireAfterWrite(10, TimeUnit.MINUTES).build();
    private final Set<String> mutating = ConcurrentHashMap.newKeySet();

    public QuorumVoterServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles) {
        super(config);
        this.clusterRoles = clusterRoles;
    }

    @Override
    public AddVoterPlan previewAddVoter(AddVoterPreviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请填写目标 Controller 信息");
        }
        requireConnection(request.connectionId());
        int voterId = parseVoterId(request.voterId());
        Uuid directoryId = parseDirectoryId(request.directoryId());
        Set<RaftVoterEndpoint> endpoints = parseEndpoints(request.endpoints());
        List<String> formattedEndpoints = endpoints.stream().map(RaftVoterEndpoint::toString).sorted().toList();

        return withAdminClient(admin -> {
            String clusterId = requireValidClusterId(admin);
            int kraftVersion = requireKraftVersion(admin);
            QuorumInfo quorum = describeQuorum(admin);
            validateAgainstQuorum(quorum, voterId, directoryId, endpoints);

            var warnings = new ArrayList<String>();
            var observer = inspectObserver(quorum, voterId, directoryId, warnings);
            checkLeaderListeners(quorum, endpoints, warnings);
            int afterCount = quorum.voters().size() + 1;
            if (afterCount % 2 == 0) {
                warnings.add("加入后 Voter 数量将变为偶数（" + afterCount + " 个），容错能力与 " + (afterCount - 1)
                        + " 个相同；建议后续继续扩至奇数个（如 3 或 5 个）");
            }

            List<Integer> currentVoterIds = quorum.voters().stream()
                    .map(QuorumInfo.ReplicaState::replicaId).sorted().toList();
            String planId = UUID.randomUUID().toString();
            addPlans.put(planKey(planId, request.connectionId(), clusterId),
                    new PreparedAddVoter(voterId, directoryId, Collections.unmodifiableSet(endpoints), formattedEndpoints));
            return new AddVoterPlan(planId, clusterId, kraftVersion, voterId, directoryId.toString(),
                    formattedEndpoints, currentVoterIds, currentVoterIds.size(), observer, List.copyOf(warnings));
        });
    }

    @Override
    public AddVoterReport addVoter(AddVoterRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请先核对目标 Voter 信息");
        }
        requireConnection(request.connectionId());
        var key = planKey(request.planId(), request.connectionId(), request.confirmation());
        // 只消费当前账号在此连接上预检通过的一次性方案，避免参数被篡改或重复提交。
        var plan = addPlans.asMap().remove(key);
        if (plan == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (!mutating.add(key.confirmation())) {
            throw new IllegalArgumentException("此集群正在变更仲裁成员，请稍后刷新核对");
        }
        try {
            return withAdminClient(admin -> {
                requireClusterId(admin, key.confirmation());
                requireKraftVersion(admin);
                QuorumInfo before = describeQuorum(admin);
                validateAgainstQuorum(before, plan.voterId(), plan.directoryId(), plan.endpoints());

                String error = null;
                boolean accepted = false;
                try {
                    var options = withTimeoutMs(new AddRaftVoterOptions().setClusterId(Optional.of(key.confirmation())));
                    await(admin.addRaftVoter(plan.voterId(), plan.directoryId(), plan.endpoints(), options).all());
                    accepted = true;
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    error = addVoterError(ex, plan.voterId());
                }
                return readBackQuorum(admin, before, plan, accepted, error);
            });
        } finally {
            mutating.remove(key.confirmation());
        }
    }

    @Override
    public RemoveVoterPlan previewRemoveVoter(RemoveVoterPreviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请选择需要移除的 Voter");
        }
        requireConnection(request.connectionId());
        int voterId = parseVoterId(request.voterId());
        Uuid directoryId = parseDirectoryId(request.directoryId());

        return withAdminClient(admin -> {
            String clusterId = requireValidClusterId(admin);
            int kraftVersion = requireKraftVersion(admin);
            QuorumInfo quorum = describeQuorum(admin);
            validateRemovalAgainstQuorum(quorum, voterId, directoryId);

            boolean targetIsLeader = quorum.leaderId() == voterId;
            List<Integer> currentVoterIds = quorum.voters().stream()
                    .map(QuorumInfo.ReplicaState::replicaId).sorted().toList();
            List<Integer> remainingVoterIds = currentVoterIds.stream()
                    .filter(id -> id != voterId).toList();
            int currentCount = currentVoterIds.size();
            int remainingCount = remainingVoterIds.size();
            int currentTolerance = (currentCount - 1) / 2;
            int remainingTolerance = (remainingCount - 1) / 2;

            var warnings = buildRemoveWarnings(quorum, voterId, targetIsLeader, remainingCount, currentTolerance, remainingTolerance);
            var nodes = quorum.nodes() == null ? Map.<Integer, QuorumInfo.Node>of() : quorum.nodes();
            var targetNode = nodes.get(voterId);
            List<String> endpoints = targetNode == null || targetNode.endpoints() == null ? List.of()
                    : targetNode.endpoints().stream().map(RaftVoterEndpoint::toString).sorted().toList();

            String planId = UUID.randomUUID().toString();
            removePlans.put(planKey(planId, request.connectionId(), directoryId.toString()),
                    new PreparedRemoveVoter(clusterId, voterId, directoryId));
            return new RemoveVoterPlan(planId, clusterId, kraftVersion, voterId, directoryId.toString(),
                    endpoints, targetIsLeader, currentVoterIds, remainingVoterIds, currentCount,
                    remainingCount, currentTolerance, remainingTolerance, List.copyOf(warnings));
        });
    }

    @Override
    public RemoveVoterReport removeVoter(RemoveVoterRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请先核对目标 Voter 信息");
        }
        requireConnection(request.connectionId());
        var key = planKey(request.planId(), request.connectionId(), request.confirmation());
        // 只消费当前账号在此连接上核对通过的一次性方案，且确认值须匹配目标目录 ID。
        var plan = removePlans.asMap().remove(key);
        if (plan == null) {
            throw new IllegalArgumentException("目标目录 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (!mutating.add(plan.clusterId())) {
            throw new IllegalArgumentException("此集群正在变更仲裁成员，请稍后刷新核对");
        }
        try {
            return withAdminClient(admin -> {
                requireClusterId(admin, plan.clusterId());
                requireKraftVersion(admin);
                QuorumInfo before = describeQuorum(admin);
                validateRemovalAgainstQuorum(before, plan.voterId(), plan.directoryId());

                String error = null;
                boolean accepted = false;
                try {
                    var options = withTimeoutMs(new RemoveRaftVoterOptions().setClusterId(Optional.of(plan.clusterId())));
                    await(admin.removeRaftVoter(plan.voterId(), plan.directoryId(), options).all());
                    accepted = true;
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    error = removeVoterError(ex, plan.voterId());
                }
                return readBackAfterRemoval(admin, before, plan, accepted, error);
            });
        } finally {
            mutating.remove(plan.clusterId());
        }
    }

    @Override
    public DiagnosticsService.Quorum verifyQuorum(String connectionId, String clusterId) {
        requireConnection(connectionId);
        return withAdminClient(admin -> {
            requireClusterId(admin, clusterId);
            return DiagnosticsService.Quorum.from(describeQuorum(admin));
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

    private String clusterId(Admin admin) {
        try {
            return await(admin.describeCluster(withTimeoutMs(new DescribeClusterOptions())).clusterId());
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("读取集群 ID 需要 Kafka 集群级 DESCRIBE 权限");
        }
    }

    private String requireValidClusterId(Admin admin) {
        String id = clusterId(admin);
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Kafka 未返回集群 ID，无法核对目标集群");
        }
        return id;
    }

    private void requireClusterId(Admin admin, String expected) {
        if (expected == null || expected.isBlank() || !expected.equals(clusterId(admin))) {
            throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
        }
    }

    private int requireKraftVersion(Admin admin) {
        var metadata = await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata());
        if (metadata.finalizedFeaturesEpoch().isEmpty()) {
            throw new IllegalArgumentException("集群未报告 kraft.version 的生效级别，无法确认动态仲裁是否启用");
        }
        var kraft = metadata.finalizedFeatures().get(KRAFT_VERSION);
        int level = kraft == null ? 0 : kraft.maxVersionLevel();
        if (level < 1) {
            throw new IllegalArgumentException("动态仲裁需要 kraft.version ≥ 1，当前生效级别为 " + level + "（静态仲裁不支持在线变更 Voter）");
        }
        return level;
    }

    private QuorumInfo describeQuorum(Admin admin) {
        try {
            return await(admin.describeMetadataQuorum(withTimeoutMs(new DescribeMetadataQuorumOptions())).quorumInfo());
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("查询仲裁信息需要 Kafka 集群级 DESCRIBE 权限");
        }
    }

    private static void validateAgainstQuorum(QuorumInfo quorum, int voterId, Uuid directoryId,
                                              Set<RaftVoterEndpoint> endpoints) {
        if (quorum.leaderId() < 0) {
            throw new IllegalArgumentException("当前仲裁无 Leader，无法增加 Voter");
        }
        for (var voter : quorum.voters()) {
            if (voter.replicaId() == voterId) {
                throw new IllegalArgumentException("节点 " + voterId + " 已在当前仲裁 Voter 列表中");
            }
            if (directoryId.equals(voter.replicaDirectoryId())) {
                throw new IllegalArgumentException("目录 ID " + directoryId + " 已被现有 Voter 节点 " + voter.replicaId() + " 使用");
            }
        }
        var existingAddresses = new HashMap<String, Integer>();
        if (quorum.nodes() != null) {
            for (var entry : quorum.nodes().entrySet()) {
                if (entry.getValue() == null || entry.getValue().endpoints() == null) {
                    continue;
                }
                for (var ep : entry.getValue().endpoints()) {
                    existingAddresses.put(canonicalHostPort(ep.host(), ep.port()), entry.getKey());
                }
            }
        }
        for (var ep : endpoints) {
            Integer existingNode = existingAddresses.get(canonicalHostPort(ep.host(), ep.port()));
            if (existingNode != null) {
                throw new IllegalArgumentException("监听地址 " + formatHostPort(ep.host(), ep.port())
                        + " 已被现有 Voter 节点 " + existingNode + " 使用，请核对主机和端口");
            }
        }
    }

    private static ObserverMatch inspectObserver(QuorumInfo quorum, int voterId, Uuid directoryId,
                                                 List<String> warnings) {
        OptionalLong leaderLeo = quorum.voters().stream()
                .filter(v -> v.replicaId() == quorum.leaderId())
                .mapToLong(QuorumInfo.ReplicaState::logEndOffset)
                .findFirst();

        var exact = quorum.observers().stream()
                .filter(o -> o.replicaId() == voterId && directoryId.equals(o.replicaDirectoryId()))
                .findFirst();
        if (exact.isPresent()) {
            var obs = exact.get();
            Long lastFetch = obs.lastFetchTimestamp().stream().boxed().findFirst().orElse(null);
            Long lastCaughtUp = obs.lastCaughtUpTimestamp().stream().boxed().findFirst().orElse(null);
            String lag = leaderLeo.isPresent() && leaderLeo.getAsLong() >= 0 && obs.logEndOffset() >= 0
                    ? Long.toString(Math.max(0L, leaderLeo.getAsLong() - obs.logEndOffset())) : null;
            if ((lag != null && !"0".equals(lag)) || lastCaughtUp == null) {
                warnings.add("目标节点当前可能尚未追平 Leader（位点差 " + (lag == null ? "未知" : lag)
                        + "），Kafka 仅在目标节点追平后才允许加入 Voter");
            }
            return new ObserverMatch("MATCHED", Long.toString(obs.logEndOffset()), lag, lastFetch, lastCaughtUp);
        }

        var sameNode = quorum.observers().stream().filter(o -> o.replicaId() == voterId).toList();
        if (!sameNode.isEmpty()) {
            String observedDirs = sameNode.stream()
                    .map(o -> o.replicaDirectoryId() == null || Uuid.ZERO_UUID.equals(o.replicaDirectoryId())
                            ? "未报告" : o.replicaDirectoryId().toString())
                    .distinct().collect(Collectors.joining("、"));
            warnings.add("当前仲裁 Observer 中存在节点 " + voterId + "，但其目录 ID（" + observedDirs
                    + "）与填写值不一致，请核对目标 Controller 的 meta.properties");
            return new ObserverMatch("DIRECTORY_MISMATCH", null, null, null, null);
        }

        var sameDir = quorum.observers().stream().filter(o -> directoryId.equals(o.replicaDirectoryId())).toList();
        if (!sameDir.isEmpty()) {
            String observedNodes = sameDir.stream().map(o -> Integer.toString(o.replicaId()))
                    .distinct().collect(Collectors.joining("、"));
            warnings.add("目录 ID " + directoryId + " 正被仲裁 Observer 节点 " + observedNodes + " 使用，请核对节点 ID");
            return new ObserverMatch("NODE_MISMATCH", null, null, null, null);
        }

        warnings.add("当前未在仲裁 Observer 中发现该节点与目录 ID。加入前需先使用 --no-initial-controllers 格式化并启动新 Controller，使其连接到现有仲裁并追平 Leader，否则 Kafka 会拒绝或超时");
        return new ObserverMatch("MISSING", null, null, null, null);
    }

    private static void checkLeaderListeners(QuorumInfo quorum, Set<RaftVoterEndpoint> endpoints, List<String> warnings) {
        var leaderListeners = new TreeSet<String>();
        var nodes = quorum.nodes() == null ? Map.<Integer, QuorumInfo.Node>of() : quorum.nodes();
        var leaderNode = nodes.get(quorum.leaderId());
        if (leaderNode != null && leaderNode.endpoints() != null) {
            leaderNode.endpoints().forEach(ep -> leaderListeners.add(ep.listener()));
        } else {
            nodes.values().stream().filter(Objects::nonNull)
                    .filter(n -> n.endpoints() != null)
                    .forEach(n -> n.endpoints().forEach(ep -> leaderListeners.add(ep.listener())));
        }
        if (leaderListeners.isEmpty()) {
            return;
        }
        boolean matched = endpoints.stream().anyMatch(ep -> leaderListeners.contains(ep.listener()));
        if (!matched) {
            warnings.add("提交的监听器名称未包含当前仲裁 Leader 使用的监听器（"
                    + String.join("、", leaderListeners) + "），Kafka 可能会拒绝请求");
        }
    }

    private AddVoterReport readBackQuorum(Admin admin, QuorumInfo before, PreparedAddVoter plan,
                                          boolean accepted, String error) {
        QuorumInfo after;
        try {
            after = describeQuorum(admin);
        } catch (IllegalArgumentException ex) {
            return new AddVoterReport(plan.voterId(), plan.directoryId().toString(), plan.formattedEndpoints(),
                    accepted, error, null, false, false, false, ex.getMessage());
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return new AddVoterReport(plan.voterId(), plan.directoryId().toString(), plan.formattedEndpoints(),
                    accepted, error, null, false, false, false, reason(ex));
        }
        if (after.leaderEpoch() < before.leaderEpoch()
                || (after.leaderEpoch() == before.leaderEpoch() && after.highWatermark() < before.highWatermark())) {
            return new AddVoterReport(plan.voterId(), plan.directoryId().toString(), plan.formattedEndpoints(),
                    accepted, error, null, false, false, false,
                    "回读的仲裁快照早于操作前，请等待元数据同步后再次核对");
        }
        var quorum = DiagnosticsService.Quorum.from(after);
        var voter = quorum.replicas().stream()
                .filter(r -> "Voter".equals(r.role()) && r.id() == plan.voterId())
                .findFirst().orElse(null);
        boolean voterPresent = voter != null;
        boolean directoryMatched = voter != null && plan.directoryId().toString().equals(voter.directoryId());
        boolean endpointsMatched = voter != null && plan.formattedEndpoints().equals(voter.endpoints());
        return new AddVoterReport(plan.voterId(), plan.directoryId().toString(), plan.formattedEndpoints(),
                accepted, error, quorum, voterPresent, directoryMatched, endpointsMatched, null);
    }

    private static int parseVoterId(String value) {
        if (value == null || !(value.equals("0") || value.matches("[1-9][0-9]{0,9}"))) {
            throw new IllegalArgumentException("节点 ID 须为非负整数");
        }
        long parsed = Long.parseLong(value);
        if (parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("节点 ID 超出整数范围");
        }
        return (int) parsed;
    }

    private static Uuid parseDirectoryId(String value) {
        if (value == null || value.isEmpty() || !value.equals(value.trim())) {
            throw new IllegalArgumentException("目录 ID 不能为空且不能包含首尾空格");
        }
        Uuid id;
        try {
            id = Uuid.fromString(value);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("目录 ID 格式无效，请填写目标 Controller meta.properties 中的 Kafka UUID");
        }
        if (!id.toString().equals(value)) {
            throw new IllegalArgumentException("目录 ID 格式无效，请填写规范的 22 位 Kafka UUID（不含填充符）");
        }
        if (Uuid.RESERVED.contains(id)) {
            throw new IllegalArgumentException("目录 ID 不能为保留值");
        }
        return id;
    }

    private static Set<RaftVoterEndpoint> parseEndpoints(List<EndpointInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw new IllegalArgumentException("请至少填写一条 Controller 监听地址");
        }
        if (inputs.size() > MAX_ENDPOINTS) {
            throw new IllegalArgumentException("监听地址数量不能超过 " + MAX_ENDPOINTS + " 条");
        }
        var endpoints = new LinkedHashSet<RaftVoterEndpoint>();
        var listeners = new HashSet<String>();
        var addresses = new HashSet<String>();
        for (var input : inputs) {
            if (input == null) {
                throw new IllegalArgumentException("监听地址不能为空");
            }
            String listener = validateListener(input.listener());
            String host = validateHost(input.host());
            int port = parsePort(input.port());
            if (!listeners.add(listener)) {
                throw new IllegalArgumentException("监听器名称 " + listener + " 不能重复");
            }
            if (!addresses.add(canonicalHostPort(host, port))) {
                throw new IllegalArgumentException("监听地址 " + formatHostPort(host, port) + " 不能重复");
            }
            endpoints.add(new RaftVoterEndpoint(listener, host, port));
        }
        return endpoints;
    }

    private static String validateListener(String listener) {
        if (listener == null || listener.isEmpty() || !listener.equals(listener.trim())) {
            throw new IllegalArgumentException("监听器名称不能为空且不能包含首尾空格");
        }
        if (!listener.toUpperCase(Locale.ROOT).equals(listener) || !LISTENER.matcher(listener).matches()) {
            throw new IllegalArgumentException("监听器名称须全部大写，且仅包含字母、数字、点、下划线或短横线，例如 CONTROLLER");
        }
        return listener;
    }

    private static String validateHost(String host) {
        if (host == null || host.isEmpty() || !host.equals(host.trim())) {
            throw new IllegalArgumentException("监听主机不能为空且不能包含首尾空格");
        }
        if (host.indexOf('[') >= 0 || host.indexOf(']') >= 0) {
            throw new IllegalArgumentException("IPv6 主机无需包含方括号，请直接填写例如 ::1");
        }
        for (int i = 0; i < host.length(); i++) {
            char ch = host.charAt(i);
            if (ch <= 0x20 || ch == 0x7f || ch == '/' || ch == ',' || ch == '@' || ch == '?' || ch == '#'
                    || ch == '\\' || ch == ';') {
                throw new IllegalArgumentException("监听主机包含非法字符");
            }
        }
        if (host.indexOf(':') >= 0 && !InetAddresses.isInetAddress(host)) {
            throw new IllegalArgumentException("主机格式无效；请勿在主机中附带端口，IPv6 地址无需方括号");
        }
        if (InetAddresses.isInetAddress(host) && InetAddresses.forString(host).isAnyLocalAddress()) {
            throw new IllegalArgumentException("监听主机不能为通配地址（如 0.0.0.0 或 ::），请填写其他节点可访问的地址");
        }
        return host;
    }

    private static int parsePort(String value) {
        if (value == null || !value.matches("[1-9][0-9]{0,4}")) {
            throw new IllegalArgumentException("端口须为 1 至 65535 之间的整数");
        }
        int parsed = Integer.parseInt(value);
        if (parsed < 1 || parsed > 65535) {
            throw new IllegalArgumentException("端口须为 1 至 65535 之间的整数");
        }
        return parsed;
    }

    private static String canonicalHostPort(String host, int port) {
        String normalizedHost = InetAddresses.isInetAddress(host)
                ? InetAddresses.toAddrString(InetAddresses.forString(host))
                : host.toLowerCase(Locale.ROOT);
        return normalizedHost + "\0" + port;
    }

    private static String formatHostPort(String host, int port) {
        return (host.contains(":") ? "[" + host + "]" : host) + ":" + port;
    }

    private static void validateRemovalAgainstQuorum(QuorumInfo quorum, int voterId, Uuid directoryId) {
        if (quorum.leaderId() < 0) {
            throw new IllegalArgumentException("当前仲裁无 Leader，无法移除 Voter");
        }
        var target = quorum.voters().stream()
                .filter(v -> v.replicaId() == voterId)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("节点 " + voterId + " 不在当前仲裁 Voter 列表中"));
        if (target.replicaDirectoryId() == null || Uuid.ZERO_UUID.equals(target.replicaDirectoryId())) {
            throw new IllegalArgumentException("目标 Voter 未报告目录 ID，无法执行动态仲裁移除");
        }
        if (!directoryId.equals(target.replicaDirectoryId())) {
            throw new IllegalArgumentException("目标节点 " + voterId + " 的目录 ID 已变化，请刷新仲裁列表后重新核对");
        }
        if (quorum.voters().size() <= 1) {
            throw new IllegalArgumentException("当前仅剩 1 个 Voter，Kafka 不允许移除最后一个 Voter");
        }
    }

    private static List<String> buildRemoveWarnings(QuorumInfo quorum, int voterId, boolean targetIsLeader,
                                                    int remainingCount, int currentTolerance, int remainingTolerance) {
        var warnings = new ArrayList<String>();
        if (targetIsLeader) {
            warnings.add("目标节点 " + voterId + " 是当前仲裁 Leader。移除提交后将立即辞职并触发重新选举，短时间内可能出现元数据中断或回读延迟");
        }
        if (remainingCount == 1) {
            warnings.add("移除后仅剩 1 个 Voter（无容错能力），该节点故障将导致整个集群元数据不可用，且无法继续移除");
        } else if (remainingTolerance < currentTolerance) {
            warnings.add("移除后 Voter 数量变为 " + remainingCount + " 个，容错能力从 " + currentTolerance
                    + " 台降至 " + remainingTolerance + " 台"
                    + (remainingCount % 2 == 0 ? "（偶数 Voter，建议后续继续调整为奇数个）" : ""));
        }
        OptionalLong leaderLeo = quorum.voters().stream()
                .filter(v -> v.replicaId() == quorum.leaderId())
                .mapToLong(QuorumInfo.ReplicaState::logEndOffset)
                .findFirst();
        List<String> unhealthy = quorum.voters().stream()
                .filter(v -> v.replicaId() != voterId && v.replicaId() != quorum.leaderId())
                .filter(v -> v.lastFetchTimestamp().isEmpty()
                        || v.lastCaughtUpTimestamp().isEmpty()
                        || (leaderLeo.isPresent() && leaderLeo.getAsLong() >= 0 && v.logEndOffset() >= 0
                        && v.logEndOffset() < leaderLeo.getAsLong()))
                .sorted(Comparator.comparingInt(QuorumInfo.ReplicaState::replicaId))
                .map(v -> Integer.toString(v.replicaId()))
                .toList();
        if (!unhealthy.isEmpty()) {
            int requiredMajority = remainingCount / 2 + 1;
            warnings.add("保留的 Voter 中节点 " + String.join("、", unhealthy)
                    + " 当前未追平或无拉取记录；Kafka 需由新 Voter 集合多数派（至少 " + requiredMajority
                    + " 个节点）提交变更，若多数派不可用则请求会超时");
        }
        return warnings;
    }

    private RemoveVoterReport readBackAfterRemoval(Admin admin, QuorumInfo before, PreparedRemoveVoter plan,
                                                   boolean accepted, String error) {
        QuorumInfo after;
        try {
            after = describeQuorum(admin);
        } catch (IllegalArgumentException ex) {
            return new RemoveVoterReport(plan.voterId(), plan.directoryId().toString(), accepted, error,
                    null, false, false, ex.getMessage());
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return new RemoveVoterReport(plan.voterId(), plan.directoryId().toString(), accepted, error,
                    null, false, false, reason(ex));
        }
        if (after.leaderEpoch() < before.leaderEpoch()
                || (after.leaderEpoch() == before.leaderEpoch() && after.highWatermark() < before.highWatermark())) {
            return new RemoveVoterReport(plan.voterId(), plan.directoryId().toString(), accepted, error,
                    null, false, false, "回读的仲裁快照早于操作前，请等待元数据同步后再次核对");
        }
        var quorum = DiagnosticsService.Quorum.from(after);
        boolean voterRemoved = quorum.replicas().stream()
                .noneMatch(r -> "Voter".equals(r.role()) && r.id() == plan.voterId());
        boolean presentAsObserver = quorum.replicas().stream()
                .anyMatch(r -> "Observer".equals(r.role()) && r.id() == plan.voterId()
                        && plan.directoryId().toString().equals(r.directoryId()));
        return new RemoveVoterReport(plan.voterId(), plan.directoryId().toString(), accepted, error,
                quorum, voterRemoved, presentAsObserver, null);
    }

    private static String removeVoterError(KafkaException ex, int voterId) {
        if (ex instanceof ClusterAuthorizationException) {
            return "移除 Voter 需要 Kafka 集群级 ALTER 权限";
        }
        if (ex instanceof VoterNotFoundException) {
            return "目标节点（ID " + voterId + " 与对应目录 ID）不在当前 Voter 列表中，或已是最后一个 Voter";
        }
        if (ex instanceof InconsistentClusterIdException) {
            return "Kafka 集群 ID 不匹配，已拒绝移除 Voter";
        }
        if (ex instanceof UnsupportedVersionException) {
            return "当前集群不支持动态仲裁移除 Voter，请确认 kraft.version ≥ 1";
        }
        if (ex instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (ex instanceof InvalidRequestException) {
            return ex.getMessage() == null || ex.getMessage().isBlank()
                    ? "Kafka 拒绝该移除请求，请核对节点 ID 与目录 ID"
                    : "Kafka 拒绝该移除请求：" + ex.getMessage();
        }
        if (ex instanceof NotLeaderOrFollowerException || ex instanceof NotControllerException) {
            return "仲裁 Leader 正在切换或未就绪，请先核对仲裁成员后再决定是否重试";
        }
        if (ex instanceof TimeoutException) {
            return "移除 Voter 请求超时（可能因剩余 Voter 无法达成多数派，或变更正在提交），请先核对仲裁成员，勿重复提交";
        }
        return "移除 Voter 结果未确认（" + reason(ex) + "），请先核对仲裁成员，勿重复提交";
    }

    private static String addVoterError(KafkaException ex, int voterId) {
        if (ex instanceof ClusterAuthorizationException) {
            return "增加 Voter 需要 Kafka 集群级 ALTER 权限";
        }
        if (ex instanceof DuplicateVoterException) {
            return "节点 " + voterId + " 已在当前仲裁 Voter 列表中";
        }
        if (ex instanceof InconsistentClusterIdException) {
            return "Kafka 集群 ID 不匹配，已拒绝增加 Voter";
        }
        if (ex instanceof UnsupportedVersionException) {
            return "当前集群不支持动态仲裁增加 Voter，请确认 kraft.version ≥ 1";
        }
        if (ex instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (ex instanceof InvalidRequestException) {
            return ex.getMessage() == null || ex.getMessage().isBlank()
                    ? "Kafka 拒绝该 Voter 请求，请核对目录 ID、监听器名称与节点版本"
                    : "Kafka 拒绝该 Voter 请求：" + ex.getMessage();
        }
        if (ex instanceof NotLeaderOrFollowerException || ex instanceof NotControllerException) {
            return "仲裁 Leader 正在切换或未就绪，请先核对仲裁成员后再决定是否重试";
        }
        if (ex instanceof TimeoutException) {
            return "增加 Voter 请求超时（可能因目标节点未追平、不可达，或变更正在提交），请先核对仲裁成员，勿重复提交";
        }
        return "增加 Voter 结果未确认（" + reason(ex) + "），请先核对仲裁成员，勿重复提交";
    }
}
