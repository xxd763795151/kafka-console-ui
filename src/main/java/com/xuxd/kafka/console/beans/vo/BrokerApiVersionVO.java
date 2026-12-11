package com.xuxd.kafka.console.beans.vo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import kafka.console.BrokerVersion;
import lombok.Data;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.message.ApiVersionsResponseData.ApiVersion;
import org.apache.kafka.common.protocol.ApiKeys;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2022-01-22 16:24:58
 **/
@Data
public class BrokerApiVersionVO {

    // Kafka 4.4 exposes unknown keys only in NodeApiVersions' text representation.
    private static final Pattern UNKNOWN_API = Pattern.compile("UNKNOWN\\((-?\\d+)\\): (-?\\d+)(?: to (-?\\d+))?");

    private int brokerId;

    private String host;

    private int supportNums;

    private int unSupportNums;

    private List<String> versionInfo;

    private List<ApiDetail> apiDetails;

    private String brokerVersion;

    public enum Status { USABLE, NOT_ADVERTISED, NODE_TOO_OLD, NODE_TOO_NEW, UNKNOWN_API }

    public record ApiDetail(short apiKey, String name, Short minVersion, Short maxVersion,
                            Short usableVersion, Status status) {
        private static ApiDetail from(ApiKeys key, NodeApiVersions versions) {
            ApiVersion range = versions.apiVersion(key);
            if (range == null) {
                return new ApiDetail(key.id, key.name, null, null, null, Status.NOT_ADVERTISED);
            }
            short min = range.minVersion();
            short max = range.maxVersion();
            if (max < key.oldestVersion()) {
                return new ApiDetail(key.id, key.name, min, max, null, Status.NODE_TOO_OLD);
            }
            if (min > key.latestVersion()) {
                return new ApiDetail(key.id, key.name, min, max, null, Status.NODE_TOO_NEW);
            }
            return new ApiDetail(key.id, key.name, min, max, versions.latestUsableVersion(key), Status.USABLE);
        }
    }

    public static BrokerApiVersionVO from(Node node, NodeApiVersions versions) {
        BrokerApiVersionVO result = new BrokerApiVersionVO();
        result.brokerId = node.id();
        result.host = node.host() + ":" + node.port();
        result.brokerVersion = BrokerVersion.guessBrokerVersion(versions);
        result.supportNums = versions.allSupportedApiVersions().size();

        String text = versions.toString(true);
        result.versionInfo = Arrays.asList(text.substring(1, text.length() - 2).split(","));
        EnumSet<ApiKeys> keys = EnumSet.copyOf(ApiKeys.clientApis());
        keys.addAll(versions.allSupportedApiVersions().keySet());
        result.apiDetails = new ArrayList<>();
        for (ApiKeys key : keys) {
            ApiDetail detail = ApiDetail.from(key, versions);
            result.apiDetails.add(detail);
            if (detail.status() == Status.NOT_ADVERTISED) {
                result.unSupportNums++;
            }
        }
        for (String line : result.versionInfo) {
            Matcher match = UNKNOWN_API.matcher(line.strip());
            if (match.matches()) {
                short min = Short.parseShort(match.group(2));
                short max = match.group(3) == null ? min : Short.parseShort(match.group(3));
                result.apiDetails.add(new ApiDetail(Short.parseShort(match.group(1)), "UNKNOWN", min, max,
                        null, Status.UNKNOWN_API));
            }
        }
        result.apiDetails.sort(Comparator.comparingInt(ApiDetail::apiKey));
        return result;
    }
}
