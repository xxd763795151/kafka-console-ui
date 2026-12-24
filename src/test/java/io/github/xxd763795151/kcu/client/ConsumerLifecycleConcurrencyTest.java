package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.boot.Bootstrap;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import org.apache.kafka.clients.consumer.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InterruptException;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class ConsumerLifecycleConcurrencyTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentQueriesAcross16ThreadsNeverShareConsumerOrCrossTalk(boolean cacheConsumerFlag) throws Exception {
        int threads = 16;
        KafkaConfig kafkaConfig = new KafkaConfig();
        kafkaConfig.setCacheConsumerConnection(cacheConsumerFlag);

        AtomicInteger createdCount = new AtomicInteger();
        AtomicInteger openCount = new AtomicInteger();
        Set<Object> distinctConsumers = Collections.newSetFromMap(new ConcurrentHashMap<>());
        ConcurrentLinkedQueue<String> autoCommitValues = new ConcurrentLinkedQueue<>();

        MessageConsole console = new MessageConsole(kafkaConfig) {
            @Override
            public KafkaConsumer<byte[], byte[]> createConsumer(ClientCacheKey key) {
                createdCount.incrementAndGet();
                openCount.incrementAndGet();
                autoCommitValues.add(String.valueOf(key.settings().get(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG)));

                @SuppressWarnings("unchecked")
                KafkaConsumer<byte[], byte[]> mockConsumer = mock(KafkaConsumer.class);
                distinctConsumers.add(mockConsumer);

                AtomicBoolean inUse = new AtomicBoolean(false);
                AtomicBoolean closed = new AtomicBoolean(false);
                AtomicInteger assignedPartition = new AtomicInteger(-1);

                when(mockConsumer.beginningOffsets(anyCollection(), any(Duration.class))).thenAnswer(inv -> {
                    assertTrue(inUse.compareAndSet(false, true), "Consumer shared concurrently!");
                    try {
                        @SuppressWarnings("unchecked")
                        Collection<TopicPartition> tps = inv.getArgument(0);
                        Map<TopicPartition, Long> map = new HashMap<>();
                        tps.forEach(tp -> map.put(tp, 0L));
                        return map;
                    } finally {
                        inUse.set(false);
                    }
                });
                when(mockConsumer.endOffsets(anyCollection(), any(Duration.class))).thenAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    Collection<TopicPartition> tps = inv.getArgument(0);
                    Map<TopicPartition, Long> map = new HashMap<>();
                    tps.forEach(tp -> map.put(tp, 100L));
                    return map;
                });
                doAnswer(inv -> {
                    @SuppressWarnings("unchecked")
                    Collection<TopicPartition> tps = inv.getArgument(0);
                    assertEquals(1, tps.size());
                    assignedPartition.set(tps.iterator().next().partition());
                    return null;
                }).when(mockConsumer).assign(anyCollection());

                when(mockConsumer.poll(any(Duration.class))).thenAnswer(inv -> {
                    assertTrue(inUse.compareAndSet(false, true), "Concurrent poll on same Consumer!");
                    try {
                        Thread.sleep(25);
                        int p = assignedPartition.get();
                        TopicPartition tp = new TopicPartition("concurrent-topic", p);
                        byte[] payload = ("partition-" + p).getBytes(StandardCharsets.UTF_8);
                        ConsumerRecord<byte[], byte[]> rec = new ConsumerRecord<>("concurrent-topic", p, p, payload, payload);
                        return new ConsumerRecords<>(Map.of(tp, List.of(rec)), Map.of(tp, new OffsetAndMetadata(p + 1L)));
                    } finally {
                        inUse.set(false);
                    }
                });
                doAnswer(inv -> {
                    assertFalse(Thread.currentThread().isInterrupted(), "close() should run with clean interrupt flag");
                    if (closed.compareAndSet(false, true)) {
                        openCount.decrementAndGet();
                    }
                    return null;
                }).when(mockConsumer).close(any(CloseOptions.class));

                return mockConsumer;
            }
        };

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<String>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < threads; i++) {
                final int partition = i;
                futures.add(pool.submit(() -> {
                    ContextConfig ctx = new ContextConfig();
                    ctx.setClusterInfoId(100L);
                    ctx.setBootstrapServer("127.0.0.1:9092");
                    ctx.setRequestTimeoutMs(5000);
                    // 即使集群属性显式配置了 enable.auto.commit=true，也必须被强制禁用。
                    ctx.getProperties().setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "true");
                    ContextConfigHolder.CONTEXT_CONFIG.set(ctx);
                    try {
                        ready.countDown();
                        assertTrue(start.await(5, TimeUnit.SECONDS));
                        TopicPartition tp = new TopicPartition("concurrent-topic", partition);
                        Map<TopicPartition, ConsumerRecord<byte[], byte[]>> found = console.searchBy(Map.of(tp, (long) partition));
                        assertEquals(1, found.size());
                        ConsumerRecord<byte[], byte[]> record = found.get(tp);
                        assertNotNull(record);
                        assertEquals(partition, record.partition());
                        assertEquals(partition, record.offset());
                        return new String(record.value(), StandardCharsets.UTF_8);
                    } finally {
                        ContextConfigHolder.CONTEXT_CONFIG.remove();
                    }
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();

            for (int i = 0; i < threads; i++) {
                assertEquals("partition-" + i, futures.get(i).get(10, TimeUnit.SECONDS));
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(threads, createdCount.get());
        assertEquals(threads, distinctConsumers.size());
        assertEquals(0, openCount.get());
        assertThat(autoCommitValues).hasSize(threads).containsOnly("false");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void consumerIsAlwaysClosedOnSuccessExceptionInterruptionAndTimeout(boolean cacheConsumerFlag) {
        KafkaConfig kafkaConfig = new KafkaConfig();
        kafkaConfig.setCacheConsumerConnection(cacheConsumerFlag);

        ContextConfig ctx = new ContextConfig();
        ctx.setClusterInfoId(1L);
        ctx.setBootstrapServer("127.0.0.1:9092");
        ctx.setRequestTimeoutMs(5000);
        ContextConfigHolder.CONTEXT_CONFIG.set(ctx);

        try {
            // 1. Success
            verifyLifecycleRelease(kafkaConfig, consumer -> {
                var tp = new TopicPartition("t", 0);
                when(consumer.beginningOffsets(anyCollection(), any(Duration.class))).thenReturn(Map.of(tp, 0L));
                when(consumer.endOffsets(anyCollection(), any(Duration.class))).thenReturn(Map.of(tp, 1L));
                when(consumer.poll(any(Duration.class))).thenReturn(new ConsumerRecords<>(
                        Map.of(tp, List.of(new ConsumerRecord<>("t", 0, 0, null, null))),
                        Map.of(tp, new OffsetAndMetadata(1))));
            }, console -> assertEquals(1, console.searchBy(Map.of(new TopicPartition("t", 0), 0L)).size()), false);

            // 2. Exception
            verifyLifecycleRelease(kafkaConfig, consumer ->
                    when(consumer.endOffsets(anyCollection(), any(Duration.class)))
                            .thenThrow(new KafkaException("broker down")),
                    console -> assertThrows(KafkaException.class,
                            () -> console.searchBy(Map.of(new TopicPartition("t", 0), 0L))), false);

            // 3. Interruption (must still close consumer cleanly AND restore thread interrupt status)
            verifyLifecycleRelease(kafkaConfig, consumer ->
                    when(consumer.endOffsets(anyCollection(), any(Duration.class))).thenAnswer(inv -> {
                        Thread.currentThread().interrupt();
                        throw new InterruptException("interrupted");
                    }),
                    console -> assertThrows(InterruptException.class,
                            () -> console.searchBy(Map.of(new TopicPartition("t", 0), 0L))), true);

            // 4. Timeout
            verifyLifecycleRelease(kafkaConfig, consumer ->
                    when(consumer.endOffsets(anyCollection(), any(Duration.class)))
                            .thenThrow(new TimeoutException("request timeout")),
                    console -> assertThrows(TimeoutException.class,
                            () -> console.searchBy(Map.of(new TopicPartition("t", 0), 0L))), false);
        } finally {
            Thread.interrupted();
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    @Test
    void bootstrapLogsWarningOnlyWhenLegacyConsumerCacheFlagIsEnabled(CapturedOutput output) {
        @SuppressWarnings("unchecked")
        ObjectProvider<ClusterInfoMapper> provider = mock(ObjectProvider.class);

        KafkaConfig disabled = new KafkaConfig();
        disabled.setCacheConsumerConnection(false);
        new Bootstrap(disabled, provider).afterSingletonsInstantiated();
        assertThat(output.getAll()).doesNotContain("cache-consumer-connection=true");

        KafkaConfig enabled = new KafkaConfig();
        enabled.setCacheConsumerConnection(true);
        new Bootstrap(enabled, provider).afterSingletonsInstantiated();
        assertThat(output.getAll()).contains("cache-consumer-connection=true", "独占创建短生命周期 Consumer");
    }

    private void verifyLifecycleRelease(
            KafkaConfig kafkaConfig,
            java.util.function.Consumer<KafkaConsumer<byte[], byte[]>> stubber,
            java.util.function.Consumer<MessageConsole> invoker,
            boolean expectInterruptedAfter
    ) {
        AtomicInteger openCount = new AtomicInteger();
        AtomicBoolean interruptClearedDuringClose = new AtomicBoolean(false);

        MessageConsole console = new MessageConsole(kafkaConfig) {
            @Override
            public KafkaConsumer<byte[], byte[]> createConsumer(ClientCacheKey key) {
                assertEquals("false", key.settings().get(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
                openCount.incrementAndGet();
                @SuppressWarnings("unchecked")
                KafkaConsumer<byte[], byte[]> consumer = mock(KafkaConsumer.class);
                stubber.accept(consumer);
                doAnswer(inv -> {
                    interruptClearedDuringClose.set(!Thread.currentThread().isInterrupted());
                    openCount.decrementAndGet();
                    return null;
                }).when(consumer).close(any(CloseOptions.class));
                return consumer;
            }
        };

        try {
            invoker.accept(console);
            assertEquals(0, openCount.get());
            assertTrue(interruptClearedDuringClose.get());
            assertEquals(expectInterruptedAfter, Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}
