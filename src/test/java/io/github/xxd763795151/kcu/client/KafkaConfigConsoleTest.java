package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.dao.KafkaUserMapper;
import io.github.xxd763795151.kcu.schedule.KafkaAclSchedule;
import io.github.xxd763795151.kcu.service.impl.AclServiceImpl;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.apache.kafka.clients.admin.ScramMechanism.SCRAM_SHA_256;
import static org.apache.kafka.clients.admin.ScramMechanism.SCRAM_SHA_512;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class KafkaConfigConsoleTest {
    private final Admin admin = mock();
    private final ContextConfig context = new ContextConfig();
    private final AtomicInteger acquisitions = new AtomicInteger();
    private final KafkaConfigConsole console = new KafkaConfigConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            acquisitions.incrementAndGet();
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        context.setClusterInfoId(12L);
        context.setRequestTimeoutMs(2300);
        context.getProperties().setProperty("security.protocol", "SASL_PLAINTEXT");
        context.getProperties().setProperty("sasl.mechanism", "SCRAM-SHA-256");
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    private void stubAlterations() {
        var result = mock(AlterUserScramCredentialsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.alterUserScramCredentials(anyList(), argThat(opts -> opts.timeoutMs() == 2300))).thenReturn(result);
    }

    @Test void upsertsConfiguredMechanismsAndPreservesPasswordBytes() {
        stubAlterations();
        context.getProperties().setProperty("sasl.mechanism", "SCRAM-SHA-256,SCRAM-SHA-512");
        String password = " 密码-abc ";
        console.addOrUpdateUser("alice", password);
        ArgumentCaptor<List<UserScramCredentialAlteration>> changes = ArgumentCaptor.captor();
        verify(admin).alterUserScramCredentials(changes.capture(), any());
        assertEquals(2, changes.getValue().size());
        var mechanisms = List.of(SCRAM_SHA_256, SCRAM_SHA_512);
        for (int i = 0; i < mechanisms.size(); i++) {
            var item = assertInstanceOf(UserScramCredentialUpsertion.class, changes.getValue().get(i));
            assertEquals("alice", item.user());
            assertEquals(mechanisms.get(i), item.credentialInfo().mechanism());
            assertEquals(4096, item.credentialInfo().iterations());
            assertArrayEquals(password.getBytes(StandardCharsets.UTF_8), item.password());
        }
    }

    @Test void deleteReadsOnlyTargetAndRemovesAllItsMechanismsWithTheSameAdmin() {
        stubAlterations();
        var result = mock(DescribeUserScramCredentialsResult.class);
        var user = new UserScramCredentialsDescription("alice", List.of(
                new ScramCredentialInfo(SCRAM_SHA_256, 4096), new ScramCredentialInfo(SCRAM_SHA_512, 8192)));
        when(result.all()).thenReturn(KafkaFuture.completedFuture(Map.of("alice", user)));
        when(admin.describeUserScramCredentials(eq(List.of("alice")), argThat(opts -> opts.timeoutMs() == 2300)))
                .thenReturn(result);
        console.deleteUser("alice");
        assertEquals(1, acquisitions.get());
        ArgumentCaptor<List<UserScramCredentialAlteration>> changes = ArgumentCaptor.captor();
        verify(admin).alterUserScramCredentials(changes.capture(), any());
        assertEquals(List.of(SCRAM_SHA_256, SCRAM_SHA_512), changes.getValue().stream().map(change -> {
            assertEquals("alice", change.user());
            return assertInstanceOf(UserScramCredentialDeletion.class, change).mechanism();
        }).toList());
    }

    @Test void missingUserDoesNotSendAnEmptyAlteration() {
        var result = mock(DescribeUserScramCredentialsResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        when(admin.describeUserScramCredentials(eq(List.of("missing")), any())).thenReturn(result);
        console.deleteUser("missing");
        verify(admin, never()).alterUserScramCredentials(anyList(), any());
    }

    @Test void timeoutStopsScheduledCleanupBeforeAnyDatabaseDeletion() {
        var result = mock(DescribeUserScramCredentialsResult.class);
        when(admin.describeUserScramCredentials(isNull(), any())).thenReturn(result);
        when(result.all()).thenReturn(new KafkaFutureImpl<>());
        var record = new ClusterInfoDO();
        record.setId(12L);
        context.getProperties().setProperty("request.timeout.ms", "10");
        record.setProperties(ConvertUtil.toJsonString(context.getProperties()));
        var users = mock(KafkaUserMapper.class);
        var clusters = mock(ClusterInfoMapper.class);
        when(clusters.selectList(any())).thenReturn(List.of(record));
        var task = new KafkaAclSchedule(provider(users), provider(console), provider(clusters));
        assertThrows(TimeoutException.class, task::clearDirtyKafkaUser);
        verifyNoInteractions(users);
        assertNull(ContextConfigHolder.CONTEXT_CONFIG.get());
    }

    @Test void rejectedUpsertDoesNotWriteH2OrExposePassword(CapturedOutput output) {
        var users = mock(KafkaUserMapper.class);
        var service = new AclServiceImpl(console, mock(), provider(users), mock());
        String secret = "test-scram-password";
        when(admin.alterUserScramCredentials(anyList(), any())).thenThrow(new ClusterAuthorizationException(secret));
        var response = service.addOrUpdateUser("alice", secret);
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertEquals("Kafka 拒绝授权", response.getMsg());
        assertFalse(output.getAll().contains(secret));
        verifyNoInteractions(users);
    }

    @Test void reportsSuccessfulAclDeletionWhenCredentialRemovalFails() {
        var acls = mock(KafkaAclConsole.class);
        when(acls.deleteUserAcl(any())).thenReturn(true);
        when(admin.describeUserScramCredentials(anyList(), any())).thenThrow(new TimeoutException("timeout"));
        var service = new AclServiceImpl(console, acls, mock(), mock());
        var response = service.deleteUserAndAuth("alice");
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertTrue(response.getMsg().contains("用户权限删除成功"));
        assertTrue(response.getMsg().contains("Kafka 请求超时"));
    }

    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock();
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
