package io.github.xxd763795151.kcu.service.impl;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.ControllerAdminService;
import io.github.xxd763795151.kcu.service.DiagnosticsService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.*;
import org.apache.kafka.common.utils.Utils;
import org.apache.kafka.server.common.MetadataVersion;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.reason;

@Service
public class ControllerAdminServiceImpl extends KafkaConsole implements ControllerAdminService {
    private static final String KRAFT_VERSION = "kraft.version";
    private static final MetadataVersion MIN_METADATA_VERSION = MetadataVersion.IBP_4_4_IV2;
    private static final long RECENT_FETCH_WINDOW_MS = 30_000L;
    private static final DateTimeFormatter TS_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final ClusterRoleRelationService clusterRoles;

    private record PlanKey(String id, String username, String connectionId, String confirmation) {}

    private record PreparedUnregisterController(String clusterId, int controllerId, String address,
                                                boolean registrationConfirmed, boolean inVoters,
                                                boolean likelyRunning, boolean riskConfirmationRequired) {}

    private record VersionInfo(String metadataVersion, Integer metadataVersionLevel,
                               boolean metadataVersionSupported, int kraftVersion) {}

    private record DirectControllerList(boolean available, String note, int activeControllerId,
                                        List<Node> nodes) {}

    private final Cache<PlanKey, PreparedUnregisterController> plans = CacheBuilder.newBuilder()
            .maximumSize(512).expireAfterWrite(10, TimeUnit.MINUTES).build();
    private final Set<String> mutating = ConcurrentHashMap.newKeySet();

    public ControllerAdminServiceImpl(KafkaConfig config, ClusterRoleRelationService clusterRoles) {
        super(config);
        this.clusterRoles = clusterRoles;
    }

    @Override
    public ControllerSnapshot registeredControllers(String connectionId) {
        requireConnection(connectionId);
        return withAdminClient(this::buildSnapshot);
    }

    @Override
    public UnregisterControllerPlan previewUnregisterController(UnregisterControllerPreviewRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请指定需要注销的 Controller ID");
        }
        requireConnection(request.connectionId());
        int controllerId = parseControllerId(request.controllerId());

        return withAdminClient(admin -> {
            String clusterId = requireValidClusterId(admin);
            VersionInfo version = requireMetadataVersionForUnregister(admin);
            QuorumInfo quorum = describeQuorum(admin);
            if (quorum.leaderId() < 0) {
                throw new IllegalArgumentException("当前 KRaft 仲裁无活跃 Controller Leader，无法注销 Controller");
            }
            if (quorum.leaderId() == controllerId) {
                throw new IllegalArgumentException("节点 " + controllerId + " 是当前活跃 Controller（Leader），Kafka 不允许注销活跃 Controller");
            }

            DirectControllerList direct = describeControllersBestEffort(quorum, clusterId);
            if (direct.available() && direct.activeControllerId() == controllerId) {
                throw new IllegalArgumentException("节点 " + controllerId + " 是当前活跃 Controller（Leader），Kafka 不允许注销活跃 Controller");
            }
            String address = null;
            boolean registrationConfirmed = false;
            if (direct.available()) {
                Node match = direct.nodes().stream()
                        .filter(n -> n.id() == controllerId)
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Controller " + controllerId + " 未在当前集群注册，可能已注销或 ID 不存在"));
                address = Utils.formatAddress(match.host(), match.port());
                registrationConfirmed = true;
            }

            QuorumInfo.ReplicaState voterState = findReplica(quorum.voters(), controllerId);
            QuorumInfo.ReplicaState observerState = findReplica(quorum.observers(), controllerId);
            boolean inVoters = voterState != null;
            boolean inObservers = observerState != null;
            Long lastFetch = latestFetchTimestamp(voterState, observerState);
            boolean likelyRunning = isLikelyRunning(lastFetch);
            String brokerState = inspectBrokerStateBestEffort(admin, controllerId);

            if (address == null && quorum.nodes() != null) {
                var quorumNode = quorum.nodes().get(controllerId);
                if (quorumNode != null && quorumNode.endpoints() != null && !quorumNode.endpoints().isEmpty()) {
                    var ep = quorumNode.endpoints().iterator().next();
                    address = Utils.formatAddress(ep.host(), ep.port());
                }
            }

            var warnings = buildWarnings(controllerId, version.kraftVersion(), direct.available(), direct.note(),
                    inVoters, inObservers, lastFetch, likelyRunning, brokerState);
            boolean riskConfirmationRequired = !registrationConfirmed || inVoters || likelyRunning;

            String planId = UUID.randomUUID().toString();
            plans.put(planKey(planId, request.connectionId(), clusterId),
                    new PreparedUnregisterController(clusterId, controllerId, address, registrationConfirmed,
                            inVoters, likelyRunning, riskConfirmationRequired));

            return new UnregisterControllerPlan(planId, clusterId, controllerId, address,
                    version.metadataVersion(), version.metadataVersionLevel(), version.kraftVersion(),
                    quorum.leaderId(), direct.available(), direct.note(), registrationConfirmed,
                    inVoters, inObservers, lastFetch, likelyRunning, brokerState,
                    riskConfirmationRequired, List.copyOf(warnings));
        });
    }

    @Override
    public UnregisterControllerReport unregisterController(UnregisterControllerRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("请先核对目标 Controller 信息");
        }
        requireConnection(request.connectionId());
        var key = planKey(request.planId(), request.connectionId(), request.confirmation());
        var existing = plans.getIfPresent(key);
        if (existing == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (existing.riskConfirmationRequired() && !request.acknowledgeRisk()) {
            throw new IllegalArgumentException("目标 Controller 存在仲裁成员、近期活跃或未确认注册列表风险，请先勾选风险确认后再提交");
        }
        var plan = plans.asMap().remove(key);
        if (plan == null) {
            throw new IllegalArgumentException("集群 ID 确认不符或核对结果已失效，请重新核对");
        }
        if (!mutating.add(plan.clusterId())) {
            throw new IllegalArgumentException("此集群正在执行 Controller 注销操作，请稍后刷新核对");
        }
        try {
            return withAdminClient(admin -> {
                String clusterId = requireValidClusterId(admin);
                if (!plan.clusterId().equals(clusterId)) {
                    throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
                }
                requireMetadataVersionForUnregister(admin);
                QuorumInfo before = describeQuorum(admin);
                if (before.leaderId() < 0) {
                    throw new IllegalArgumentException("当前 KRaft 仲裁无活跃 Controller Leader，已阻止注销");
                }
                if (before.leaderId() == plan.controllerId()) {
                    throw new IllegalArgumentException("节点 " + plan.controllerId() + " 已切换为当前活跃 Controller（Leader），已阻止注销");
                }
                DirectControllerList directBefore = describeControllersBestEffort(before, clusterId);
                if (directBefore.available()) {
                    if (directBefore.activeControllerId() == plan.controllerId()) {
                        throw new IllegalArgumentException("节点 " + plan.controllerId() + " 已切换为当前活跃 Controller（Leader），已阻止注销");
                    }
                    boolean present = directBefore.nodes().stream().anyMatch(n -> n.id() == plan.controllerId());
                    if (!present) {
                        throw new IllegalArgumentException("Controller " + plan.controllerId() + " 已不在已注册 Controller 列表中，无需重复注销");
                    }
                }
                QuorumInfo.ReplicaState voterNow = findReplica(before.voters(), plan.controllerId());
                QuorumInfo.ReplicaState observerNow = findReplica(before.observers(), plan.controllerId());
                boolean inVotersNow = voterNow != null;
                boolean likelyRunningNow = isLikelyRunning(latestFetchTimestamp(voterNow, observerNow));
                if (!request.acknowledgeRisk() && (inVotersNow || likelyRunningNow || !directBefore.available())) {
                    throw new IllegalArgumentException("提交前复核发现目标 Controller 风险状态已变化（可能重新加入仲裁或恢复拉取），已阻止注销，请重新核对");
                }

                String error = null;
                boolean accepted = false;
                try {
                    var options = withTimeoutMs(new UnregisterControllerOptions());
                    await(admin.unregisterController(plan.controllerId(), options).all());
                    accepted = true;
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    error = unregisterError(ex, plan.controllerId());
                }
                return readBackControllers(admin, plan, accepted, error);
            });
        } finally {
            mutating.remove(plan.clusterId());
        }
    }

    @Override
    public ControllerSnapshot verifyControllers(String connectionId, String clusterId) {
        requireConnection(connectionId);
        return withAdminClient(admin -> {
            ControllerSnapshot snapshot = buildSnapshot(admin);
            if (clusterId == null || clusterId.isBlank() || !clusterId.equals(snapshot.clusterId())) {
                throw new IllegalArgumentException("Kafka 集群 ID 已变化，请返回原集群核对");
            }
            return snapshot;
        });
    }

    private ControllerSnapshot buildSnapshot(Admin admin) {
        String clusterId = requireValidClusterId(admin);
        VersionInfo version = readVersionInfo(admin);
        QuorumInfo quorum = describeQuorum(admin);
        DirectControllerList direct = describeControllersBestEffort(quorum, clusterId);

        int activeId = direct.available() && direct.activeControllerId() >= 0
                ? direct.activeControllerId() : quorum.leaderId();
        var voterIds = new HashSet<Integer>();
        if (quorum.voters() != null) {
            quorum.voters().forEach(v -> voterIds.add(v.replicaId()));
        }
        var observerIds = new HashSet<Integer>();
        if (quorum.observers() != null) {
            quorum.observers().forEach(o -> observerIds.add(o.replicaId()));
        }
        List<RegisteredController> controllers = direct.available()
                ? direct.nodes().stream()
                .sorted(Comparator.comparingInt(Node::id))
                .map(n -> new RegisteredController(
                        n.id(),
                        Utils.formatAddress(n.host(), n.port()),
                        n.id() == activeId,
                        voterIds.contains(n.id()),
                        observerIds.contains(n.id())))
                .toList()
                : List.of();
        return new ControllerSnapshot(clusterId, activeId, version.metadataVersion(), version.metadataVersionLevel(),
                version.metadataVersionSupported(), version.kraftVersion(), direct.available(), direct.note(),
                controllers, DiagnosticsService.Quorum.from(quorum));
    }

    private UnregisterControllerReport readBackControllers(Admin admin, PreparedUnregisterController plan,
                                                           boolean accepted, String error) {
        ControllerSnapshot after;
        try {
            after = buildSnapshot(admin);
        } catch (IllegalArgumentException ex) {
            return new UnregisterControllerReport(plan.controllerId(), plan.address(), accepted, error,
                    null, false, false, ex.getMessage());
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return new UnregisterControllerReport(plan.controllerId(), plan.address(), accepted, error,
                    null, false, false, reason(ex));
        }
        boolean targetActive = after.activeControllerId() == plan.controllerId();
        boolean controllerUnregistered = after.controllerListAvailable()
                && after.controllers().stream().noneMatch(c -> c.id() == plan.controllerId());
        return new UnregisterControllerReport(plan.controllerId(), plan.address(), accepted, error,
                after, controllerUnregistered, targetActive, null);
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

    private String requireValidClusterId(Admin admin) {
        String id;
        try {
            id = await(admin.describeCluster(withTimeoutMs(new DescribeClusterOptions())).clusterId());
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("读取集群 ID 需要 Kafka 集群级 DESCRIBE 权限");
        }
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Kafka 未返回集群 ID，无法核对目标集群");
        }
        return id;
    }

    private VersionInfo readVersionInfo(Admin admin) {
        FeatureMetadata metadata = await(admin.describeFeatures(withTimeoutMs(new DescribeFeaturesOptions())).featureMetadata());
        if (metadata.finalizedFeaturesEpoch().isEmpty()) {
            return new VersionInfo(null, null, false, 0);
        }
        var mv = metadata.finalizedFeatures().get(MetadataVersion.FEATURE_NAME);
        var kraft = metadata.finalizedFeatures().get(KRAFT_VERSION);
        int kraftLevel = kraft == null ? 0 : kraft.maxVersionLevel();
        if (mv == null) {
            return new VersionInfo(null, null, false, kraftLevel);
        }
        int level = mv.maxVersionLevel();
        String label = formatMetadataVersion(level);
        return new VersionInfo(label, level, level >= MIN_METADATA_VERSION.featureLevel(), kraftLevel);
    }

    private VersionInfo requireMetadataVersionForUnregister(Admin admin) {
        VersionInfo info = readVersionInfo(admin);
        String requirement = "注销 Controller 需要 metadata.version ≥ " + MIN_METADATA_VERSION.version()
                + "（级别 " + MIN_METADATA_VERSION.featureLevel() + "）";
        if (info.metadataVersionLevel() == null) {
            throw new IllegalArgumentException(requirement + "，集群未报告 metadata.version 生效级别");
        }
        if (!info.metadataVersionSupported()) {
            throw new IllegalArgumentException(requirement + "，当前生效版本为 "
                    + info.metadataVersion() + "（级别 " + info.metadataVersionLevel() + "）");
        }
        return info;
    }

    private static String formatMetadataVersion(int level) {
        for (MetadataVersion v : MetadataVersion.values()) {
            if (v.featureLevel() == level) {
                return v.version();
            }
        }
        return "级别 " + level;
    }

    private QuorumInfo describeQuorum(Admin admin) {
        try {
            return await(admin.describeMetadataQuorum(withTimeoutMs(new DescribeMetadataQuorumOptions())).quorumInfo());
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("查询仲裁信息需要 Kafka 集群级 DESCRIBE 权限");
        }
    }

    private DirectControllerList describeControllersBestEffort(QuorumInfo quorum, String expectedClusterId) {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        String addresses = context.getProperties() == null ? null
                : context.getProperties().getProperty(AdminClientConfig.BOOTSTRAP_CONTROLLERS_CONFIG);
        if (addresses == null || addresses.isBlank()) {
            try {
                addresses = ControllerApiVersionsServiceImpl.bootstrapAddresses(quorum);
            } catch (IllegalArgumentException ex) {
                return new DirectControllerList(false, ex.getMessage(), -1, List.of());
            }
        }
        try {
            return withControllerAdmin(addresses, controller -> {
                var result = controller.describeCluster(withTimeoutMs(new DescribeClusterOptions()));
                String controllerClusterId = await(result.clusterId());
                if (controllerClusterId == null || !expectedClusterId.equals(controllerClusterId)) {
                    throw new IllegalArgumentException("Controller 集群 ID 与所选集群不匹配，请核对 bootstrap.controllers 配置");
                }
                Collection<Node> nodes = await(result.nodes());
                Node active = await(result.controller());
                int activeId = active == null ? -1 : active.id();
                return new DirectControllerList(true, null, activeId,
                        nodes == null ? List.of() : List.copyOf(nodes));
            });
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (ClusterAuthorizationException ex) {
            return new DirectControllerList(false,
                    "直连 Controller 读取已注册列表需要 Kafka 集群级 ALTER 权限", -1, List.of());
        } catch (UnsupportedVersionException ex) {
            return new DirectControllerList(false,
                    "当前集群不支持直连 Controller 读取已注册列表", -1, List.of());
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return new DirectControllerList(false,
                    "无法直连 Controller 端点读取已注册列表（" + reason(ex) + "），提交注销将通过 Broker 转发执行", -1, List.of());
        }
    }

    private String inspectBrokerStateBestEffort(Admin admin, int nodeId) {
        try {
            Collection<Node> nodes = await(admin.describeCluster(
                    withTimeoutMs(new DescribeClusterOptions().includeFencedBrokers(true))).nodes());
            if (nodes == null) {
                return null;
            }
            return nodes.stream()
                    .filter(n -> n.id() == nodeId)
                    .findFirst()
                    .map(n -> n.isFenced() ? "FENCED" : "ONLINE")
                    .orElse(null);
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            return null;
        }
    }

    private static QuorumInfo.ReplicaState findReplica(List<QuorumInfo.ReplicaState> replicas, int nodeId) {
        if (replicas == null) {
            return null;
        }
        return replicas.stream().filter(r -> r.replicaId() == nodeId).findFirst().orElse(null);
    }

    private static Long latestFetchTimestamp(QuorumInfo.ReplicaState voter, QuorumInfo.ReplicaState observer) {
        Long best = null;
        for (var r : new QuorumInfo.ReplicaState[]{voter, observer}) {
            if (r == null || r.lastFetchTimestamp().isEmpty()) {
                continue;
            }
            long ts = r.lastFetchTimestamp().getAsLong();
            if (ts > 0 && (best == null || ts > best)) {
                best = ts;
            }
        }
        return best;
    }

    private static boolean isLikelyRunning(Long lastFetchTimestamp) {
        return lastFetchTimestamp != null && (System.currentTimeMillis() - lastFetchTimestamp) <= RECENT_FETCH_WINDOW_MS;
    }

    private static List<String> buildWarnings(int controllerId, int kraftVersion, boolean controllerListAvailable,
                                              String controllerListNote, boolean inVoters, boolean inObservers,
                                              Long lastFetch, boolean likelyRunning, String brokerState) {
        var warnings = new ArrayList<String>();
        if (!controllerListAvailable) {
            warnings.add((controllerListNote == null || controllerListNote.isBlank()
                    ? "未能直连 Controller 查询已注册列表" : controllerListNote)
                    + "，无法在提交前核实 Controller " + controllerId + " 是否仍在注册记录中；若未注册，Kafka 将拒绝注销");
        }
        if (inVoters) {
            if (kraftVersion >= 1) {
                warnings.add("节点 " + controllerId + " 仍在 KRaft 动态仲裁 Voter 列表中。建议先停止该节点并在仲裁面板移除 Voter，再注销 Controller；注销 Controller 不会将其移出 Voter 列表");
            } else {
                warnings.add("节点 " + controllerId + " 仍在静态 KRaft 仲裁 Voter 列表中。请确认目标 Controller 进程已停止且不再参与仲裁；注销 Controller 不会修改静态 Voter 配置");
            }
        }
        if (likelyRunning) {
            String timeStr = TS_FORMAT.format(Instant.ofEpochMilli(lastFetch));
            if (inVoters) {
                warnings.add("节点 " + controllerId + " 最近仍有仲裁拉取记录（" + timeStr
                        + "），可能仍在运行。运行中的 Standby Controller 被注销后会自动重新注册，请先停止该进程");
            } else if (inObservers) {
                warnings.add("节点 " + controllerId + " 当前出现在仲裁 Observer 中且最近有拉取记录（" + timeStr
                        + "），可能是仍在运行的 Standby Controller 或同 ID 混合节点 Broker；若 Controller 进程未停止，注销后会自动重新注册");
            }
        }
        if (brokerState != null) {
            warnings.add("节点 " + controllerId + " 同时存在于 Broker 注册列表中（"
                    + ("FENCED".equals(brokerState) ? "已隔离" : "在线")
                    + "）。注销 Controller 仅清理 Controller 注册记录，不会注销 Broker 或影响分区副本分配");
        }
        return warnings;
    }

    private static int parseControllerId(String value) {
        if (value == null || !(value.equals("0") || value.matches("[1-9][0-9]{0,9}"))) {
            throw new IllegalArgumentException("Controller ID 须为非负整数");
        }
        long parsed = Long.parseLong(value);
        if (parsed > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Controller ID 超出整数范围");
        }
        return (int) parsed;
    }

    private static String unregisterError(KafkaException ex, int controllerId) {
        if (ex instanceof ClusterAuthorizationException) {
            return "注销 Controller 需要 Kafka 集群级 ALTER 权限";
        }
        if (ex instanceof ControllerIdNotRegisteredException) {
            return "Controller " + controllerId + " 未在当前集群注册，可能已被注销";
        }
        if (ex instanceof UnsupportedVersionException) {
            return "当前集群不支持 Controller 注销，请确认 metadata.version ≥ " + MIN_METADATA_VERSION.version();
        }
        if (ex instanceof AuthenticationException) {
            return "Kafka 认证失败";
        }
        if (ex instanceof InvalidRequestException) {
            String msg = ex.getMessage();
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("active")) {
                return "不能注销当前活跃 Controller（Leader）";
            }
            return msg == null || msg.isBlank()
                    ? "Kafka 拒绝该注销请求，请核对目标 Controller ID"
                    : "Kafka 拒绝该注销请求：" + msg;
        }
        if (ex instanceof NotControllerException || ex instanceof NotLeaderOrFollowerException) {
            return "活跃 Controller 正在切换或未就绪，请先核对状态后再决定是否重试";
        }
        if (ex instanceof TimeoutException) {
            return "注销 Controller 请求超时（变更可能仍在提交），请先核对 Controller 注册状态，勿重复提交";
        }
        return "注销 Controller 结果未确认（" + reason(ex) + "），请先核对 Controller 注册状态，勿重复提交";
    }
}
