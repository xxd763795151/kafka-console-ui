package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.dto.ClusterInfoDTO;
import io.github.xxd763795151.kcu.config.*;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.UnsupportedVersionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClusterConnectionProbeTest {
    private final Admin broker = mock(Admin.class);
    private final Admin controller = mock(Admin.class);
    private final List<Properties> settings = new ArrayList<>();
    private final ClusterConnectionProbe probe = new ClusterConnectionProbe() {
        @Override Admin createAdmin(Properties props) {
            settings.add(props);
            return props.containsKey("bootstrap.controllers") ? controller : broker;
        }
    };
    private final KafkaConfig config = new KafkaConfig();
    private final ClusterConnectionForm parser = new ClusterConnectionForm(config);
    private final ClusterInfoDTO form = new ClusterInfoDTO();

    @BeforeEach void setup() {
        form.setAddress("broker:9092");
    }

    @AfterEach void cleanup() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
        probe.shutdown();
    }

    private DescribeClusterResult result(String id) {
        var result = mock(DescribeClusterResult.class);
        when(result.clusterId()).thenReturn(KafkaFuture.completedFuture(id));
        when(result.nodes()).thenReturn(KafkaFuture.completedFuture(List.of(
                new Node(1, "online", 9092), new Node(2, "offline", 9092, null, true))));
        return result;
    }

    private DescribeClusterResult failure(Exception error) {
        var result = mock(DescribeClusterResult.class);
        var failed = new KafkaFutureImpl<Collection<Node>>();
        failed.completeExceptionally(error);
        when(result.nodes()).thenReturn(failed);
        return result;
    }

    @Test void preservesContextAndSeparatesBrokerAndControllerSettings() {
        var selected = new ContextConfig();
        ContextConfigHolder.CONTEXT_CONFIG.set(selected);
        form.setProperties("""
                bootstrap.servers=ignored:9092
                bootstrap.controllers=ctrl:9093,[::1]:9094
                request.timeout.ms=3500
                security.protocol=SASL_SSL
                sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="myuser" password="a;b=c";
                """);
        var context = ContextConfig.from(parser.parse(form));
        var result = result("same");
        when(broker.describeCluster(any())).thenReturn(result);
        when(controller.describeCluster(any())).thenReturn(result);
        var report = probe.test(context);
        assertSame(selected, ContextConfigHolder.CONTEXT_CONFIG.get());
        assertEquals("same", report.broker().clusterId());
        assertEquals(1, report.broker().onlineBrokers());
        assertEquals(1, report.broker().fencedBrokers());
        assertEquals("same", report.controller().clusterId());
        assertFalse(report.toString().contains("myuser"));
        assertEquals("broker:9092", settings.get(0).getProperty("bootstrap.servers"));
        assertFalse(settings.get(0).containsKey("bootstrap.controllers"));
        assertFalse(settings.get(1).containsKey("bootstrap.servers"));
        assertEquals("ctrl:9093,[::1]:9094", settings.get(1).getProperty("bootstrap.controllers"));
        assertEquals("ignored:9092", context.getProperties().getProperty("bootstrap.servers"));
        for (var props : settings) {
            assertEquals(3500, props.get("request.timeout.ms"));
            assertEquals("SASL_SSL", props.getProperty("security.protocol"));
        }
        verify(broker).describeCluster(argThat(o -> o.includeFencedBrokers() && o.timeoutMs() == 3500));
        verify(controller).describeCluster(argThat(o -> !o.includeFencedBrokers() && o.timeoutMs() == 3500));
        verify(broker).close(any(Duration.class));
        verify(controller).close(any(Duration.class));
    }

    @Test void fallbackOnlyOnUnsupportedVersionAndFencedCountStaysUnknown() {
        var unsupported = failure(new UnsupportedVersionException("private"));
        var online = result("old");
        when(broker.describeCluster(any())).thenReturn(unsupported).thenReturn(online);
        var report = probe.test(ContextConfig.from(parser.parse(form)));
        assertTrue(report.broker().connected());
        assertNull(report.broker().fencedBrokers());
        assertNull(report.controller());
        assertEquals(5000, settings.get(0).get("request.timeout.ms"));
        verify(broker).describeCluster(argThat(o -> o.includeFencedBrokers()));
        verify(broker).describeCluster(argThat(o -> !o.includeFencedBrokers()));
        verify(broker).close(any(Duration.class));
    }

    @Test void controllerFailureRetainsBrokerAndClosesBothWithoutRetry() {
        form.setProperties("bootstrap.controllers=ctrl:9093");
        var connected = result("id");
        var rejected = failure(new SaslAuthenticationException("private"));
        when(broker.describeCluster(any())).thenReturn(connected);
        when(controller.describeCluster(any())).thenReturn(rejected);
        var report = probe.test(ContextConfig.from(parser.parse(form)));
        assertTrue(report.broker().connected());
        assertFalse(report.controller().connected());
        assertTrue(report.controller().message().contains("认证失败"));
        assertFalse(report.toString().contains("private"));
        verify(controller).describeCluster(any());
        verify(broker).close(any(Duration.class));
        verify(controller).close(any(Duration.class));
    }

    @Test void fallbackAndControllerShareOneDeadline() {
        form.setProperties("bootstrap.controllers=ctrl:9093\nrequest.timeout.ms=30000");
        var first = new AtomicLong();
        var connected = result("id");
        when(broker.describeCluster(any())).thenAnswer(call -> {
            first.set(call.<DescribeClusterOptions>getArgument(0).timeoutMs());
            Thread.sleep(25);
            throw new UnsupportedVersionException("private");
        }).thenReturn(connected);
        when(controller.describeCluster(any())).thenReturn(connected);
        var report = probe.test(ContextConfig.from(parser.parse(form)));
        assertTrue(report.controller().connected());
        assertTrue(first.get() <= 15000);
        verify(broker).describeCluster(argThat(o -> !o.includeFencedBrokers() && o.timeoutMs() < first.get()));
        verify(controller).describeCluster(argThat(o -> o.timeoutMs() < first.get()));
    }

    @Test void deadlineIncludesBlockingCreationAndLateAdminIsStillClosed() {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var slow = new ClusterConnectionProbe(Duration.ofMillis(500)) {
            @Override Admin createAdmin(Properties props) {
                started.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return broker;
            }
        };
        try {
            form.setProperties("bootstrap.controllers=ctrl:9093");
            var report = slow.test(ContextConfig.from(parser.parse(form)));
            assertEquals(0, started.getCount());
            assertTrue(report.elapsedMs() < 2000);
            assertTrue(report.broker().message().contains("超时"));
            assertTrue(report.controller().message().contains("超时"));
            verify(broker, timeout(1000)).close(any(Duration.class));
            verify(broker, never()).describeCluster(any());
        } finally {
            release.countDown();
            slow.shutdown();
        }
    }

    @Test void stalledDescribeRespectsShortRequestTimeoutAndReleasesAdmin() {
        form.setProperties("request.timeout.ms=100");
        var pending = mock(DescribeClusterResult.class);
        when(pending.nodes()).thenReturn(new KafkaFutureImpl<>());
        when(broker.describeCluster(any())).thenReturn(pending);
        var report = probe.test(ContextConfig.from(parser.parse(form)));
        assertTrue(report.elapsedMs() < 2000);
        assertTrue(report.broker().message().contains("超时"));
        verify(broker).close(any(Duration.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "host", "host:0", "host:65536", "host:-1", "host:xx", "::1:9092",
            "http://host:80", "a:1,,b:3", "a:1,", ":9092", "host:1/path"})
    void rejectsInvalidAddresses(String address) {
        form.setAddress(address);
        assertThrows(ClusterConnectionForm.InvalidForm.class, () -> parser.parse(form));
    }

    @ParameterizedTest
    @ValueSource(strings = {"bad line", "=value", "request.timeout.ms=0", "request.timeout.ms=xx",
            "default.api.timeout.ms=4000", "sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required username;",
            "bootstrap.controllers=", "bootstrap.controllers=ctrl:65536", "metric.reporters=private",
            "security.providers=private", "config.providers=file", "config.providers.file.class=private",
            "sasl.login.callback.handler.class=private", "ssl.engine.factory.class=private",
            "sasl.jaas.config=private required;", "sasl.jaas.config=org.apache.kafka.common.security.plain.PlainLoginModule required; private required;",
            "sasl.kerberos.kinit.cmd=private", "foo=${file:a:b}", "key=\\u00ZZ"})
    void rejectsInvalidPropertiesWithoutEchoingValues(String properties) {
        form.setProperties(properties);
        var error = assertThrows(ClusterConnectionForm.InvalidForm.class, () -> parser.parse(form));
        assertFalse(error.getMessage().contains("private"));
    }

    @Test void checksEveryEffectiveEndpointAgainstDeploymentPolicy() {
        config.setAllowedBootstrapAddresses(Set.of("broker:9092", "ctrl:9093"));
        form.setProperties("bootstrap.servers=other:1\nbootstrap.controllers=CTRL:9093");
        assertDoesNotThrow(() -> parser.parse(form));
        form.setAddress("broker:9092,other:9092");
        assertThrows(ClusterConnectionForm.InvalidForm.class, () -> parser.parse(form));
        form.setAddress("broker:9092");
        form.setProperties("bootstrap.controllers=ctrl:9093,other:9093");
        assertThrows(ClusterConnectionForm.InvalidForm.class, () -> parser.parse(form));
    }
}
