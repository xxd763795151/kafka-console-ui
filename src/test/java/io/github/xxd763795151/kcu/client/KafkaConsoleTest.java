package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.consumer.CloseOptions;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.common.KafkaException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class KafkaConsoleTest {
    private final ContextConfig context = new ContextConfig();
    private final KafkaConfig config = new KafkaConfig();
    private final KafkaConsole console = new KafkaConsole(config);

    @BeforeEach
    void selectCluster() {
        context.setBootstrapServer("broker:9092");
        context.setClusterInfoId(1L);
        context.setRequestTimeoutMs(4321);
        context.getProperties().setProperty("client.id", UUID.randomUUID().toString());
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach
    void clearContext() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test
    void cachedAdminsAreSharedAcrossServicesButIsolatedByEndpointAndTimeout() {
        config.setCacheAdminConnection(true);
        var other = new KafkaConsole(config);
        var settings = new ArrayList<Map<String, Object>>();
        try (var admin = mockStatic(Admin.class)) {
            admin.when(() -> Admin.create(anyMap())).thenAnswer(call -> {
                settings.add(call.getArgument(0));
                return mock(Admin.class);
            });
            var broker = console.withAdminClient(Function.identity());
            assertSame(broker, other.withAdminClient(Function.identity()));
            var controller = console.withControllerAdmin("controller:9093", Function.identity());
            assertNotSame(broker, controller);
            assertSame(controller, other.withControllerAdmin("controller:9093", Function.identity()));
            assertFalse(settings.get(0).containsKey("bootstrap.controllers"));
            assertFalse(settings.get(1).containsKey("bootstrap.servers"));
            assertEquals(4321, settings.get(1).get("request.timeout.ms"));

            context.getProperties().setProperty("request.timeout.ms", "1500");
            assertNotSame(broker, console.withAdminClient(Function.identity()));
            assertEquals("1500", settings.get(2).get("request.timeout.ms"));
            assertEquals(1500, console.withTimeoutMs(new DescribeClusterOptions()).timeoutMs());
            assertEquals(3, settings.size());
            verifyNoInteractions(broker, controller);
        }
    }

    @Test
    void uncachedAdminClosesOnFailureAndPreservesTheCause() {
        var client = mock(Admin.class);
        var failure = new KafkaException("failed operation");
        try (var admin = mockStatic(Admin.class)) {
            admin.when(() -> Admin.create(anyMap())).thenReturn(client);
            var caught = console.withAdminClientAndCatchError(ignored -> { throw failure; }, Function.identity());
            assertSame(failure, caught);
            verify(client).close();
        }
    }

    @Test
    void onlyStringProducerIsCachedAndChangingClusterOpensAnotherProducer() {
        config.setCacheProducerConnection(true);
        try (var producers = mockConstruction(KafkaProducer.class)) {
            var first = console.withProducerAndCatchError(Function.identity(), ex -> fail(ex));
            assertSame(first, console.withProducerAndCatchError(Function.identity(), ex -> fail(ex)));
            context.setClusterInfoId(2L);
            var second = console.withProducerAndCatchError(Function.identity(), ex -> fail(ex));
            assertNotSame(first, second);
            verifyNoInteractions(first, second);
            var bytes = console.withByteProducerAndCatchError(Function.identity(), ex -> fail(ex));
            verify(bytes).close();
            config.setCacheProducerConnection(false);
            var result = console.withProducerAndCatchError(ignored -> { throw new KafkaException("failed"); },
                    Exception::getMessage);
            assertEquals("failed", result);
            assertEquals(4, producers.constructed().size());
            verify(producers.constructed().get(3)).close();
        }
    }

    @Test
    void consumerIdsAreUniqueAndCloseFailureDoesNotLoseInterruptOrResult() {
        var ids = new ArrayList<Object>();
        try (var consumers = mockConstruction(KafkaConsumer.class, (consumer, call) -> {
            var properties = (Map<?, ?>) call.arguments().get(0);
            ids.add(properties.get("client.id"));
            assertEquals("false", properties.get("enable.auto.commit"));
            doAnswer(close -> {
                assertFalse(Thread.currentThread().isInterrupted());
                var options = close.<CloseOptions>getArgument(0);
                assertEquals(Duration.ofSeconds(3), options.timeout().orElseThrow());
                throw new KafkaException("close failed");
            }).when(consumer).close(any(CloseOptions.class));
        })) {
            for (int i = 0; i < 2; i++) {
                try {
                    var result = console.withConsumerAndCatchError(consumer -> {
                        Thread.currentThread().interrupt();
                        return "ok";
                    }, ex -> fail(ex), null);
                    assertTrue(Thread.currentThread().isInterrupted());
                    assertEquals("ok", result);
                } finally {
                    Thread.interrupted();
                }
                verify(consumers.constructed().get(i)).close(any(CloseOptions.class));
            }
            assertNotEquals(ids.get(0), ids.get(1));
        }
    }
}
