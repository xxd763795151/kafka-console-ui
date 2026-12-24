package io.github.xxd763795151.kcu.client;

import java.util.List;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.server.common.MetadataVersion;

public record BrokerVersion(int apiVersion, String brokerVersion) {

    // 没有 metadata.version 的旧 Broker 按支持的最大 API ID 估算版本。
    private static final List<BrokerVersion> VERSIONS = List.of(
            new BrokerVersion(33, "0.11"),
            new BrokerVersion(37, "1.0"),
            new BrokerVersion(42, "1.1"),
            new BrokerVersion(43, "2.2"),
            new BrokerVersion(44, "2.3"),
            new BrokerVersion(47, "2.4~2.5"),
            new BrokerVersion(49, "2.6"),
            new BrokerVersion(57, "2.7"),
            new BrokerVersion(64, "2.8"),
            new BrokerVersion(67, "3.0~3.4"),
            new BrokerVersion(68, "3.5~3.6"),
            new BrokerVersion(74, "3.7"),
            new BrokerVersion(75, "3.8"));

    public static String guessBrokerVersion(NodeApiVersions versions) {
        var supported = versions.supportedFeatures().get(MetadataVersion.FEATURE_NAME);
        if (supported != null && supported.max() >= MetadataVersion.MINIMUM_VERSION.featureLevel()) {
            var latest = MetadataVersion.latestTesting();
            if (supported.max() > latest.featureLevel()) {
                return "> " + latest.shortVersion();
            }
            return MetadataVersion.fromFeatureLevel(supported.max()).shortVersion();
        }

        var highest = versions.allSupportedApiVersions().keySet().stream().mapToInt(key -> key.id).max();
        if (highest.isEmpty()) {
            return "unknown";
        }
        if (highest.getAsInt() < VERSIONS.get(0).apiVersion()) {
            return "< " + VERSIONS.get(0).brokerVersion();
        }
        for (var version : VERSIONS) {
            if (highest.getAsInt() <= version.apiVersion()) {
                return version.brokerVersion();
            }
        }
        return "> " + VERSIONS.get(VERSIONS.size() - 1).brokerVersion();
    }
}
