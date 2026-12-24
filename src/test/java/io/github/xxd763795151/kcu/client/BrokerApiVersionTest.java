package io.github.xxd763795151.kcu.client;

import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeClusterResult;
import org.apache.kafka.clients.admin.DescribeFeaturesOptions;
import org.apache.kafka.clients.admin.internals.InternalDescribeFeaturesResult;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.common.message.ApiVersionsResponseData.ApiVersion;
import org.apache.kafka.common.message.ApiVersionsResponseData.SupportedFeatureKey;
import org.apache.kafka.server.common.MetadataVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BrokerApiVersionTest {
    @Test
    void prefersMetadataVersionAndRecognizesNewerBrokers() {
        var latest = MetadataVersion.latestTesting();
        var feature = new SupportedFeatureKey().setName(MetadataVersion.FEATURE_NAME)
                .setMinVersion((short) 1).setMaxVersion(latest.featureLevel());
        assertEquals(latest.shortVersion(), BrokerVersion.guessBrokerVersion(
                new NodeApiVersions(List.of(), List.of(feature))));
        feature.setMaxVersion((short) (latest.featureLevel() + 1));
        assertEquals("> " + latest.shortVersion(), BrokerVersion.guessBrokerVersion(
                new NodeApiVersions(List.of(), List.of(feature))));
    }

    @Test
    void estimatesOldVersionsFromHighestKnownApiId() {
        assertEquals("unknown", BrokerVersion.guessBrokerVersion(new NodeApiVersions(List.of(), List.of())));
        for (var entry : Map.of(32, "< 0.11", 33, "0.11", 34, "1.0", 47, "2.4~2.5", 75, "3.8", 76, "> 3.8").entrySet()) {
            var versions = new NodeApiVersions(List.of(new ApiVersion().setApiKey(entry.getKey().shortValue()),
                    new ApiVersion().setApiKey((short) 0)), List.of());
            assertEquals(entry.getValue(), BrokerVersion.guessBrokerVersion(versions));
        }
    }

    @Test
    void sendsAllNodeRequestsBeforeWaitingAndRetainsSuccessfulBrokers() throws Exception {
        var admin = mock(Admin.class);
        var cluster = mock(DescribeClusterResult.class);
        var first = new Node(1, "first", 9092);
        var second = new Node(2, "second", 9092);
        when(admin.describeCluster(argThat((DescribeClusterOptions opts) -> opts.timeoutMs() == 1234)))
                .thenReturn(cluster);
        when(cluster.nodes()).thenReturn(KafkaFuture.completedFuture(List.of(first, second)));
        var versions = new NodeApiVersions(List.of(), List.of());
        KafkaFuture<NodeApiVersions> healthy = mock();
        var failed = new KafkaFutureImpl<NodeApiVersions>();
        failed.completeExceptionally(new TimeoutException("timeout"));
        when(healthy.get()).thenReturn(versions);
        when(admin.describeFeatures(any())).thenAnswer(call -> {
            var options = call.<DescribeFeaturesOptions>getArgument(0);
            assertEquals(1234, options.timeoutMs());
            int id = options.nodeId().orElseThrow();
            if (id == second.id()) {
                verify(healthy, never()).get();
            }
            return new InternalDescribeFeaturesResult(KafkaFuture.completedFuture(null),
                    id == first.id() ? healthy : failed);
        });
        assertEquals(Map.of(first, versions), BrokerApiVersion.listAllBrokerApiVersionInfo(admin, 1234));
        verify(admin).describeCluster(any());
        verify(admin, times(2)).describeFeatures(any());
        verifyNoMoreInteractions(admin);
    }
}
