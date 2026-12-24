package io.github.xxd763795151.kcu.service;

import java.util.List;
import java.util.Map;

public interface ClientMetricsService {
    record Subscription(String name, Map<String, String> overrides, String error) {}
    record Subscriptions(String connectionId, String clusterName, List<Subscription> items) {}

    // 新建时 previous 为空，编辑时传回读取到的覆盖项。表单字段用空串表示恢复默认。
    record Change(String connectionId, String name, Map<String, String> previous,
                  String match, String metrics, String intervalMs) {}
    record Deletion(String connectionId, String name, Map<String, String> previous, String confirmation) {}

    Subscriptions list();

    void save(Change change);

    void delete(Deletion deletion);
}
