package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ClientMetricsService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.config.ConfigResource;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static org.apache.kafka.common.config.ConfigResource.Type.CLIENT_METRICS;

@Service
public class ClientMetricsServiceImpl extends KafkaConsole implements ClientMetricsService {
    private static final List<String> KEYS = List.of("match", "metrics", "interval.ms");
    private static final Set<String> SELECTORS = Set.of("client_id", "client_instance_id", "client_software_name",
            "client_software_version", "client_source_address", "client_source_port");

    public ClientMetricsServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public Subscriptions list() {
        var context = ContextConfigHolder.CONTEXT_CONFIG.get();
        return withAdminClient(admin -> {
            var resources = await(admin.listConfigResources(Set.of(CLIENT_METRICS),
                    withTimeoutMs(new ListConfigResourcesOptions())).all());
            var rows = new ArrayList<Subscription>();
            if (!resources.isEmpty()) {
                var configs = admin.describeConfigs(resources, withTimeoutMs(new DescribeConfigsOptions())).values();
                for (var resource : resources) {
                    try {
                        var current = overrides(await(configs.get(resource)));
                        rows.add(new Subscription(resource.name(), current,
                                current.isEmpty() ? "已无订阅配置，请刷新列表" : null));
                    } catch (KafkaException ex) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw ex;
                        }
                        rows.add(new Subscription(resource.name(), Map.of(), KafkaAdminResults.reason(ex)));
                    }
                }
                rows.sort(Comparator.comparing(Subscription::name));
            }
            return new Subscriptions(context.getClusterInfoId().toString(), context.getClusterName(), rows);
        });
    }

    @Override
    public void save(Change change) {
        validateTarget(change.connectionId(), change.name(), change.previous());
        if (change.match() == null || change.metrics() == null || change.intervalMs() == null) {
            throw new IllegalArgumentException("请提供完整的订阅配置，恢复默认请传空字符串");
        }
        var desired = new HashMap<String, String>();
        if (!change.match().isBlank()) {
            desired.put("match", validateMatch(change.match()));
        }
        if (!change.metrics().isBlank()) {
            var metrics = splitList(change.metrics(), "指标前缀");
            if (new HashSet<>(metrics).size() != metrics.size()) {
                throw new IllegalArgumentException("指标前缀不能重复");
            }
            desired.put("metrics", String.join(",", metrics));
        }
        String interval = change.intervalMs().trim();
        if (!interval.isEmpty()) {
            int ms = interval.matches("[0-9]{1,7}") ? Integer.parseInt(interval) : -1;
            if (ms < 100 || ms > 3_600_000) {
                throw new IllegalArgumentException("上报间隔须为 100 至 3600000 之间的整数（毫秒）");
            }
            desired.put("interval.ms", Integer.toString(ms));
        }
        if (desired.isEmpty()) {
            throw new IllegalArgumentException("请至少保留一项配置，移除全部配置请使用删除订阅");
        }
        apply(change.name(), change.previous(), desired);
    }

    @Override
    public void delete(Deletion deletion) {
        validateTarget(deletion.connectionId(), deletion.name(), deletion.previous());
        if (deletion.previous().isEmpty() || !deletion.name().equals(deletion.confirmation())) {
            throw new IllegalArgumentException("请核对待删除的订阅和确认名称");
        }
        apply(deletion.name(), deletion.previous(), Map.of());
    }

    private void validateTarget(String connectionId, String name, Map<String, String> previous) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        if (connection == null || !connection.toString().equals(connectionId)) {
            throw new IllegalArgumentException("当前集群连接已变化，请重新打开遥测订阅");
        }
        if (name == null || name.isBlank() || previous == null) {
            throw new IllegalArgumentException("请提供订阅名称和变更前的配置");
        }
    }

    private List<String> splitList(String value, String label) {
        var items = Arrays.stream(value.split(",", -1)).map(String::trim).toList();
        if (items.contains("")) {
            throw new IllegalArgumentException(label + "不能包含空项");
        }
        return items;
    }

    private String validateMatch(String match) {
        var selectors = new HashSet<String>();
        var conditions = splitList(match, "匹配条件");
        for (String condition : conditions) {
            String[] pair = condition.split("=", -1);
            String key = pair[0].trim();
            if (pair.length != 2 || !SELECTORS.contains(key) || pair[1].isBlank()) {
                throw new IllegalArgumentException("请用受支持的匹配字段和正则表达式填写条件，例如 client_id=orders-.*");
            }
            if (!selectors.add(key)) {
                throw new IllegalArgumentException("匹配字段不能重复：" + key);
            }
            try {
                Pattern.compile(pair[1].trim());
            } catch (PatternSyntaxException ex) {
                throw new IllegalArgumentException(key + " 的正则表达式无效");
            }
        }
        return String.join(",", conditions);
    }

    // 不存在的订阅也会返回默认值。仅动态覆盖项代表真实订阅，包括显式设置为默认值的项。
    private Map<String, String> overrides(Config config) {
        var values = new HashMap<String, String>();
        for (var entry : config.entries()) {
            if (entry.isDefault()) {
                continue;
            }
            if (entry.source() != ConfigEntry.ConfigSource.DYNAMIC_CLIENT_METRICS_CONFIG
                    || !KEYS.contains(entry.name()) || entry.value() == null) {
                throw new KafkaException("无法识别客户端遥测订阅配置");
            }
            values.put(entry.name(), entry.value());
        }
        return values;
    }

    private void apply(String name, Map<String, String> previous, Map<String, String> desired) {
        var resource = new ConfigResource(CLIENT_METRICS, name);
        withAdminClient(admin -> {
            var config = await(admin.describeConfigs(Set.of(resource), withTimeoutMs(new DescribeConfigsOptions()))
                    .values().get(resource));
            var current = overrides(config);
            if (!current.equals(previous)) {
                throw new IllegalArgumentException(previous.isEmpty() ? "同名订阅已存在，请刷新列表"
                        : "订阅已变化或已删除，请刷新列表后重试");
            }
            var ops = new ArrayList<AlterConfigOp>();
            for (String key : KEYS) {
                String value = desired.get(key);
                if (!Objects.equals(current.get(key), value)) {
                    ops.add(new AlterConfigOp(new ConfigEntry(key, value),
                            value == null ? AlterConfigOp.OpType.DELETE : AlterConfigOp.OpType.SET));
                }
            }
            if (ops.isEmpty()) {
                throw new IllegalArgumentException("订阅配置没有变化");
            }
            return await(admin.incrementalAlterConfigs(Map.of(resource, ops), withTimeoutMs(new AlterConfigsOptions())).all());
        });
    }
}
