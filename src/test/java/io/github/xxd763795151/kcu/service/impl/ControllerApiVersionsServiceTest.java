package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ControllerApiVersionsService;
import org.apache.kafka.clients.NodeApiVersions;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.internals.InternalDescribeFeaturesResult;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.apache.kafka.common.message.ApiVersionsResponseData.ApiVersion;
import org.apache.kafka.common.protocol.ApiKeys;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ControllerApiVersionsServiceTest {
    @Test void discoversReportedEndpointsAndRequiresAChoiceForMultipleListeners() {
        var quorum = mock(QuorumInfo.class);
        assertThrows(IllegalArgumentException.class, () -> ControllerApiVersionsServiceImpl.bootstrapAddresses(quorum));
        var voter = mock(QuorumInfo.Node.class);
        when(quorum.nodes()).thenReturn(Map.of(1, voter));
        var local = new RaftVoterEndpoint("INTERNAL", "::1", 9093);
        when(voter.endpoints()).thenReturn(List.of(local));
        assertEquals("[::1]:9093", ControllerApiVersionsServiceImpl.bootstrapAddresses(quorum));
        when(voter.endpoints()).thenReturn(List.of(local, new RaftVoterEndpoint("EXTERNAL", "example.org", 9094)));
        assertThrows(IllegalArgumentException.class, () -> ControllerApiVersionsServiceImpl.bootstrapAddresses(quorum));
    }

    @Test void configuredControllerMustMatchBrokerClusterBeforeProbingAnyNode() {
        var broker = mock(Admin.class);
        var controller = mock(Admin.class);
        var context = new ContextConfig();
        context.getProperties().setProperty("bootstrap.controllers", "localhost:9093");
        var service = new ControllerApiVersionsServiceImpl(new KafkaConfig()) {
            @Override public <T> T withAdminClient(Function<Admin, T> f) { return f.apply(broker); }
            @Override public <T> T withControllerAdmin(String addresses, Function<Admin, T> f) {
                assertEquals("localhost:9093", addresses);
                return f.apply(controller);
            }
        };
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
        try {
            for (var entry : Map.of(broker, "one", controller, "two").entrySet()) {
                var description = mock(DescribeClusterResult.class);
                when(entry.getKey().describeCluster(any())).thenReturn(description);
                when(description.clusterId()).thenReturn(KafkaFuture.completedFuture(entry.getValue()));
            }
            assertTrue(assertThrows(IllegalArgumentException.class, service::list).getMessage().contains("集群 ID"));
            verify(broker, never()).describeMetadataQuorum(any());
            verify(controller, never()).describeFeatures(any());
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    @Test void requestsEachControllerAndKeepsHealthyRangesWhenAnotherTimesOut() {
        var admin = mock(Admin.class);
        var versions = new NodeApiVersions(List.of(new ApiVersion().setApiKey(ApiKeys.VOTE.id)
                .setMinVersion((short) 0).setMaxVersion((short) 1)), List.of());
        var failed = new KafkaFutureImpl<NodeApiVersions>();
        failed.completeExceptionally(new TimeoutException("test timeout"));
        when(admin.describeFeatures(any())).thenAnswer(invocation -> {
            DescribeFeaturesOptions options = invocation.getArgument(0);
            assertEquals(4000, options.timeoutMs());
            var future = switch (options.nodeId().orElseThrow()) {
                case 1 -> KafkaFuture.completedFuture(versions);
                case 2 -> failed;
                default -> throw new AssertionError("unexpected node");
            };
            return new InternalDescribeFeaturesResult(KafkaFuture.completedFuture(null), future);
        });
        var rows = ControllerApiVersionsServiceImpl.describeNodes(admin,
                List.of(new Node(2, "two", 9093), new Node(1, "one", 9093)), 4000);
        assertEquals(List.of(1, 2), rows.stream().map(ControllerApiVersionsService.ControllerApis::nodeId).toList());
        var healthy = rows.get(0);
        assertNull(healthy.error());
        assertTrue(healthy.apiDetails().stream().anyMatch(d -> d.apiKey() == ApiKeys.VOTE.id && d.maxVersion() == 1));
        assertFalse(healthy.apiDetails().stream().anyMatch(d -> d.apiKey() == ApiKeys.PRODUCE.id));
        assertEquals("Kafka 请求超时", rows.get(1).error());
        assertTrue(rows.get(1).apiDetails().isEmpty());
    }
}
