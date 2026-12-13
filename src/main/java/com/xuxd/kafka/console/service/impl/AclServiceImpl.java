package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.AclEntry;
import com.xuxd.kafka.console.beans.CounterList;
import com.xuxd.kafka.console.beans.CounterMap;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dos.KafkaUserDO;
import com.xuxd.kafka.console.beans.dto.CreateDelegationTokenDTO;
import com.xuxd.kafka.console.beans.dto.DelegationTokenTarget;
import com.xuxd.kafka.console.beans.dto.ExpireDelegationTokenDTO;
import com.xuxd.kafka.console.beans.dto.RenewDelegationTokenDTO;
import com.xuxd.kafka.console.beans.vo.CreatedDelegationTokenVO;
import com.xuxd.kafka.console.beans.vo.DelegationTokenVO;
import com.xuxd.kafka.console.beans.vo.KafkaUserDetailVO;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.dao.KafkaUserMapper;
import com.xuxd.kafka.console.service.AclService;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import com.xuxd.kafka.console.utils.SaslUtil;
import kafka.console.KafkaAclConsole;
import kafka.console.KafkaConfigConsole;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.math.NumberUtils;
import org.apache.kafka.clients.admin.CreateDelegationTokenOptions;
import org.apache.kafka.clients.admin.ExpireDelegationTokenOptions;
import org.apache.kafka.clients.admin.RenewDelegationTokenOptions;
import org.apache.kafka.clients.admin.UserScramCredentialsDescription;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.config.SaslConfigs;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.errors.DelegationTokenDisabledException;
import org.apache.kafka.common.errors.DelegationTokenExpiredException;
import org.apache.kafka.common.errors.DelegationTokenNotFoundException;
import org.apache.kafka.common.errors.DelegationTokenOwnerMismatchException;
import org.apache.kafka.common.errors.SecurityDisabledException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnsupportedByAuthenticationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.apache.kafka.common.security.auth.KafkaPrincipal;
import org.apache.kafka.server.authorizer.internals.CidrUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import scala.Tuple2;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.xuxd.kafka.console.utils.SaslUtil.isEnableSasl;
import static com.xuxd.kafka.console.utils.SaslUtil.isEnableScram;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:44:40
 **/
@Slf4j
@Service
public class AclServiceImpl implements AclService {

    private final KafkaConfigConsole configConsole;
    private final KafkaAclConsole aclConsole;
    private final KafkaUserMapper kafkaUserMapper;
    private final ClusterRoleRelationService clusterRoles;

    public AclServiceImpl(KafkaConfigConsole configConsole, KafkaAclConsole aclConsole,
                          ObjectProvider<KafkaUserMapper> kafkaUserMapper, ClusterRoleRelationService clusterRoles) {
        this.configConsole = configConsole;
        this.aclConsole = aclConsole;
        this.kafkaUserMapper = kafkaUserMapper.getIfAvailable();
        this.clusterRoles = clusterRoles;
    }

    @Override
    public ResponseData<List<DelegationTokenVO>> getDelegationTokens() {
        clusterRoles.requireClusterAccess(ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId());
        var response = new ResponseData<List<DelegationTokenVO>>();
        try {
            var rows = aclConsole.describeDelegationTokens().stream()
                    .map(DelegationTokenVO::from)
                    .sorted(Comparator.comparingLong(DelegationTokenVO::expiryTimestamp)
                            .thenComparing(DelegationTokenVO::tokenId))
                    .toList();
            return response.data(rows).success();
        } catch (DelegationTokenDisabledException ex) {
            return response.failed("当前 Kafka 集群未启用 Delegation Token");
        } catch (UnsupportedByAuthenticationException ex) {
            return response.failed("当前连接不允许查询令牌，请使用非令牌的 SASL 认证或双向 TLS 认证");
        } catch (AuthorizationException ex) {
            return response.failed("Kafka 拒绝查询令牌，请检查当前连接账号的授权");
        } catch (KafkaException ex) {
            return response.failed(KafkaAdminResults.reason(ex));
        }
    }

    @Override
    public ResponseData<CreatedDelegationTokenVO> createDelegationToken(CreateDelegationTokenDTO request) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        clusterRoles.requireClusterAccess(connection);
        var response = new ResponseData<CreatedDelegationTokenVO>();
        if (connection == null || !connection.toString().equals(request.connectionId())) {
            return response.failed("集群连接已变化，请重新核对申请信息");
        }
        CreateDelegationTokenOptions options;
        try {
            options = tokenOptions(request);
        } catch (IllegalArgumentException ex) {
            return response.failed(ex.getMessage());
        }
        try {
            return response.data(CreatedDelegationTokenVO.from(aclConsole.createDelegationToken(options))).success();
        } catch (DelegationTokenDisabledException ex) {
            return response.failed("当前 Kafka 集群未启用 Delegation Token");
        } catch (UnsupportedByAuthenticationException ex) {
            return response.failed("当前连接不允许申请令牌，请使用非令牌的 SASL 认证或双向 TLS 认证");
        } catch (AuthorizationException ex) {
            return response.failed("Kafka 拒绝申请令牌，代其他主体申请需要对该所有者的 CREATE_TOKENS 权限");
        } catch (TimeoutException ex) {
            return response.failed("申请超时，令牌可能已签发。请先刷新列表核对，避免重复申请");
        } catch (AuthenticationException | UnsupportedVersionException ex) {
            return response.failed(KafkaAdminResults.reason(ex));
        } catch (KafkaException ex) {
            return response.failed("未能确认令牌申请结果，请先刷新列表核对，避免重复申请");
        }
    }

    @Override
    public ResponseData<Long> renewDelegationToken(RenewDelegationTokenDTO request) {
        KafkaPrincipal owner;
        var options = new RenewDelegationTokenOptions();
        try {
            owner = validateTokenTarget(request);
            options.renewTimePeriodMs(tokenDuration(request.renewTimePeriodMs(), "续期时长"));
        } catch (IllegalArgumentException ex) {
            return new ResponseData<Long>().failed(ex.getMessage());
        }
        return changeTokenExpiry("续期", () -> aclConsole.renewDelegationToken(owner, request, options));
    }

    @Override
    public ResponseData<Long> expireDelegationToken(ExpireDelegationTokenDTO request) {
        KafkaPrincipal owner;
        var options = new ExpireDelegationTokenOptions();
        try {
            owner = validateTokenTarget(request);
            options.expiryTimePeriodMs(expiryPeriod(request));
        } catch (IllegalArgumentException ex) {
            return new ResponseData<Long>().failed(ex.getMessage());
        }
        return changeTokenExpiry("使令牌失效", () -> aclConsole.expireDelegationToken(owner, request, options));
    }

    private KafkaPrincipal validateTokenTarget(DelegationTokenTarget request) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        clusterRoles.requireClusterAccess(connection);
        if (connection == null || !connection.toString().equals(request.connectionId())) {
            throw new IllegalArgumentException("集群连接已变化，请重新核对令牌信息");
        }
        if (StringUtils.isBlank(request.tokenId()) || request.issueTimestamp() == null || request.issueTimestamp() < 0
                || request.expiryTimestamp() == null || request.expiryTimestamp() < request.issueTimestamp()
                || request.maxTimestamp() == null || request.maxTimestamp() < request.expiryTimestamp()) {
            throw new IllegalArgumentException("令牌 ID 或时间信息无效，请刷新列表后重新选择");
        }
        return tokenPrincipal(request.owner());
    }

    private static long expiryPeriod(ExpireDelegationTokenDTO request) {
        // Kafka 默认值 -1 会直接移除令牌，绝不能由缺失或无效的时长触发。
        if ("IMMEDIATE".equals(request.mode())) {
            if (!"".equals(request.expiryTimePeriodMs()) || !request.tokenId().equals(request.confirmation())) {
                throw new IllegalArgumentException("立即失效须留空时长并输入完整的令牌 ID 确认");
            }
            return -1;
        }
        if (!"DELAYED".equals(request.mode())) {
            throw new IllegalArgumentException("请选择立即失效或指定时长后失效");
        }
        long delay = positiveDuration(request.expiryTimePeriodMs(), "失效前时长");
        if (delay >= request.expiryTimestamp() - System.currentTimeMillis()) {
            throw new IllegalArgumentException("失效前时长须短于当前剩余有效期，请刷新列表后重新核对");
        }
        return delay;
    }

    private static ResponseData<Long> changeTokenExpiry(String action, Supplier<OptionalLong> change) {
        var response = new ResponseData<Long>();
        try {
            var expiry = change.get();
            if (expiry.isEmpty()) {
                return response.failed("令牌不可见、已移除或有效期与确认时不符，请刷新列表后重新核对");
            }
            return response.data(expiry.getAsLong()).success();
        } catch (DelegationTokenDisabledException ex) {
            return response.failed("当前 Kafka 集群未启用 Delegation Token");
        } catch (UnsupportedByAuthenticationException ex) {
            return response.failed("当前连接不允许" + action + "，请使用非令牌的 SASL 认证或双向 TLS 认证");
        } catch (DelegationTokenNotFoundException ex) {
            return response.failed("令牌已不存在，请刷新列表");
        } catch (DelegationTokenExpiredException ex) {
            return response.failed("令牌已过期，无法再修改到期时间");
        } catch (DelegationTokenOwnerMismatchException ex) {
            return response.failed("只有令牌所有者或指定续期人可以" + action + "，请检查当前 Kafka 连接账号");
        } catch (AuthorizationException | AuthenticationException | UnsupportedVersionException ex) {
            return response.failed(KafkaAdminResults.reason(ex));
        } catch (TimeoutException ex) {
            return response.failed(action + "超时，请先刷新列表核对令牌状态，避免重复" + action);
        } catch (KafkaException ex) {
            return response.failed("未能确认操作结果，请先刷新列表核对令牌状态");
        }
    }

    private static CreateDelegationTokenOptions tokenOptions(CreateDelegationTokenDTO request) {
        if (request.owner() == null || request.renewers() == null || request.maxLifetimeMs() == null) {
            throw new IllegalArgumentException("请明确所有者、续期人和最大有效期，使用默认值时传空字符串和空列表");
        }
        var options = new CreateDelegationTokenOptions();
        if (!request.owner().isEmpty()) {
            options.owner(tokenPrincipal(request.owner()));
        }
        var renewers = new LinkedHashSet<KafkaPrincipal>();
        for (var value : request.renewers()) {
            var principal = tokenPrincipal(value);
            if (!KafkaPrincipal.USER_TYPE.equals(principal.getPrincipalType())) {
                throw new IllegalArgumentException("续期人只支持 User 类型");
            }
            if (!renewers.add(principal)) {
                throw new IllegalArgumentException("续期人不能重复");
            }
        }
        return options.renewers(List.copyOf(renewers)).maxLifetimeMs(tokenDuration(request.maxLifetimeMs(), "最大有效期"));
    }

    private static long tokenDuration(String value, String label) {
        return "".equals(value) ? -1 : positiveDuration(value, label);
    }

    private static long positiveDuration(String value, String label) {
        long ms = NumberUtils.toLong(value, -1);
        if (ms <= 0 || !value.matches("[0-9]+")) {
            throw new IllegalArgumentException(label + "须为 1 至 9223372036854775807 之间的整数（毫秒）");
        }
        return ms;
    }

    private static KafkaPrincipal tokenPrincipal(String value) {
        String[] parts = value == null ? new String[0] : value.split(":", 2);
        if (parts.length != 2 || parts[0].isEmpty() || parts[0].chars().anyMatch(Character::isWhitespace)
                || parts[1].isBlank() || !parts[1].equals(parts[1].strip())
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("主体应为“类型:名称”，例如 User:alice");
        }
        return new KafkaPrincipal(parts[0], parts[1]);
    }

    @Override public ResponseData<Set<String>> getUserList() {
        try {
            return ResponseData.create(Set.class).data(configConsole.getUserList(null)).success();
        } catch (Exception e) {
            log.error("getUserList error.", e);
            return ResponseData.create().failed();
        }
    }

    @Override public ResponseData addOrUpdateUser(String name, String pass) {
        if (!isEnableSasl()) {
            return ResponseData.create().failed("Only support SASL protocol.");
        }
        if (!isEnableScram()) {
            return ResponseData.create().failed("Only support SASL_SCRAM.");
        }
        log.info("add or update user, username: {}, password: {}", name, pass);
        Tuple2<Object, String> tuple2 = configConsole.addOrUpdateUser(name, pass);
        if (!(boolean) tuple2._1()) {
            log.error("add user to kafka failed.");
            return ResponseData.create().failed("add user to kafka failed: " + tuple2._2());
        }
        // save user info to database.
        KafkaUserDO userDO = new KafkaUserDO();
        userDO.setUsername(name);
        userDO.setPassword(pass);
        userDO.setClusterInfoId(ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId());
        try {
            Map<String, Object> map = new HashMap<>();
            map.put("username", name);
            kafkaUserMapper.deleteByMap(map);
            kafkaUserMapper.insert(userDO);
        } catch (Exception e) {
            log.error("kafkaUserMapper.insert error.", e);
            return ResponseData.create().failed(e.getMessage());
        }
        return ResponseData.create().success();
    }

    @Override public ResponseData deleteUser(String name) {
        if (!isEnableSasl()) {
            return ResponseData.create().failed("Only support SASL protocol.");
        }
        if (!isEnableScram()) {
            return ResponseData.create().failed("Only support SASL_SCRAM.");
        }
        log.info("delete user: {}", name);
        Tuple2<Object, String> tuple2 = configConsole.deleteUser(name);
        return (boolean) tuple2._1() ? ResponseData.create().success() : ResponseData.create().failed(tuple2._2());
    }

    @Override public ResponseData deleteUserAndAuth(String name) {
        if (!isEnableSasl()) {
            return ResponseData.create().failed("Only support SASL protocol.");
        }
        if (!isEnableScram()) {
            return ResponseData.create().failed("Only support SASL_SCRAM.");
        }
        log.info("delete user and authority: {}", name);
        AclEntry entry = new AclEntry();
        entry.setPrincipal(name);
        if (aclConsole.deleteUserAcl(entry)) {
            Tuple2<Object, String> delUR = configConsole.deleteUser(name);
            if (!((boolean) delUR._1())) {
                return ResponseData.create().failed("用户权限删除成功，但是用户信息删除失败: " + delUR._2());
            }
        } else {
            return ResponseData.create().failed("删除用户权限失败");
        }

        return ResponseData.create().success();
    }

    @Override public ResponseData getAclDetailList(AclEntry entry) {
        List<AclBinding> aclBindingList = entry == null || entry.isNull() ? aclConsole.getAclList(null) : aclConsole.getAclList(entry);

        return ResponseData.create().data(new CounterList<>(aclBindingList.stream().map(x -> AclEntry.valueOf(x)).collect(Collectors.toList()))).success();
    }

    @Override public ResponseData getAclList(AclEntry entry) {
        List<AclBinding> aclBindingList = Collections.emptyList();
        try {
            aclBindingList = entry.isNull() ? aclConsole.getAclList(null) : aclConsole.getAclList(entry);
        }catch (Exception ex) {
            if (ex.getCause() instanceof SecurityDisabledException) {
                Throwable e = ex.getCause();
                log.info("SecurityDisabledException: {}", e.getMessage());
                Map<String, String> hint = new HashMap<>(2);
                hint.put("hint", "Security Disabled: " + e.getMessage());
                return ResponseData.create().data(hint).success();
            }
            throw new RuntimeException(ex.getCause());
        }
//        List<AclBinding> aclBindingList = entry.isNull() ? aclConsole.getAclList(null) : aclConsole.getAclList(entry);
        List<AclEntry> entryList = aclBindingList.stream().map(x -> AclEntry.valueOf(x)).collect(Collectors.toList());
        Map<String, List<AclEntry>> entryMap = entryList.stream().collect(Collectors.groupingBy(AclEntry::getPrincipal));
        Map<String, Object> resultMap = new HashMap<>();
        entryMap.forEach((k, v) -> {
            Map<String, List<AclEntry>> map = v.stream().collect(Collectors.groupingBy(e -> e.getResourceType() + "#" + e.getName()));
//            String username = SaslUtil.findUsername(ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().getProperty(SaslConfigs.SASL_JAAS_CONFIG));
//            if (k.equals(username)) {
//                Map<String, Object> map2 = new HashMap<>(map);
//                Map<String, Object> userMap = new HashMap<>();
//                userMap.put("role", "admin");
//                map2.put("USER", userMap);
//            }
            resultMap.put(k, map);
        });
//        if (entry.isNull() || StringUtils.isNotBlank(entry.getPrincipal())) {
//            Map<String, UserScramCredentialsDescription> detailList = configConsole.getUserDetailList(StringUtils.isNotBlank(entry.getPrincipal()) ? Collections.singletonList(entry.getPrincipal()) : null);
//
//            detailList.values().forEach(u -> {
//                if (!resultMap.containsKey(u.name()) && !u.credentialInfos().isEmpty()) {
//                    String username = SaslUtil.findUsername(ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().getProperty(SaslConfigs.SASL_JAAS_CONFIG));
//                    if (!u.name().equals(username)) {
//                        resultMap.put(u.name(), Collections.emptyMap());
//                    } else {
//                        Map<String, Object> map2 = new HashMap<>();
//                        Map<String, Object> userMap = new HashMap<>();
//                        userMap.put("role", "admin");
//                        map2.put("USER", userMap);
//                        resultMap.put(u.name(), map2);
//                    }
//                }
//            });
//        }

        return ResponseData.create().data(new CounterMap<>(resultMap)).success();
    }

    @Override public ResponseData deleteAcl(AclEntry entry) {
        return aclConsole.deleteAcl(entry) ? ResponseData.create().success() : ResponseData.create().failed();
    }

    private static void checkHostFormat(String host) {
        if (StringUtils.isBlank(host)) {
            throw new IllegalArgumentException("请输入主机，匹配所有主机请填写 *");
        }
        if (!host.contains("/")) {
            return;
        }
        String invalid = "CIDR 格式无效，请填写 IPv4 地址/前缀长度（0–32）或 IPv6 地址/前缀长度（0–128）";
        if (!host.matches("[0-9a-fA-F:.]+/[0-9]{1,3}")) {
            throw new IllegalArgumentException(invalid);
        }
        // 与 Kafka 4.4 的 AclControlManager 使用相同的 IPv4 / IPv6 解析器。
        try {
            CidrUtils.validate(host);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(invalid, ex);
        }
    }

    @Override public ResponseData validateHost(String host) {
        try {
            checkHostFormat(host);
            return ResponseData.create().data(host.contains("/") ? aclConsole.checkCidrSupport() : null).success();
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        } catch (KafkaException ex) {
            return ResponseData.create().failed("无法确认 metadata.version，" + KafkaAdminResults.reason(ex));
        }
    }

    @Override public ResponseData addAcl(AclEntry entry) {
        return createAcls(() -> {
            checkHostFormat(entry.getHost());
            aclConsole.addAcl(Collections.singletonList(entry.toAclBinding()));
        });
    }

    @Override public ResponseData addProducerAcl(AclEntry entry) {
        return createAcls(() -> aclConsole.addProducerAcl(entry));
    }

    @Override public ResponseData addConsumerAcl(AclEntry topic, AclEntry group) {
        return createAcls(() -> aclConsole.addConsumerAcl(topic, group));
    }

    private ResponseData createAcls(Runnable create) {
        try {
            create.run();
            return ResponseData.create().success();
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        } catch (KafkaException ex) {
            log.error("create ACL failed", ex);
            return ResponseData.create().failed("添加 ACL 失败，" + KafkaAdminResults.reason(ex));
        }
    }

    @Override public ResponseData deleteProducerAcl(AclEntry entry) {
        return aclConsole.deleteProducerAcl(entry) ? ResponseData.create().success() : ResponseData.create().failed();
    }

    @Override public ResponseData deleteConsumerAcl(AclEntry topic, AclEntry group) {
        return aclConsole.deleteConsumerAcl(topic, group) ? ResponseData.create().success() : ResponseData.create().failed();
    }

    @Override public ResponseData deleteUserAcl(AclEntry entry) {
        return aclConsole.deleteUserAcl(entry) ? ResponseData.create().success() : ResponseData.create().failed();
    }

    @Override public ResponseData getOperationList() {
        Set<String> operations = Arrays.stream(AclOperation.values()).filter(o -> o != AclOperation.ANY && o != AclOperation.UNKNOWN).map(AclOperation::name).collect(Collectors.toSet());
        return ResponseData.create().data(operations).success();
    }

    @Override public ResponseData getUserDetail(String username) {

        KafkaUserDetailVO vo = new KafkaUserDetailVO();
        vo.setUsername(username);
        Map<String, UserScramCredentialsDescription> detailList = configConsole.getUserDetailList(Collections.singletonList(username));
        if (!detailList.isEmpty() && detailList.containsKey(username)) {
            UserScramCredentialsDescription description = detailList.get(username);
            String credentialInfo = StringUtils.join(description.credentialInfos(), ";");
            vo.setCredentialInfos(credentialInfo);
        }
        Map<String, Object> param = new HashMap<>();
        param.put("username", username);
        param.put("cluster_info_id", ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId());
        List<KafkaUserDO> dos = kafkaUserMapper.selectByMap(param);
        if (dos.isEmpty()) {
            vo.setConsistencyDescription("Password is null.");
        } else {
            vo.setPassword(dos.stream().findFirst().get().getPassword());
            // check for consistency.
//            boolean consistent = configConsole.isPassConsistent(username, vo.getPassword());
//            vo.setConsistencyDescription(consistent ? "Consistent" : "Password is not consistent.");
            vo.setConsistencyDescription("Can not check password consistent.");
        }

        return ResponseData.create().data(vo).success();
    }

    @Override
    public ResponseData clearAcl(AclEntry entry) {
        log.info("Start clear acl, principal: {}", entry);
        return aclConsole.deleteUserAcl(entry) ? ResponseData.create().success() : ResponseData.create().failed("操作失败");
    }

    @Override
    public ResponseData getSaslScramUserList(AclEntry entry) {
        Map<String, Object> resultMap = new HashMap<>();
        if (entry.isNull() || StringUtils.isNotBlank(entry.getPrincipal())) {
            Map<String, UserScramCredentialsDescription> detailList = configConsole.getUserDetailList(StringUtils.isNotBlank(entry.getPrincipal()) ? Collections.singletonList(entry.getPrincipal()) : null);

            detailList.values().forEach(u -> {
                if (!resultMap.containsKey(u.name()) && !u.credentialInfos().isEmpty()) {
                    String username = SaslUtil.findUsername(ContextConfigHolder.CONTEXT_CONFIG.get().getProperties().getProperty(SaslConfigs.SASL_JAAS_CONFIG));
                    if (!u.name().equals(username)) {
                        resultMap.put(u.name(), Collections.emptyMap());
                    } else {
                        Map<String, Object> map2 = new HashMap<>();
                        Map<String, Object> userMap = new HashMap<>();
                        userMap.put("role", "admin");
                        map2.put("USER", userMap);
                        resultMap.put(u.name(), map2);
                    }
                }
            });
        }

        return ResponseData.create().data(new CounterMap<>(resultMap)).success();
    }

//    @Override public void afterSingletonsInstantiated() {
//        if (kafkaConfig.isEnableAcl() && kafkaConfig.isAdminCreate()) {
//            log.info("Start create admin user, username: {}, password: {}", kafkaConfig.getAdminUsername(), kafkaConfig.getAdminPassword());
//            boolean done = configConsole.addOrUpdateUserWithZK(kafkaConfig.getAdminUsername(), kafkaConfig.getAdminPassword());
//            if (!done) {
//                log.error("Create admin failed.");
//                throw new IllegalStateException();
//            }
//        }
//    }
}
