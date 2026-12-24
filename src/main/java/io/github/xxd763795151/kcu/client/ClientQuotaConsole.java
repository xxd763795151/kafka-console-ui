package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.AlterClientQuotasOptions;
import org.apache.kafka.clients.admin.DescribeClientQuotasOptions;
import org.apache.kafka.common.quota.ClientQuotaAlteration;
import org.apache.kafka.common.quota.ClientQuotaEntity;
import org.apache.kafka.common.quota.ClientQuotaFilter;
import org.apache.kafka.common.quota.ClientQuotaFilterComponent;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;

public class ClientQuotaConsole extends KafkaConsole {
    public ClientQuotaConsole(KafkaConfig config) {
        super(config);
    }

    public Map<ClientQuotaEntity, Map<String, Double>> getClientQuotasConfigs(List<String> types, List<String> names) {
        var components = new ArrayList<ClientQuotaFilterComponent>();
        for (int i = 0; i < types.size(); i++) {
            String type = types.get(i);
            String name = i < names.size() ? names.get(i) : null;
            if (name == null) {
                components.add(ClientQuotaFilterComponent.ofEntityType(type));
            } else if (name.isEmpty()) {
                components.add(ClientQuotaFilterComponent.ofDefaultEntity(type));
            } else {
                components.add(ClientQuotaFilterComponent.ofEntity(type, name));
            }
        }
        var filter = ClientQuotaFilter.containsOnly(components);
        return withAdminClient(admin -> {
            var options = withTimeoutMs(new DescribeClientQuotasOptions());
            return await(admin.describeClientQuotas(filter, options).entities(), options.timeoutMs());
        });
    }

    public void alterQuotaConfigs(Map<String, String> entity, Map<String, Double> changes) {
        // Kafka 用 null 表示默认实体名或删除某一项配额。同一实体的增删放在一次请求中。
        var ops = changes.entrySet().stream()
                .map(entry -> new ClientQuotaAlteration.Op(entry.getKey(), entry.getValue())).toList();
        var alteration = new ClientQuotaAlteration(new ClientQuotaEntity(entity), ops);
        withAdminClient(admin -> {
            var options = withTimeoutMs(new AlterClientQuotasOptions().validateOnly(false));
            return await(admin.alterClientQuotas(List.of(alteration), options).all(), options.timeoutMs());
        });
    }
}
