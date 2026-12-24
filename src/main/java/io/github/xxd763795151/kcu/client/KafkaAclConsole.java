package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.AclEntry;
import io.github.xxd763795151.kcu.beans.dto.DelegationTokenTarget;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.Collection;
import java.util.List;
import java.util.OptionalLong;
import java.util.function.BiFunction;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.acl.*;
import org.apache.kafka.common.resource.ResourcePattern;
import org.apache.kafka.common.resource.ResourcePatternFilter;
import org.apache.kafka.common.resource.ResourceType;
import org.apache.kafka.common.security.auth.KafkaPrincipal;
import org.apache.kafka.common.security.token.delegation.DelegationToken;
import org.apache.kafka.common.security.token.delegation.TokenInformation;
import org.apache.kafka.server.common.MetadataVersion;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public class KafkaAclConsole extends KafkaConsole {
    private static final List<AclOperation> PRODUCER_OPERATIONS =
            List.of(AclOperation.CREATE, AclOperation.DESCRIBE, AclOperation.WRITE);

    public KafkaAclConsole(KafkaConfig config) {
        super(config);
    }

    public List<TokenInformation> describeDelegationTokens() {
        return withAdminClient(admin -> {
            // 不指定 owners 才能查询当前主体可见的所有令牌。列表中只返回元数据。
            var options = withTimeoutMs(new DescribeDelegationTokenOptions());
            return await(admin.describeDelegationToken(options).delegationTokens(), options.timeoutMs())
                    .stream().map(DelegationToken::tokenInfo).toList();
        });
    }

    public DelegationToken createDelegationToken(CreateDelegationTokenOptions options) {
        return withAdminClient(admin ->
                await(admin.createDelegationToken(withTimeoutMs(options)).delegationToken(), options.timeoutMs()));
    }

    public OptionalLong renewDelegationToken(KafkaPrincipal owner, DelegationTokenTarget target,
                                             RenewDelegationTokenOptions options) {
        return withVerifiedToken(owner, target, (admin, hmac) -> {
            var result = admin.renewDelegationToken(hmac, withTimeoutMs(options));
            return OptionalLong.of(await(result.expiryTimestamp(), options.timeoutMs()));
        });
    }

    public OptionalLong expireDelegationToken(KafkaPrincipal owner, DelegationTokenTarget target,
                                              ExpireDelegationTokenOptions options) {
        return withVerifiedToken(owner, target, (admin, hmac) -> {
            // 复查期间剩余时间可能缩短，不能让延迟失效反而延长令牌有效期。
            long delay = options.expiryTimePeriodMs();
            if (delay >= 0 && delay >= target.expiryTimestamp() - System.currentTimeMillis()) {
                return OptionalLong.empty();
            }
            var result = admin.expireDelegationToken(hmac, withTimeoutMs(options));
            return OptionalLong.of(await(result.expiryTimestamp(), options.timeoutMs()));
        });
    }

    private OptionalLong withVerifiedToken(KafkaPrincipal owner, DelegationTokenTarget target,
                                           BiFunction<Admin, byte[], OptionalLong> change) {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DescribeDelegationTokenOptions().owners(List.of(owner)));
            var tokens = await(admin.describeDelegationToken(options).delegationTokens(), options.timeoutMs());
            for (var token : tokens) {
                var info = token.tokenInfo();
                if (info.tokenId().equals(target.tokenId()) && info.owner().equals(owner)
                        && info.issueTimestamp() == target.issueTimestamp()
                        && info.expiryTimestamp() == target.expiryTimestamp()
                        && info.maxTimestamp() == target.maxTimestamp()) {
                    return change.apply(admin, token.hmac());
                }
            }
            return OptionalLong.empty();
        });
    }

    public List<AclBinding> getAclList(AclEntry entry) {
        var filter = entry == null || entry.isNull() ? AclBindingFilter.ANY : queryFilter(entry);
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DescribeAclsOptions());
            return List.copyOf(await(admin.describeAcls(filter, options).values(), options.timeoutMs()));
        });
    }

    private static AclBindingFilter queryFilter(AclEntry entry) {
        var filter = entry.toAclBindingFilter();
        var pattern = filter.patternFilter();
        var type = pattern.resourceType() == ResourceType.UNKNOWN ? ResourceType.ANY : pattern.resourceType();
        String name = ResourcePattern.WILDCARD_RESOURCE.equals(pattern.name()) ? null : pattern.name();
        String principal = filter.entryFilter().principal();
        if (StringUtils.isBlank(entry.getPrincipal()) || KafkaPrincipal.ANONYMOUS.toString().equalsIgnoreCase(principal)) {
            principal = null;
        }
        String host = entry.getHost() == null ? null : filter.entryFilter().host();
        return new AclBindingFilter(new ResourcePatternFilter(type, name, pattern.patternType()),
                new AccessControlEntryFilter(principal, host, AclOperation.ANY, AclPermissionType.ANY));
    }

    public String checkCidrSupport() {
        return withAdminClient(this::requireCidrSupport);
    }

    private String requireCidrSupport(Admin admin) {
        var options = withTimeoutMs(new DescribeFeaturesOptions());
        var metadata = await(admin.describeFeatures(options).featureMetadata(), options.timeoutMs());
        var version = metadata.finalizedFeatures().get(MetadataVersion.FEATURE_NAME);
        var minimum = MetadataVersion.IBP_4_4_IV1;
        String requirement = "CIDR 主机需要 metadata.version ≥ " + minimum.version();
        if (metadata.finalizedFeaturesEpoch().isEmpty() || version == null) {
            throw new IllegalArgumentException(requirement + "，集群未报告生效级别");
        }
        short level = version.maxVersionLevel();
        String current = "级别 " + level;
        for (var candidate : MetadataVersion.values()) {
            if (candidate.featureLevel() == level) {
                current = candidate.version();
                break;
            }
        }
        if (level < minimum.featureLevel()) {
            throw new IllegalArgumentException(requirement + "，当前为 " + current);
        }
        return current;
    }

    public void addAcl(List<AclBinding> acls) {
        withAdminClient(admin -> {
            if (acls.stream().anyMatch(acl -> acl.entry().host().contains("/"))) {
                requireCidrSupport(admin);
            }
            var options = withTimeoutMs(new CreateAclsOptions());
            return await(admin.createAcls(acls, options).all(), options.timeoutMs());
        });
    }

    public void addProducerAcl(AclEntry entry) {
        var binding = entry.toAclBinding();
        addAcl(PRODUCER_OPERATIONS.stream().map(op -> allow(binding, ResourceType.TOPIC, op)).toList());
    }

    public void addConsumerAcl(AclEntry topic, AclEntry group) {
        addAcl(List.of(allow(topic.toAclBinding(), ResourceType.TOPIC, AclOperation.READ),
                allow(group.toAclBinding(), ResourceType.GROUP, AclOperation.READ)));
    }

    private static AclBinding allow(AclBinding binding, ResourceType type, AclOperation operation) {
        var pattern = binding.pattern();
        var entry = binding.entry();
        return new AclBinding(new ResourcePattern(type, pattern.name(), pattern.patternType()),
                new AccessControlEntry(entry.principal(), entry.host(), operation, AclPermissionType.ALLOW));
    }

    public boolean deleteAcl(AclEntry entry) {
        return deleteAcl(List.of(entry.toAclBindingFilter()));
    }

    public boolean deleteUserAcl(AclEntry entry) {
        var filter = entry.toAclBindingFilter();
        var pattern = new ResourcePatternFilter(ResourceType.ANY, null, filter.patternFilter().patternType());
        var access = new AccessControlEntryFilter(filter.entryFilter().principal(), null,
                AclOperation.ANY, AclPermissionType.ANY);
        return deleteAcl(List.of(new AclBindingFilter(pattern, access)));
    }

    public boolean deleteProducerAcl(AclEntry entry) {
        var filter = entry.toAclBindingFilter();
        return deleteAcl(PRODUCER_OPERATIONS.stream().map(op -> deletion(filter, ResourceType.TOPIC, op)).toList());
    }

    public boolean deleteConsumerAcl(AclEntry topic, AclEntry group) {
        return deleteAcl(List.of(deletion(topic.toAclBindingFilter(), ResourceType.TOPIC, AclOperation.READ),
                deletion(group.toAclBindingFilter(), ResourceType.GROUP, AclOperation.READ)));
    }

    private static AclBindingFilter deletion(AclBindingFilter filter, ResourceType type, AclOperation operation) {
        var pattern = filter.patternFilter();
        var entry = filter.entryFilter();
        return new AclBindingFilter(new ResourcePatternFilter(type, pattern.name(), pattern.patternType()),
                new AccessControlEntryFilter(entry.principal(), entry.host(), operation, AclPermissionType.ANY));
    }

    private boolean deleteAcl(Collection<AclBindingFilter> filters) {
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DeleteAclsOptions());
            try {
                await(admin.deleteAcls(filters, options).all(), options.timeoutMs());
                return true;
            } catch (KafkaException ex) {
                return false;
            }
        });
    }
}
