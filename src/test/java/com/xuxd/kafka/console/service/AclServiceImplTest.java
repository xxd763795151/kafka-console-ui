package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.AclEntry;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dto.AddAuthDTO;
import com.xuxd.kafka.console.beans.dto.ConsumerAuthDTO;
import com.xuxd.kafka.console.beans.dto.CreateDelegationTokenDTO;
import com.xuxd.kafka.console.beans.dto.ProducerAuthDTO;
import com.xuxd.kafka.console.beans.vo.DelegationTokenVO;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.config.ContextConfigHolder;
import com.xuxd.kafka.console.config.KafkaConfig;
import com.xuxd.kafka.console.exception.UnAuthorizedException;
import com.xuxd.kafka.console.service.impl.AclServiceImpl;
import kafka.console.KafkaAclConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.DelegationTokenAuthorizationException;
import org.apache.kafka.common.errors.DelegationTokenDisabledException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnsupportedByAuthenticationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.common.security.auth.KafkaPrincipal;
import org.apache.kafka.common.security.token.delegation.DelegationToken;
import org.apache.kafka.common.security.token.delegation.TokenInformation;
import org.apache.kafka.server.common.MetadataVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import scala.Function1;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AclServiceImplTest {
    private static final String CIDR = "2001:db8::/32";
    private final Admin admin = mock(Admin.class);
    private final KafkaAclConsole console = new KafkaAclConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function1<Admin, T> operation) {
            return operation.apply(admin);
        }
    };
    private final ClusterRoleRelationService clusterRoles = mock();
    private final AclService service = new AclServiceImpl(mock(), console, mock(), clusterRoles);

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(31L);
        context.setRequestTimeoutMs(2300);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void tokenQueryChecksTheSelectedClusterBeforeOpeningAdmin() {
        doThrow(new UnAuthorizedException("denied")).when(clusterRoles).requireClusterAccess(31L);
        assertThrows(UnAuthorizedException.class, service::getDelegationTokens);
        assertThrows(UnAuthorizedException.class, () -> service.createDelegationToken(
                new CreateDelegationTokenDTO("31", "", List.of(), "")));
        verifyNoInteractions(admin);
    }

    @Test void createsTokenForCurrentPrincipalUsingBrokerDefaults() {
        var user = new KafkaPrincipal("User", "current");
        var info = new TokenInformation("id", user, user, List.of(), 1, 200, 100);
        var result = mock(CreateDelegationTokenResult.class);
        when(admin.createDelegationToken(any())).thenReturn(result);
        when(result.delegationToken()).thenReturn(KafkaFuture.completedFuture(
                new DelegationToken(info, new byte[]{1, 2, 3, 4})));

        var response = service.createDelegationToken(new CreateDelegationTokenDTO("31", "", List.of(), ""));
        assertEquals(ResponseData.SUCCESS_CODE, response.getCode());
        assertEquals(DelegationTokenVO.from(info), response.getData().token());
        assertEquals("AQIDBA==", response.getData().hmac());
        assertFalse(response.toString().contains("AQIDBA=="));
        var json = JsonMapper.builder().build().writeValueAsString(response);
        assertTrue(json.contains("\"hmac\":\"AQIDBA==\""));
        verify(admin).createDelegationToken(argThat(o -> o.owner().isEmpty() && o.renewers().isEmpty()
                && o.maxLifetimeMs() == -1 && o.timeoutMs() == 2300));
        verifyNoMoreInteractions(admin);
    }

    @Test void forwardsOwnerRenewersAndExactLifetimeAndReturnsBrokerTimes() {
        var owner = new KafkaPrincipal("User", "orders:west");
        var renewers = List.of(new KafkaPrincipal("User", "ops"), new KafkaPrincipal("User", "CN=backup,O=org"));
        var info = new TokenInformation("id", owner, new KafkaPrincipal("User", "admin"), renewers, 10, 500, 310);
        var result = mock(CreateDelegationTokenResult.class);
        when(admin.createDelegationToken(any())).thenReturn(result);
        when(result.delegationToken()).thenReturn(KafkaFuture.completedFuture(new DelegationToken(info, new byte[]{1})));
        var response = service.createDelegationToken(new CreateDelegationTokenDTO("31", "User:orders:west",
                List.of("User:ops", "User:CN=backup,O=org"), "9007199254740993"));
        assertEquals(DelegationTokenVO.from(info), response.getData().token());
        verify(admin).createDelegationToken(argThat(o -> o.owner().orElseThrow().equals(owner)
                && o.renewers().equals(renewers) && o.maxLifetimeMs() == 9007199254740993L));
    }

    @Test void refusesWrongClusterIncompleteRequestInvalidPrincipalsAndInvalidLifetimesBeforeCreation() {
        var invalid = new ArrayList<>(List.of(
                new CreateDelegationTokenDTO("30", "", List.of(), ""),
                new CreateDelegationTokenDTO("31", null, List.of(), ""),
                new CreateDelegationTokenDTO("31", "", null, ""),
                new CreateDelegationTokenDTO("31", "", List.of("Group:ops"), ""),
                new CreateDelegationTokenDTO("31", "", Arrays.asList("User:ops", null), ""),
                new CreateDelegationTokenDTO("31", "", List.of("User:ops", "User:ops"), "")));
        for (String owner : List.of(" ", ":alice", "alice", "User:", "User: alice", "User:a\nb")) {
            invalid.add(new CreateDelegationTokenDTO("31", owner, List.of(), ""));
        }
        for (String lifetime : Arrays.asList(null, "0", "-1", "1.5", "12e3", "9223372036854775808")) {
            invalid.add(new CreateDelegationTokenDTO("31", "", List.of(), lifetime));
        }
        invalid.forEach(request -> assertEquals(ResponseData.FAILED_CODE, service.createDelegationToken(request).getCode()));
        verifyNoInteractions(admin);
    }

    @Test void createFailuresNeverReturnSensitiveDetailsAndTimeoutWarnsAgainstRetry() {
        var result = mock(CreateDelegationTokenResult.class);
        when(admin.createDelegationToken(any())).thenReturn(result);
        var request = new CreateDelegationTokenDTO("31", "User:other", List.of(), "");
        String sensitive = "private-error-details";
        Map<Exception, String> failures = Map.of(
                new DelegationTokenDisabledException(sensitive), "未启用",
                new UnsupportedByAuthenticationException(sensitive), "当前连接不允许",
                new DelegationTokenAuthorizationException(sensitive), "CREATE_TOKENS",
                new UnsupportedVersionException(sensitive), "不支持",
                new TimeoutException(sensitive), "避免重复申请");
        failures.forEach((cause, expected) -> {
            var future = new KafkaFutureImpl<DelegationToken>();
            future.completeExceptionally(cause);
            when(result.delegationToken()).thenReturn(future);
            var response = service.createDelegationToken(request);
            assertEquals(ResponseData.FAILED_CODE, response.getCode());
            assertNull(response.getData());
            assertTrue(response.getMsg().contains(expected));
            assertFalse(response.getMsg().contains(sensitive));
        });
        verify(admin, times(failures.size())).createDelegationToken(any());
    }

    @Test void visibleTokensUseConnectionTimeoutAndNoOwnerRestriction() {
        var result = mock(DescribeDelegationTokenResult.class);
        when(admin.describeDelegationToken(any())).thenReturn(result);
        when(result.delegationTokens()).thenReturn(KafkaFuture.completedFuture(List.of()));
        var response = service.getDelegationTokens();
        assertEquals(ResponseData.SUCCESS_CODE, response.getCode());
        assertEquals(List.of(), response.getData());
        verify(admin).describeDelegationToken(argThat(o -> o.owners() == null && o.timeoutMs() == 2300));
        verifyNoMoreInteractions(admin);
    }

    @Test void tokenResponseContainsOnlyMetadataAndSortsByExpiry() {
        var owner = new KafkaPrincipal("User", "alice");
        var requester = new KafkaPrincipal("User", "admin");
        var renewer = new KafkaPrincipal("User", "ops:west");
        var current = new TokenInformation("recent", owner, requester, List.of(renewer), 12, 400, 300);
        var legacy = new TokenInformation("older", owner, new KafkaPrincipal("", ""), List.of(), 0, 500, 200);
        var token = mock(DelegationToken.class);
        when(token.tokenInfo()).thenReturn(current);
        var result = mock(DescribeDelegationTokenResult.class);
        when(admin.describeDelegationToken(any())).thenReturn(result);
        when(result.delegationTokens()).thenReturn(KafkaFuture.completedFuture(List.of(
                token, new DelegationToken(legacy, new byte[]{1, 2, 3, 4}))));

        var response = service.getDelegationTokens();
        assertEquals(List.of(
                new DelegationTokenVO("older", "User:alice", null, List.of(), 0, 200, 500),
                new DelegationTokenVO("recent", "User:alice", "User:admin", List.of("User:ops:west"), 12, 300, 400)
        ), response.getData());
        verify(token, only()).tokenInfo();
        var json = JsonMapper.builder().build().writeValueAsString(response);
        assertFalse(json.toLowerCase(Locale.ROOT).contains("hmac"));
        assertFalse(json.contains("AQIDBA=="));
    }

    @Test void tokenFailuresAreDistinctAndNeverEchoKafkaMessages() {
        var result = mock(DescribeDelegationTokenResult.class);
        when(admin.describeDelegationToken(any())).thenReturn(result);
        String sensitive = "private-error-details";
        Map<Exception, String> failures = Map.of(
                new DelegationTokenDisabledException(sensitive), "未启用",
                new UnsupportedByAuthenticationException(sensitive), "当前连接不允许",
                new DelegationTokenAuthorizationException(sensitive), "拒绝查询",
                new UnsupportedVersionException(sensitive), "不支持",
                new TimeoutException(sensitive), "超时");
        failures.forEach((cause, expected) -> {
            var future = new KafkaFutureImpl<List<DelegationToken>>();
            future.completeExceptionally(cause);
            when(result.delegationTokens()).thenReturn(future);
            var response = service.getDelegationTokens();
            assertEquals(ResponseData.FAILED_CODE, response.getCode());
            assertNull(response.getData());
            assertTrue(response.getMsg().contains(expected));
            assertFalse(response.getMsg().contains(sensitive));
        });
    }

    @Test void invalidHostNeverReachesKafkaOrFallsBackToWildcard() {
        for (String host : Arrays.asList(null, "", "  ", "*/0", "example.com/24", "10.0.0/8", "256.0.0.0/8",
                "192.0.2.0/33", "192.0.2.0/", "10.0.0.0/8/8", "::/129", "2001::db8::/32", "::/-1", "::/+1",
                " /0", "2001:db8::/64 ")) {
            assertEquals(ResponseData.FAILED_CODE, service.validateHost(host).getCode(), host);
            assertEquals(ResponseData.FAILED_CODE, service.addAcl(entry(host)).getCode(), host);
        }
        verifyNoInteractions(admin);
    }

    @Test void ordinaryHostsPreserveLiteralValuesWithoutFeatureQueries() {
        assertEquals("*", new AddAuthDTO().toAclEntry().getHost());
        for (String host : List.of("*", "192.0.2.1", "2001:db8::1", "example.com")) {
            var entry = entry(host);
            expectCreate(entry.toAclBinding());
            assertEquals(0, service.validateHost(host).getCode());
            assertEquals(0, service.addAcl(entry).getCode());
        }
        verify(admin, never()).describeFeatures(any());
    }

    @Test void producerAndConsumerShortcutsKeepWildcardHosts() {
        var result = mock(CreateAclsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.createAcls(argThat(acls -> acls.stream().allMatch(a -> a.entry().host().equals("*"))),
                argThat(options -> options.timeoutMs() == 2300))).thenReturn(result);
        var producer = new ProducerAuthDTO();
        producer.setTopic("orders");
        producer.setUsername("reader");
        var consumer = new ConsumerAuthDTO();
        consumer.setTopic("orders");
        consumer.setGroupId("group");
        consumer.setUsername("reader");
        assertEquals(0, service.addProducerAcl(producer.toEntry()).getCode());
        assertEquals(0, service.addConsumerAcl(consumer.toTopicEntry(), consumer.toGroupEntry()).getCode());
        verify(admin, never()).describeFeatures(any());
    }

    @Test void cidrAtMinimumVersionPreservesAddressPrefixAndDenyRule() {
        reportVersion(MetadataVersion.IBP_4_4_IV1.featureLevel());
        assertEquals("4.4-IV1", service.validateHost(CIDR).getData());
        verify(admin, never()).createAcls(anyCollection(), any());
        for (String host : List.of("0.0.0.0/0", "192.0.2.19/24", "192.0.2.1/32", "::/0", CIDR, "::1/128")) {
            var entry = entry(host);
            expectCreate(entry.toAclBinding());
            assertEquals(0, service.addAcl(entry).getCode(), host);
        }
    }

    @Test void submissionChecksFinalizedVersionAgainAndIgnoresBrokerMaximum() {
        var metadata = reportVersion(MetadataVersion.IBP_4_4_IV2.featureLevel());
        assertEquals("4.4-IV2", service.validateHost(CIDR).getData());
        short old = MetadataVersion.IBP_4_4_IV0.featureLevel();
        when(metadata.finalizedFeatures()).thenReturn(Map.of("metadata.version", new FinalizedVersionRange(old, old)));
        when(metadata.supportedFeatures()).thenReturn(Map.of("metadata.version", new SupportedVersionRange(old, (short) 33)));
        var rejected = service.addAcl(entry(CIDR));
        assertEquals(ResponseData.FAILED_CODE, rejected.getCode());
        assertTrue(rejected.getMsg().contains("4.4-IV1"));
        assertTrue(rejected.getMsg().contains("4.4-IV0"));
        verify(admin, never()).createAcls(anyCollection(), any());
    }

    @Test void missingEpochOrVersionCannotAuthorizeCidr() {
        var metadata = reportVersion(MetadataVersion.IBP_4_4_IV1.featureLevel());
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.empty());
        assertTrue(service.addAcl(entry(CIDR)).getMsg().contains("未报告"));
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.of(7L));
        when(metadata.finalizedFeatures()).thenReturn(Map.of());
        assertTrue(service.validateHost(CIDR).getMsg().contains("未报告"));
        assertTrue(service.addAcl(entry(CIDR)).getMsg().contains("未报告"));
        verify(admin, never()).createAcls(anyCollection(), any());
    }

    @Test void featureQueryFailureBlocksCidrWithReason() {
        var result = mock(DescribeFeaturesResult.class);
        when(admin.describeFeatures(any())).thenReturn(result);
        var denied = new KafkaFutureImpl<FeatureMetadata>();
        denied.completeExceptionally(new ClusterAuthorizationException("denied"));
        var timeout = new KafkaFutureImpl<FeatureMetadata>();
        timeout.completeExceptionally(new TimeoutException("timeout"));
        when(result.featureMetadata()).thenReturn(denied, timeout);
        assertTrue(service.validateHost(CIDR).getMsg().contains("拒绝授权"));
        assertTrue(service.addAcl(entry(CIDR)).getMsg().contains("请求超时"));
        verify(admin, never()).createAcls(anyCollection(), any());
    }

    @Test void higherUnknownLevelIsComparedNumerically() {
        reportVersion((short) 99);
        assertEquals("级别 99", service.validateHost(CIDR).getData());
        expectCreate(entry(CIDR).toAclBinding());
        assertEquals(0, service.addAcl(entry(CIDR)).getCode());
    }

    @Test void deletingCidrMatchesExactHostWithoutFeatureCheck() {
        var binding = entry(CIDR).toAclBinding();
        var deleted = mock(DeleteAclsResult.class);
        when(admin.deleteAcls(Collections.singleton(binding.toFilter()))).thenReturn(deleted);
        when(deleted.all()).thenReturn(KafkaFuture.completedFuture(List.of(binding)));
        assertEquals(0, service.deleteAcl(AclEntry.valueOf(binding)).getCode());
        verify(admin, never()).describeFeatures(any());
    }

    private FeatureMetadata reportVersion(short level) {
        var metadata = mock(FeatureMetadata.class);
        when(metadata.finalizedFeaturesEpoch()).thenReturn(Optional.of(6L));
        when(metadata.finalizedFeatures()).thenReturn(Map.of("metadata.version", new FinalizedVersionRange(level, level)));
        var result = mock(DescribeFeaturesResult.class);
        when(result.featureMetadata()).thenReturn(KafkaFuture.completedFuture(metadata));
        when(admin.describeFeatures(argThat(options -> options.timeoutMs() == 2300))).thenReturn(result);
        return metadata;
    }

    private void expectCreate(AclBinding binding) {
        var result = mock(CreateAclsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.createAcls(eq(List.of(binding)), argThat(options -> options.timeoutMs() == 2300))).thenReturn(result);
    }

    private static AclEntry entry(String host) {
        var request = new AddAuthDTO();
        request.setResourceType("TOPIC");
        request.setResourceName("orders");
        request.setUsername("reader");
        request.setOperation("READ");
        request.setPermissionType("DENY");
        request.setHost(host);
        return request.toAclEntry();
    }
}
