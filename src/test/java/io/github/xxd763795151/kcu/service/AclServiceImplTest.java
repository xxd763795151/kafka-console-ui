package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.AclEntry;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AddAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.ConsumerAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.CreateDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.ExpireDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.ProducerAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.RenewDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.vo.DelegationTokenVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.service.impl.AclServiceImpl;
import io.github.xxd763795151.kcu.client.KafkaAclConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclBindingFilter;
import org.apache.kafka.common.errors.SecurityDisabledException;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.DelegationTokenAuthorizationException;
import org.apache.kafka.common.errors.DelegationTokenDisabledException;
import org.apache.kafka.common.errors.DelegationTokenExpiredException;
import org.apache.kafka.common.errors.DelegationTokenNotFoundException;
import org.apache.kafka.common.errors.DelegationTokenOwnerMismatchException;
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
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AclServiceImplTest {
    private static final String CIDR = "2001:db8::/32";
    private final Admin admin = mock(Admin.class);
    private final KafkaAclConsole console = new KafkaAclConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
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
        assertThrows(UnAuthorizedException.class, () -> service.renewDelegationToken(renewal("")));
        assertThrows(UnAuthorizedException.class, () -> service.expireDelegationToken(expiration("IMMEDIATE", "", "target")));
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

    private static RenewDelegationTokenDTO renewal(String duration) {
        return new RenewDelegationTokenDTO("31", "target", "User:orders:west", 10L, 300L, 500L, duration);
    }

    private static DelegationToken targetToken() {
        var owner = new KafkaPrincipal("User", "orders:west");
        return new DelegationToken(new TokenInformation("target", owner, owner, List.of(), 10, 500, 300),
                new byte[]{1, 2, 3, 4});
    }

    private DescribeDelegationTokenResult describeTokens(DelegationToken... tokens) {
        var result = mock(DescribeDelegationTokenResult.class);
        when(admin.describeDelegationToken(any())).thenReturn(result);
        when(result.delegationTokens()).thenReturn(KafkaFuture.completedFuture(List.of(tokens)));
        return result;
    }

    @Test void renewsOnlyTheConfirmedTokenAndReturnsTheBrokerExpiryWithoutSecrets() {
        var target = targetToken();
        var owner = target.tokenInfo().owner();
        var other = new DelegationToken(new TokenInformation("other", owner, owner, List.of(), 10, 500, 300),
                new byte[]{5, 6});
        describeTokens(other, target);
        var result = mock(RenewDelegationTokenResult.class);
        when(admin.renewDelegationToken(eq(target.hmac()), any())).thenReturn(result);
        when(result.expiryTimestamp()).thenReturn(KafkaFuture.completedFuture(429L));

        var response = service.renewDelegationToken(renewal(""));
        assertEquals(ResponseData.SUCCESS_CODE, response.getCode());
        assertEquals(429L, response.getData());
        var json = JsonMapper.builder().build().writeValueAsString(response);
        assertFalse(json.contains("hmac"));
        assertFalse(json.contains(target.hmacAsBase64String()));
        verify(admin).describeDelegationToken(argThat(o -> o.owners().equals(List.of(owner)) && o.timeoutMs() == 2300));
        verify(admin).renewDelegationToken(eq(target.hmac()), argThat(o ->
                o.renewTimePeriodMs() == -1 && o.timeoutMs() == 2300));
        verifyNoMoreInteractions(admin);
    }

    @Test void preservesLongRenewalPeriodAndReportsTheCappedBrokerTime() {
        describeTokens(targetToken());
        var result = mock(RenewDelegationTokenResult.class);
        when(admin.renewDelegationToken(any(), any())).thenReturn(result);
        when(result.expiryTimestamp()).thenReturn(KafkaFuture.completedFuture(500L));
        assertEquals(500L, service.renewDelegationToken(renewal("9007199254740993")).getData());
        verify(admin).renewDelegationToken(any(), argThat(o -> o.renewTimePeriodMs() == 9007199254740993L));
    }

    @Test void rejectsIncompleteOrInvalidRenewalBeforeOpeningAdmin() {
        var invalid = new ArrayList<>(List.of(
                new RenewDelegationTokenDTO("32", "target", "User:orders:west", 10L, 300L, 500L, ""),
                new RenewDelegationTokenDTO("31", " ", "User:alice", 10L, 300L, 500L, ""),
                new RenewDelegationTokenDTO("31", "target", null, 10L, 300L, 500L, ""),
                new RenewDelegationTokenDTO("31", "target", "User:alice", null, 300L, 500L, ""),
                new RenewDelegationTokenDTO("31", "target", "User:alice", 10L, null, 500L, ""),
                new RenewDelegationTokenDTO("31", "target", "User:alice", 10L, 300L, null, ""),
                new RenewDelegationTokenDTO("31", "target", "User:alice", 10L, 501L, 500L, "")));
        for (String value : Arrays.asList(null, " ", "0", "-1", "+1", "0.5", "1e6", "9223372036854775808")) {
            invalid.add(renewal(value));
        }
        invalid.forEach(request -> assertEquals(ResponseData.FAILED_CODE, service.renewDelegationToken(request).getCode()));
        verifyNoInteractions(admin);
    }

    @Test void missingOrChangedTokenNeverReachesRenewal() {
        describeTokens();
        assertEquals(ResponseData.FAILED_CODE, service.renewDelegationToken(renewal("")).getCode());
        var owner = targetToken().tokenInfo().owner();
        describeTokens(
                new DelegationToken(new TokenInformation("other", owner, owner, List.of(), 10, 500, 300), null),
                new DelegationToken(new TokenInformation("target", KafkaPrincipal.ANONYMOUS, owner, List.of(), 10, 500, 300), null),
                new DelegationToken(new TokenInformation("target", owner, owner, List.of(), 11, 500, 300), null),
                new DelegationToken(new TokenInformation("target", owner, owner, List.of(), 10, 501, 300), null),
                new DelegationToken(new TokenInformation("target", owner, owner, List.of(), 10, 500, 301), null));
        assertTrue(service.renewDelegationToken(renewal("100")).getMsg().contains("刷新"));
        verify(admin, never()).renewDelegationToken(any(), any());
    }

    @Test void renewalLookupFailureDoesNotWriteOrDiscloseKafkaDetails() {
        var result = describeTokens();
        var future = new KafkaFutureImpl<List<DelegationToken>>();
        future.completeExceptionally(new DelegationTokenAuthorizationException("private-error-details"));
        when(result.delegationTokens()).thenReturn(future);
        var response = service.renewDelegationToken(renewal(""));
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertEquals("Kafka 拒绝授权", response.getMsg());
        verify(admin, never()).renewDelegationToken(any(), any());
    }

    @Test void renewalReportsRacesAndAmbiguousOutcomesWithoutEchoingKafkaMessages() {
        describeTokens(targetToken());
        var result = mock(RenewDelegationTokenResult.class);
        when(admin.renewDelegationToken(any(), any())).thenReturn(result);
        String sensitive = targetToken().hmacAsBase64String();
        Map<Exception, String> failures = Map.of(
                new DelegationTokenDisabledException(sensitive), "未启用",
                new UnsupportedByAuthenticationException(sensitive), "不允许续期",
                new DelegationTokenOwnerMismatchException(sensitive), "所有者或指定续期人",
                new DelegationTokenExpiredException(sensitive), "已过期",
                new DelegationTokenNotFoundException(sensitive), "不存在",
                new TimeoutException(sensitive), "避免重复续期",
                new org.apache.kafka.common.KafkaException(sensitive), "未能确认");
        failures.forEach((cause, expected) -> {
            var future = new KafkaFutureImpl<Long>();
            future.completeExceptionally(cause);
            when(result.expiryTimestamp()).thenReturn(future);
            var response = service.renewDelegationToken(renewal(""));
            assertEquals(ResponseData.FAILED_CODE, response.getCode());
            assertNull(response.getData());
            assertTrue(response.getMsg().contains(expected));
            assertFalse(response.toString().contains(sensitive));
        });
        verify(admin, times(failures.size())).renewDelegationToken(any(), any());
    }

    private static ExpireDelegationTokenDTO expiration(String mode, String duration, String confirmation) {
        return new ExpireDelegationTokenDTO("31", "target", "User:orders:west", 10L, 300L, 500L,
                mode, duration, confirmation);
    }

    @Test void immediateExpirationUsesOnlyTheConfirmedTokenAndReturnsNoSecret() {
        var token = targetToken();
        var owner = token.tokenInfo().owner();
        var other = new DelegationToken(new TokenInformation("other", owner, owner, List.of(), 10, 500, 300),
                new byte[]{5, 6});
        describeTokens(other, token);
        var result = mock(ExpireDelegationTokenResult.class);
        when(admin.expireDelegationToken(eq(token.hmac()), any())).thenReturn(result);
        when(result.expiryTimestamp()).thenReturn(KafkaFuture.completedFuture(199L));

        var response = service.expireDelegationToken(expiration("IMMEDIATE", "", "target"));
        assertEquals(ResponseData.SUCCESS_CODE, response.getCode());
        assertEquals(199L, response.getData());
        var json = JsonMapper.builder().build().writeValueAsString(response);
        assertFalse(json.contains("hmac"));
        assertFalse(json.contains(token.hmacAsBase64String()));
        verify(admin).describeDelegationToken(argThat(o -> o.owners().equals(List.of(owner)) && o.timeoutMs() == 2300));
        verify(admin).expireDelegationToken(eq(token.hmac()), argThat(o -> o.expiryTimePeriodMs() == -1 && o.timeoutMs() == 2300));
        verifyNoMoreInteractions(admin);
    }

    @Test void delayedExpirationForwardsPositiveMsAndReturnsControllerTime() {
        var owner = targetToken().tokenInfo().owner();
        long now = System.currentTimeMillis();
        var token = new DelegationToken(new TokenInformation("target", owner, owner, List.of(),
                now, now + 120000, now + 60000), new byte[]{4, 5});
        describeTokens(token);
        var result = mock(ExpireDelegationTokenResult.class);
        when(admin.expireDelegationToken(eq(token.hmac()), any())).thenReturn(result);
        when(result.expiryTimestamp()).thenReturn(KafkaFuture.completedFuture(now + 30025));
        var request = new ExpireDelegationTokenDTO("31", "target", owner.toString(), now, now + 60000,
                now + 120000, "DELAYED", "30000", null);
        assertEquals(now + 30025, service.expireDelegationToken(request).getData());
        verify(admin).expireDelegationToken(eq(token.hmac()), argThat(o -> o.expiryTimePeriodMs() == 30000 && o.timeoutMs() == 2300));
        verify(admin, never()).renewDelegationToken(any(), any());
    }

    @Test void invalidModeOrMissingConfirmationCannotDefaultToImmediateExpiration() {
        var invalid = new ArrayList<>(List.of(
                expiration(null, "", "target"), expiration("", "", "target"), expiration("OTHER", "", "target"),
                expiration("IMMEDIATE", null, "target"), expiration("IMMEDIATE", "100", "target"),
                expiration("IMMEDIATE", "-1", "target"), expiration("IMMEDIATE", "", "other"),
                expiration("IMMEDIATE", "", null), expiration("IMMEDIATE", "", "target "),
                new ExpireDelegationTokenDTO("32", "target", "User:alice", 1L, 3L, 5L, "IMMEDIATE", "", "target"),
                new ExpireDelegationTokenDTO("31", "target", "User:alice", 1L, null, 5L, "IMMEDIATE", "", "target")));
        invalid.forEach(r -> assertEquals(ResponseData.FAILED_CODE, service.expireDelegationToken(r).getCode()));
        verifyNoInteractions(admin);
    }

    @Test void delayedExpirationRejectsEmptyNonPositiveOverflowAndExtension() {
        long expiry = System.currentTimeMillis() + 300000;
        for (String delay : Arrays.asList(null, "", " ", "0", "-1", "+1", "1.5", "1e3", "9223372036854775808",
                "9223372036854775807", "300000", "300001")) {
            var request = new ExpireDelegationTokenDTO("31", "target", "User:orders:west", 10L, expiry,
                    expiry + 500000, "DELAYED", delay, null);
            assertEquals(ResponseData.FAILED_CODE, service.expireDelegationToken(request).getCode(), delay);
        }
        assertTrue(service.expireDelegationToken(expiration("DELAYED", "1", "")).getMsg().contains("剩余有效期"));
        verifyNoInteractions(admin);
    }

    @Test void changedOrInvisibleTokenCannotBeRemoved() {
        var request = expiration("IMMEDIATE", "", "target");
        describeTokens();
        assertTrue(service.expireDelegationToken(request).getMsg().contains("刷新"));
        var owner = targetToken().tokenInfo().owner();
        describeTokens(new DelegationToken(new TokenInformation("target", owner, owner, List.of(), 10, 500, 301), null));
        assertTrue(service.expireDelegationToken(request).getMsg().contains("刷新"));
        verify(admin, never()).expireDelegationToken(any(), any());
    }

    @Test void expirationErrorsAreSanitizedAndTimeoutDoesNotRetry() {
        describeTokens(targetToken());
        var result = mock(ExpireDelegationTokenResult.class);
        when(admin.expireDelegationToken(any(), any())).thenReturn(result);
        var sensitive = targetToken().hmacAsBase64String();
        Map<Exception, String> errors = Map.of(
                new DelegationTokenOwnerMismatchException(sensitive), "所有者或指定续期人",
                new DelegationTokenNotFoundException(sensitive), "不存在",
                new DelegationTokenExpiredException(sensitive), "已过期",
                new TimeoutException(sensitive), "刷新列表");
        errors.forEach((error, reason) -> {
            var failed = new KafkaFutureImpl<Long>();
            failed.completeExceptionally(error);
            when(result.expiryTimestamp()).thenReturn(failed);
            var response = service.expireDelegationToken(expiration("IMMEDIATE", "", "target"));
            assertEquals(ResponseData.FAILED_CODE, response.getCode());
            assertNull(response.getData());
            assertTrue(response.getMsg().contains(reason));
            assertFalse(response.toString().contains(sensitive));
        });
        verify(admin, times(errors.size())).expireDelegationToken(any(), any());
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

    @Test void disabledAuthorizerKeepsThePageHintWithoutEchoingBrokerDetails() {
        var result = mock(DescribeAclsResult.class);
        when(admin.describeAcls(eq(AclBindingFilter.ANY), argThat(o -> o.timeoutMs() == 2300))).thenReturn(result);
        var failed = new KafkaFutureImpl<Collection<AclBinding>>();
        failed.completeExceptionally(new SecurityDisabledException("private-broker-details"));
        when(result.values()).thenReturn(failed);
        var response = service.getAclList(new AclEntry());
        assertEquals(ResponseData.SUCCESS_CODE, response.getCode());
        var hint = assertInstanceOf(Map.class, response.getData()).get("hint").toString();
        assertTrue(hint.contains("Security Disabled"));
        assertFalse(hint.contains("private-broker-details"));
    }

    @Test void deletingCidrMatchesExactHostWithoutFeatureCheck() {
        var binding = entry(CIDR).toAclBinding();
        var deleted = mock(DeleteAclsResult.class);
        when(admin.deleteAcls(eq(List.of(binding.toFilter())), argThat(o -> o.timeoutMs() == 2300))).thenReturn(deleted);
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
