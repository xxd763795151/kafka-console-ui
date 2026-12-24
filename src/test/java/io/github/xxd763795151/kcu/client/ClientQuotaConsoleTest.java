package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AlterClientQuotaDTO;
import io.github.xxd763795151.kcu.beans.vo.ClientQuotaEntityVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.ClientQuotaServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.quota.*;
import org.apache.kafka.server.config.QuotaConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

import static org.apache.kafka.common.quota.ClientQuotaEntity.CLIENT_ID;
import static org.apache.kafka.common.quota.ClientQuotaEntity.USER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClientQuotaConsoleTest {
    private final Admin admin = mock(Admin.class);
    private final ClientQuotaConsole console = new ClientQuotaConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) { return operation.apply(admin); }
    };
    private final ClientQuotaServiceImpl service = new ClientQuotaServiceImpl(console);

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setRequestTimeoutMs(2500);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void testGetClientQuotasConfigs() {
        var filter = ClientQuotaFilter.containsOnly(List.of(ClientQuotaFilterComponent.ofEntity(USER, "user1"),
                ClientQuotaFilterComponent.ofEntity(CLIENT_ID, "clientA")));
        var entity = new ClientQuotaEntity(Map.of(USER, "user1", CLIENT_ID, "clientA"));
        var quotas = Map.of(entity, Map.of(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, 1024.0));
        var result = mock(DescribeClientQuotasResult.class);
        when(admin.describeClientQuotas(eq(filter), argThat(opts -> opts.timeoutMs() == 2500))).thenReturn(result);
        when(result.entities()).thenReturn(KafkaFuture.completedFuture(quotas));

        assertEquals(quotas, console.getClientQuotasConfigs(List.of(USER, CLIENT_ID), List.of("user1", "clientA")));
    }

    @Test void testAlterClientQuotasConfigs() {
        var result = mock(AlterClientQuotasResult.class);
        when(admin.alterClientQuotas(anyCollection(), any(AlterClientQuotasOptions.class))).thenReturn(result);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));

        Map<String, String> bothDefaults = new HashMap<>();
        bothDefaults.put(USER, null);
        bothDefaults.put(CLIENT_ID, null);
        List<Map<String, String>> expectedEntities = List.of(Map.of(USER, "user-test"), Collections.singletonMap(USER, null),
                Collections.singletonMap(CLIENT_ID, null), Map.of(CLIENT_ID, "clientA"), bothDefaults);
        for (var entity : expectedEntities) {
            var types = List.copyOf(entity.keySet());
            var names = types.stream().map(type -> Objects.toString(entity.get(type), "")).toList();
            var request = new AlterClientQuotaDTO();
            request.setTypes(types);
            request.setType(types.size() == 2 ? "user&client-id" : types.get(0));
            request.setNames(names);
            request.setProducerRate("1024000000");
            assertEquals(0, service.alterClientQuotaConfigs(request).getCode());
        }

        ArgumentCaptor<Collection<ClientQuotaAlteration>> requests = ArgumentCaptor.captor();
        verify(admin, times(expectedEntities.size())).alterClientQuotas(requests.capture(),
                argThat(opts -> !opts.validateOnly() && opts.timeoutMs() == 2500));
        for (int i = 0; i < expectedEntities.size(); i++) {
            var changes = List.copyOf(requests.getAllValues().get(i));
            assertEquals(1, changes.size());
            var change = changes.get(0);
            assertEquals(expectedEntities.get(i), change.entity().entries());
            var ops = List.copyOf(change.ops());
            assertEquals(1, ops.size());
            assertEquals(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, ops.get(0).key());
            assertEquals(1024000000.0, ops.get(0).value());
        }
    }

    @Test void missingDefaultAndNamedEntitiesHaveDifferentFilters() {
        var result = mock(DescribeClientQuotasResult.class);
        when(admin.describeClientQuotas(any(), any())).thenReturn(result);
        when(result.entities()).thenReturn(KafkaFuture.completedFuture(Map.of()));
        assertEquals(List.of(), service.getClientQuotaConfigs(List.of(USER, CLIENT_ID), null).getData());
        verify(admin).describeClientQuotas(eq(ClientQuotaFilter.containsOnly(List.of(
                ClientQuotaFilterComponent.ofEntityType(USER), ClientQuotaFilterComponent.ofEntityType(CLIENT_ID)))), any());
        assertEquals(List.of(), service.getClientQuotaConfigs(List.of(USER), List.of("")).getData());
        verify(admin).describeClientQuotas(eq(ClientQuotaFilter.containsOnly(List.of(
                ClientQuotaFilterComponent.ofDefaultEntity(USER)))), any());
        service.getClientQuotaConfigs(List.of(USER, CLIENT_ID), List.of("alice"));
        verify(admin).describeClientQuotas(eq(ClientQuotaFilter.containsOnly(List.of(
                ClientQuotaFilterComponent.ofEntity(USER, "alice"), ClientQuotaFilterComponent.ofEntityType(CLIENT_ID)))), any());
    }

    @Test void clientOnlyFilterIsAppliedByKafkaAndRateFieldsKeepTheirUnits() {
        var result = mock(DescribeClientQuotasResult.class);
        var filter = ClientQuotaFilter.containsOnly(List.of(ClientQuotaFilterComponent.ofEntityType(USER),
                ClientQuotaFilterComponent.ofEntity(CLIENT_ID, "clientA")));
        when(admin.describeClientQuotas(eq(filter), any())).thenReturn(result);
        var entity = new ClientQuotaEntity(Map.of(USER, "alice", CLIENT_ID, "clientA"));
        when(result.entities()).thenReturn(KafkaFuture.completedFuture(Map.of(entity, Map.of(
                QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, 1024.0, QuotaConfig.REQUEST_PERCENTAGE_OVERRIDE_CONFIG, 3.5))));
        var response = service.getClientQuotaConfigs(List.of(USER, CLIENT_ID), List.of("", "clientA"));
        var row = (ClientQuotaEntityVO) ((List<?>) response.getData()).get(0);
        assertEquals("alice", row.getUser());
        assertEquals("clientA", row.getClient());
        assertEquals("1.0 KB", row.getProducerRate());
        assertEquals("", row.getConsumerRate());
        assertEquals("3.5", row.getRequestPercentage());
    }

    @Test void editsAndRemovalsUseOneRequestEvenWithRepeatedFormFields() {
        var result = mock(AlterClientQuotasResult.class);
        when(admin.alterClientQuotas(anyCollection(), any())).thenReturn(result);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        var request = new AlterClientQuotaDTO();
        request.setType("user&client-id");
        request.setTypes(List.of(USER, CLIENT_ID, USER, CLIENT_ID));
        request.setNames(List.of("alice", "app", "alice", "app"));
        request.setConsumerRate("2048.9");
        request.setDeleteConfigs(List.of("producerRate"));
        assertEquals(0, service.alterClientQuotaConfigs(request).getCode());
        ArgumentCaptor<Collection<ClientQuotaAlteration>> changes = ArgumentCaptor.captor();
        verify(admin).alterClientQuotas(changes.capture(), any());
        var alteration = changes.getValue().iterator().next();
        assertEquals(Map.of(USER, "alice", CLIENT_ID, "app"), alteration.entity().entries());
        var ops = List.copyOf(alteration.ops());
        assertEquals(2, ops.size());
        assertEquals(QuotaConfig.CONSUMER_BYTE_RATE_OVERRIDE_CONFIG, ops.get(0).key());
        assertEquals(2048.0, ops.get(0).value());
        assertEquals(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, ops.get(1).key());
        assertNull(ops.get(1).value());
        verifyNoMoreInteractions(admin);
    }

    @Test void malformedEditsNeverSendPartialChanges() {
        var request = new AlterClientQuotaDTO();
        request.setType(USER);
        request.setTypes(List.of(USER));
        request.setNames(List.of("alice"));
        request.setProducerRate("128");
        request.setConsumerRate("NaN");
        assertEquals(ResponseData.FAILED_CODE, service.alterClientQuotaConfigs(request).getCode());
        request.setConsumerRate(null);
        request.setDeleteConfigs(List.of("unknown"));
        assertEquals(ResponseData.FAILED_CODE, service.alterClientQuotaConfigs(request).getCode());
        verifyNoInteractions(admin);
    }

    @Test void authorizationFailureIsNotAnEmptyQuotaList() {
        when(admin.describeClientQuotas(any(), any())).thenThrow(new ClusterAuthorizationException("denied"));
        var response = service.getClientQuotaConfigs(List.of(USER), List.of());
        assertEquals(ResponseData.FAILED_CODE, response.getCode());
        assertEquals("Kafka 拒绝授权", response.getMsg());
        assertNull(response.getData());
    }
}
