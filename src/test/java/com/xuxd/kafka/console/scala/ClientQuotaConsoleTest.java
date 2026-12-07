package com.xuxd.kafka.console.scala;

import com.xuxd.kafka.console.config.KafkaConfig;
import kafka.console.ClientQuotaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.quota.*;
import org.apache.kafka.server.config.QuotaConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import scala.Function1;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.apache.kafka.common.quota.ClientQuotaEntity.CLIENT_ID;
import static org.apache.kafka.common.quota.ClientQuotaEntity.USER;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClientQuotaConsoleTest {
    private final Admin admin = mock(Admin.class);
    private final ClientQuotaConsole console = new ClientQuotaConsole(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function1<Admin, T> operation) { return operation.apply(admin); }
    };

    @Test void testGetClientQuotasConfigs() {
        var filter = ClientQuotaFilter.containsOnly(List.of(ClientQuotaFilterComponent.ofEntity(USER, "user1"),
                ClientQuotaFilterComponent.ofEntity(CLIENT_ID, "clientA")));
        var entity = new ClientQuotaEntity(Map.of(USER, "user1", CLIENT_ID, "clientA"));
        var quotas = Map.of(entity, Map.of(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, 1024.0));
        var result = mock(DescribeClientQuotasResult.class);
        when(admin.describeClientQuotas(filter)).thenReturn(result);
        when(result.entities()).thenReturn(KafkaFuture.completedFuture(quotas));

        assertEquals(quotas, console.getClientQuotasConfigs(List.of(USER, CLIENT_ID), List.of("user1", "clientA")));
    }

    @Test void testAlterClientQuotasConfigs() {
        var result = mock(AlterClientQuotasResult.class);
        when(admin.alterClientQuotas(anyCollection(), any(AlterClientQuotasOptions.class))).thenReturn(result);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));

        var quota = Map.of(QuotaConfig.PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, "1024000000");
        Map<String, String> bothDefaults = new HashMap<>();
        bothDefaults.put(USER, null);
        bothDefaults.put(CLIENT_ID, null);
        List<Map<String, String>> expectedEntities = List.of(Map.of(USER, "user-test"), Collections.singletonMap(USER, null),
                Collections.singletonMap(CLIENT_ID, null), Map.of(CLIENT_ID, "clientA"), bothDefaults);
        for (var entity : expectedEntities) {
            var types = List.copyOf(entity.keySet());
            var names = types.stream().map(type -> Objects.toString(entity.get(type), "")).toList();
            assertEquals(true, console.addQuotaConfigs(types, names, quota)._1());
        }

        ArgumentCaptor<Collection<ClientQuotaAlteration>> requests = ArgumentCaptor.captor();
        verify(admin, times(expectedEntities.size())).alterClientQuotas(requests.capture(), argThat(opts -> !opts.validateOnly()));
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
}
