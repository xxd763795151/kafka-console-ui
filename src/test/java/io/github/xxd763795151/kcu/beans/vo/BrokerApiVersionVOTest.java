package io.github.xxd763795151.kcu.beans.vo;

import io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO.ApiDetail;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.message.ApiVersionsResponseData.ApiVersion;
import org.apache.kafka.common.protocol.ApiKeys;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import static io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class BrokerApiVersionVOTest {
    @Test
    void preservesAdvertisedRangesAndSeparatesUnusableApisFromMissingOnes() {
        var versions = new NodeApiVersions(List.of(
                range(2000, 2, 5), range(2001, 0, 0),
                range(ApiKeys.FETCH.id, 0, ApiKeys.FETCH.oldestVersion() - 1),
                range(ApiKeys.METADATA.id, 100, 110),
                range(ApiKeys.API_VERSIONS.id, 0, 0),
                range(ApiKeys.PRODUCE.id, 0, ApiKeys.PRODUCE.latestVersion() + 1)), List.of());

        var broker = BrokerApiVersionVO.from(new Node(1, "localhost", 9092), versions);
        var rows = broker.getApiDetails().stream().collect(Collectors.toMap(ApiDetail::apiKey, Function.identity()));
        assertEquals(new ApiDetail(ApiKeys.PRODUCE.id, "Produce", (short) 0,
                (short) (ApiKeys.PRODUCE.latestVersion() + 1), ApiKeys.PRODUCE.latestVersion(), USABLE),
                rows.get(ApiKeys.PRODUCE.id));
        assertEquals((short) 0, rows.get(ApiKeys.API_VERSIONS.id).usableVersion());
        assertEquals(NODE_TOO_OLD, rows.get(ApiKeys.FETCH.id).status());
        assertEquals(NODE_TOO_NEW, rows.get(ApiKeys.METADATA.id).status());
        assertEquals(NOT_ADVERTISED, rows.get(ApiKeys.LIST_OFFSETS.id).status());
        assertNull(rows.get(ApiKeys.LIST_OFFSETS.id).minVersion());
        assertEquals(new ApiDetail((short) 2000, "UNKNOWN", (short) 2, (short) 5, null, UNKNOWN_API),
                rows.get((short) 2000));
        assertEquals((short) 0, rows.get((short) 2001).maxVersion());
        assertEquals(rows.keySet().stream().sorted().toList(),
                broker.getApiDetails().stream().map(ApiDetail::apiKey).toList());

        assertEquals(4, broker.getSupportNums());
        assertEquals(ApiKeys.clientApis().size() - 4, broker.getUnSupportNums());
        String original = versions.toString(true);
        assertEquals(Arrays.asList(original.substring(1, original.length() - 2).split(",")), broker.getVersionInfo());
    }

    private static ApiVersion range(int key, int min, int max) {
        return new ApiVersion().setApiKey((short) key).setMinVersion((short) min).setMaxVersion((short) max);
    }
}
