package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AlterClientQuotaDTO;
import io.github.xxd763795151.kcu.beans.vo.ClientQuotaEntityVO;
import io.github.xxd763795151.kcu.service.ClientQuotaService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import io.github.xxd763795151.kcu.client.ClientQuotaConsole;
import org.apache.commons.lang3.StringUtils;
import org.apache.kafka.common.KafkaException;
import org.springframework.stereotype.Service;

import static org.apache.kafka.common.quota.ClientQuotaEntity.*;
import static org.apache.kafka.server.config.QuotaConfig.*;

/**
 * @author 晓东哥哥
 */
@Service
public class ClientQuotaServiceImpl implements ClientQuotaService {

    private static final Map<String, List<String>> ENTITY_TYPES = Map.of(
            USER, List.of(USER), CLIENT_ID, List.of(CLIENT_ID), IP, List.of(IP),
            "user&client-id", List.of(USER, CLIENT_ID));
    private static final Map<String, String> CONFIG_NAMES = Map.of(
            "producerRate", PRODUCER_BYTE_RATE_OVERRIDE_CONFIG,
            "consumerRate", CONSUMER_BYTE_RATE_OVERRIDE_CONFIG,
            "requestPercentage", REQUEST_PERCENTAGE_OVERRIDE_CONFIG);

    private final ClientQuotaConsole clientQuotaConsole;

    public ClientQuotaServiceImpl(ClientQuotaConsole clientQuotaConsole) {
        this.clientQuotaConsole = clientQuotaConsole;
    }

    @Override
    public ResponseData getClientQuotaConfigs(List<String> types, List<String> names) {
        if (types == null || (!ENTITY_TYPES.containsValue(types) && !List.of(CLIENT_ID, USER).equals(types))
                || (names != null && names.size() > types.size())) {
            return ResponseData.create().failed("types illegal.");
        }
        var filters = names == null ? new ArrayList<String>() : new ArrayList<>(names);
        // 联合查询只填 Client ID 时，页面在用户名位置传空串，匹配所有用户。
        if (filters.size() == 2 && USER.equals(types.get(0))
                && StringUtils.isBlank(filters.get(0)) && StringUtils.isNotBlank(filters.get(1))) {
            filters.set(0, null);
        }
        try {
            var quotas = clientQuotaConsole.getClientQuotasConfigs(types, filters);
            var rows = quotas.entrySet().stream()
                    .map(entry -> ClientQuotaEntityVO.from(entry.getKey(), entry.getValue())).toList();
            return ResponseData.create().data(rows).success();
        } catch (KafkaException ex) {
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }
    }

    @Override
    public ResponseData alterClientQuotaConfigs(AlterClientQuotaDTO request) {
        var changes = new LinkedHashMap<String, Double>();
        try {
            addRate(changes, PRODUCER_BYTE_RATE_OVERRIDE_CONFIG, request.getProducerRate());
            addRate(changes, CONSUMER_BYTE_RATE_OVERRIDE_CONFIG, request.getConsumerRate());
            addRate(changes, REQUEST_PERCENTAGE_OVERRIDE_CONFIG, request.getRequestPercentage());
        } catch (NumberFormatException ex) {
            return ResponseData.create().failed("配额必须是有效数字");
        }
        if (request.getDeleteConfigs() != null) {
            for (var field : request.getDeleteConfigs()) {
                if (field == null || !CONFIG_NAMES.containsKey(field)) {
                    return ResponseData.create().failed("未知的配额项");
                }
                changes.put(CONFIG_NAMES.get(field), null);
            }
        }
        return applyChanges(request, changes);
    }

    private static void addRate(Map<String, Double> changes, String key, String value) {
        if (StringUtils.isNotEmpty(value)) {
            double rate = Double.parseDouble(value);
            if (!Double.isFinite(rate)) {
                throw new NumberFormatException();
            }
            changes.put(key, Math.floor(rate));
        }
    }

    @Override
    public ResponseData deleteClientQuotaConfigs(AlterClientQuotaDTO request) {
        var changes = new LinkedHashMap<String, Double>();
        CONFIG_NAMES.values().forEach(key -> changes.put(key, null));
        return applyChanges(request, changes);
    }

    private ResponseData applyChanges(AlterClientQuotaDTO request, Map<String, Double> changes) {
        if (request.getType() == null || !ENTITY_TYPES.containsKey(request.getType())) {
            return ResponseData.create().failed("Unknown type.");
        }
        if (changes.isEmpty()) {
            return ResponseData.create().failed("请至少指定一项配额");
        }
        var entity = new LinkedHashMap<String, String>();
        for (String type : ENTITY_TYPES.get(request.getType())) {
            int index = request.getTypes() == null ? -1 : request.getTypes().indexOf(type);
            if (index < 0) {
                return ResponseData.create().failed("Does not contain the type：" + type);
            }
            var names = request.getNames();
            String name = names != null && index < names.size() ? names.get(index) : "";
            if (name == null) {
                return ResponseData.create().failed("配额实体名称不能为 null");
            }
            entity.put(type, name.isEmpty() ? null : name);
        }
        try {
            clientQuotaConsole.alterQuotaConfigs(entity, changes);
            return ResponseData.create().success();
        } catch (KafkaException ex) {
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }
    }
}
