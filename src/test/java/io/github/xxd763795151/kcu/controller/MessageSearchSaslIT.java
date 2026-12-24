package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.MessageFilter;
import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import io.github.xxd763795151.kcu.beans.MessageSearchResult;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import io.github.xxd763795151.kcu.beans.vo.ConsumerRecordVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.GroupListing;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 真实 SASL/SCRAM-SHA-256 集群压测与并发验证。
 * 设置 KCU_SASL_BOOTSTRAP 和 KCU_SASL_CONFIG 后执行 -Dtest=MessageSearchSaslIT。
 */
@EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
class MessageSearchSaslIT {

    @Test
    void benchmarkExclusiveConsumerAndResourceLimitsOnSaslCluster() throws Exception {
        String saslBootstrap = System.getenv("KCU_SASL_BOOTSTRAP");
        String saslSettings = Files.readString(Path.of(System.getenv("KCU_SASL_CONFIG")));
        Properties saslProps = new Properties();
        saslProps.load(new StringReader(saslSettings));
        saslProps.setProperty("bootstrap.servers", saslBootstrap);

        String prefix = "kcu-131c-" + UUID.randomUUID().toString().substring(0, 8);
        String concurrentTopic = prefix + "-conc";
        String volumeTopic = prefix + "-vol";
        String largeTopic = prefix + "-large";
        String emptyTopic = prefix + "-empty";

        Set<String> groupsBefore;
        try (Admin admin = Admin.create(saslProps)) {
            admin.createTopics(List.of(
                    new NewTopic(concurrentTopic, 12, (short) 1),
                    new NewTopic(volumeTopic, 4, (short) 1),
                    new NewTopic(largeTopic, 2, (short) 1),
                    new NewTopic(emptyTopic, 2, (short) 1)
            )).all().get(20, TimeUnit.SECONDS);
            groupsBefore = new HashSet<>();
            for (GroupListing listing : admin.listGroups().all().get(10, TimeUnit.SECONDS)) {
                groupsBefore.add(listing.groupId());
            }
        }

        Properties producerProps = new Properties();
        producerProps.putAll(saslProps);
        producerProps.setProperty(ProducerConfig.ACKS_CONFIG, "1");
        producerProps.setProperty(ProducerConfig.LINGER_MS_CONFIG, "5");
        producerProps.setProperty(ProducerConfig.BATCH_SIZE_CONFIG, "65536");

        long windowStart = System.currentTimeMillis() - 10_000L;
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(
                producerProps, new ByteArraySerializer(), new ByteArraySerializer())) {
            // 1. 12 个分区各写 20 条带分区标记的消息
            for (int p = 0; p < 12; p++) {
                for (int i = 0; i < 20; i++) {
                    byte[] key = ("p" + p + "-k" + i).getBytes(StandardCharsets.UTF_8);
                    byte[] val = ("part-" + p + "-msg-" + i).getBytes(StandardCharsets.UTF_8);
                    producer.send(new ProducerRecord<>(concurrentTopic, p, key, val));
                }
            }
            // 2. 15,000 条常规消息（4 分区），命中率 1%（150 条），Key 512 字节用于触发字节限制与预览截断
            byte[] key512 = ("k-" + "a".repeat(510)).getBytes(StandardCharsets.UTF_8);
            byte[] noiseBody = ("noise-payload-" + "x".repeat(180)).getBytes(StandardCharsets.UTF_8);
            byte[] needleBody = ("needle-payload-" + "y".repeat(180)).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 15_000; i++) {
                byte[] body = (i % 100 == 0) ? needleBody : noiseBody;
                producer.send(new ProducerRecord<>(volumeTopic, i % 4, key512, body));
            }
            // 3. 500 条大消息：16 KB Key + 16 KB Header + 32 KB Body ≈ 32 MB 原始数据
            byte[] bigKey = ("中".repeat(5500)).getBytes(StandardCharsets.UTF_8); // 16,500 bytes UTF-8
            byte[] bigHeader = new byte[16 * 1024];
            Arrays.fill(bigHeader, (byte) 'H');
            byte[] bigBody = new byte[32 * 1024];
            Arrays.fill(bigBody, (byte) 'B');
            for (int i = 0; i < 500; i++) {
                ProducerRecord<byte[], byte[]> rec = new ProducerRecord<>(largeTopic, i % 2, bigKey, bigBody);
                rec.headers().add("big-hdr", bigHeader);
                producer.send(rec);
            }
            producer.flush();
        }
        long windowEnd = System.currentTimeMillis() + 60_000L;

        // 分别测试 cacheConsumerConnection = false 与 true 两种配置下的 12 线程并发查询与连接回收。
        for (boolean cacheFlag : new boolean[]{false, true}) {
            KafkaConfig cfg = new KafkaConfig();
            cfg.setCacheAdminConnection(true);
            cfg.setCacheConsumerConnection(cacheFlag);

            AtomicInteger created = new AtomicInteger();
            AtomicInteger open = new AtomicInteger();
            List<Long> connectCostMs = Collections.synchronizedList(new ArrayList<>());
            List<Long> closeCostMs = Collections.synchronizedList(new ArrayList<>());

            MessageConsole console = new MessageConsole(cfg) {
                @Override
                public KafkaConsumer<byte[], byte[]> createConsumer(io.github.xxd763795151.kcu.client.ClientCacheKey key) {
                    assertEquals("false", key.settings().get(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
                    long t0 = System.nanoTime();
                    KafkaConsumer<byte[], byte[]> c = super.createConsumer(key);
                    connectCostMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                    created.incrementAndGet();
                    open.incrementAndGet();
                    return c;
                }

                @Override
                public void closeConsumer(KafkaConsumer<byte[], byte[]> consumer) {
                    long t0 = System.nanoTime();
                    try {
                        super.closeConsumer(consumer);
                    } finally {
                        closeCostMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0));
                        open.decrementAndGet();
                    }
                }
            };

            ExecutorService pool = Executors.newFixedThreadPool(12);
            CountDownLatch ready = new CountDownLatch(12);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<Long>> futures = new ArrayList<>();
            try {
                for (int p = 0; p < 12; p++) {
                    final int partition = p;
                    futures.add(pool.submit(() -> {
                        ContextConfigHolder.CONTEXT_CONFIG.set(buildContext(saslBootstrap, saslProps, 15_000));
                        try {
                            ready.countDown();
                            assertTrue(go.await(10, TimeUnit.SECONDS));
                            long t0 = System.nanoTime();
                            TopicPartition tp = new TopicPartition(concurrentTopic, partition);
                            MessageSearchResult res = console.searchBy(
                                    List.of(tp), windowStart, windowEnd,
                                    MessageSearchLimits.forRequest(100, 15_000), new MessageFilter());
                            assertFalse(res.isFailed(), "Search failed: " + res.getErrorMessage());
                            assertFalse(res.isTruncated());
                            assertEquals(20, res.getRecords().size());
                            for (ConsumerRecordVO vo : res.getRecords()) {
                                assertEquals(partition, vo.getPartition());
                                assertTrue(vo.getKeyPreview().startsWith("p" + partition + "-k"));
                            }
                            Map<TopicPartition, ConsumerRecord<byte[], byte[]>> single =
                                    console.searchBy(Map.of(tp, 5L));
                            assertEquals(1, single.size());
                            assertEquals("part-" + partition + "-msg-5",
                                    new String(single.get(tp).value(), StandardCharsets.UTF_8));
                            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
                        } finally {
                            ContextConfigHolder.CONTEXT_CONFIG.remove();
                        }
                    }));
                }
                assertTrue(ready.await(10, TimeUnit.SECONDS));
                go.countDown();
                List<Long> threadCosts = new ArrayList<>();
                for (Future<Long> f : futures) {
                    threadCosts.add(f.get(30, TimeUnit.SECONDS));
                }
                Collections.sort(connectCostMs);
                Collections.sort(closeCostMs);
                Collections.sort(threadCosts);
                assertEquals(24, created.get());
                assertEquals(0, open.get());
                System.out.printf("SASL_CONCURRENT cacheFlag=%s consumers=%d open=%d createMs(min/med/max)=%d/%d/%d closeMs(max)=%d threadTotalMs(med/max)=%d/%d%n",
                        cacheFlag, created.get(), open.get(),
                        connectCostMs.get(0), connectCostMs.get(connectCostMs.size() / 2), connectCostMs.get(connectCostMs.size() - 1),
                        closeCostMs.get(closeCostMs.size() - 1),
                        threadCosts.get(threadCosts.size() / 2), threadCosts.get(threadCosts.size() - 1));
            } finally {
                pool.shutdownNow();
            }
        }

        // 单次压测：低命中率 15,000 条、无过滤字节预算截断、32 MB 大消息摘要与空分区。
        KafkaConfig benchCfg = new KafkaConfig();
        benchCfg.setCacheAdminConnection(true);
        benchCfg.setCacheConsumerConnection(true);
        AtomicInteger benchOpen = new AtomicInteger();
        MessageConsole benchConsole = new MessageConsole(benchCfg) {
            @Override
            public KafkaConsumer<byte[], byte[]> createConsumer(io.github.xxd763795151.kcu.client.ClientCacheKey key) {
                benchOpen.incrementAndGet();
                return super.createConsumer(key);
            }

            @Override
            public void closeConsumer(KafkaConsumer<byte[], byte[]> consumer) {
                try {
                    super.closeConsumer(consumer);
                } finally {
                    benchOpen.decrementAndGet();
                }
            }
        };

        ContextConfigHolder.CONTEXT_CONFIG.set(buildContext(saslBootstrap, saslProps, 15_000));
        try {
            List<TopicPartition> volParts = List.of(
                    new TopicPartition(volumeTopic, 0), new TopicPartition(volumeTopic, 1),
                    new TopicPartition(volumeTopic, 2), new TopicPartition(volumeTopic, 3));

            // A. 低命中率 15,000 条扫描
            MessageFilter bodyFilter = new MessageFilter();
            bodyFilter.setFilterType(FilterType.BODY);
            bodyFilter.setDeserializer(new StringDeserializer());
            bodyFilter.setContainsValue(true);
            bodyFilter.setSearchContent("needle-payload");

            long memBeforeA = usedHeapBytes();
            long t0 = System.nanoTime();
            MessageSearchResult lowHit = benchConsole.searchBy(
                    volParts, windowStart, windowEnd,
                    MessageSearchLimits.forRequest(15_000, 15_000), bodyFilter);
            long costA = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
            long memDeltaA = Math.max(0L, usedHeapBytes() - memBeforeA);
            assertFalse(lowHit.isFailed());
            assertFalse(lowHit.isTruncated());
            assertEquals(15_000, lowHit.getSearchNum());
            assertEquals(150, lowHit.getRecords().size());
            assertTrue(lowHit.getRecords().get(0).isKeyTruncated());
            assertEquals(256, lowHit.getRecords().get(0).getKeyPreview().getBytes(StandardCharsets.UTF_8).length);
            System.out.printf("SASL_BENCH_LOW_HIT scanned=%d returned=%d bytes=%d costMs=%d heapDeltaKB=%d open=%d%n",
                    lowHit.getSearchNum(), lowHit.getRecords().size(), lowHit.getResultBytes(), costA, memDeltaA / 1024, benchOpen.get());

            // B. 无过滤 15,000 条（512B Key 预览截断至 256B），检验 1 MiB 列表累计字节上限独立于 5,000 条返回上限触发
            long t1 = System.nanoTime();
            MessageSearchResult byteCapped = benchConsole.searchBy(
                    volParts, windowStart, windowEnd,
                    MessageSearchLimits.forRequest(100_000, 15_000), new MessageFilter());
            long costB = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1);
            assertFalse(byteCapped.isFailed());
            assertTrue(byteCapped.isTruncated());
            assertTrue(byteCapped.getTruncationReasons().contains(MessageSearchResult.REASON_BYTE_LIMIT));
            assertTrue(byteCapped.getRecords().size() < MessageSearchLimits.MAX_RETURN_LIMIT);
            assertTrue(byteCapped.getResultBytes() <= MessageSearchLimits.DEFAULT_MAX_LIST_BYTES);
            System.out.printf("SASL_BENCH_BYTE_LIMIT scanned=%d returned=%d bytes=%d maxBytes=%d costMs=%d reasons=%s open=%d%n",
                    byteCapped.getSearchNum(), byteCapped.getRecords().size(), byteCapped.getResultBytes(),
                    MessageSearchLimits.DEFAULT_MAX_LIST_BYTES, costB, byteCapped.getTruncationReasons(), benchOpen.get());

            // C. 500 条大消息（约 32 MB 原始数据），验证内存占用可控且仅保留轻量摘要
            List<TopicPartition> largeParts = List.of(
                    new TopicPartition(largeTopic, 0), new TopicPartition(largeTopic, 1));
            System.gc();
            long memBeforeC = usedHeapBytes();
            long t2 = System.nanoTime();
            MessageSearchResult largeRes = benchConsole.searchBy(
                    largeParts, windowStart, windowEnd,
                    MessageSearchLimits.forRequest(5_000, 15_000), new MessageFilter());
            long costC = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t2);
            long memDeltaC = Math.max(0L, usedHeapBytes() - memBeforeC);
            assertFalse(largeRes.isFailed());
            assertFalse(largeRes.isTruncated());
            assertEquals(500, largeRes.getSearchNum());
            assertEquals(500, largeRes.getRecords().size());
            ConsumerRecordVO largeFirst = largeRes.getRecords().get(0);
            assertTrue(largeFirst.isKeyTruncated());
            assertEquals(255, largeFirst.getKeyPreview().getBytes(StandardCharsets.UTF_8).length);
            assertEquals(16_500, largeFirst.getKeySize());
            assertEquals(32 * 1024, largeFirst.getValueSize());
            assertTrue(largeRes.getResultBytes() < 256 * 1024L);
            System.out.printf("SASL_BENCH_LARGE_MSG rawMB=32 scanned=%d returned=%d summaryBytes=%d costMs=%d heapDeltaKB=%d open=%d%n",
                    largeRes.getSearchNum(), largeRes.getRecords().size(), largeRes.getResultBytes(), costC, memDeltaC / 1024, benchOpen.get());

            // D. 空分区查询不创建 Consumer 且标记未截断
            List<TopicPartition> emptyParts = List.of(
                    new TopicPartition(emptyTopic, 0), new TopicPartition(emptyTopic, 1));
            long t3 = System.nanoTime();
            MessageSearchResult emptyRes = benchConsole.searchBy(
                    emptyParts, windowStart, windowEnd,
                    MessageSearchLimits.forRequest(5_000, 15_000), new MessageFilter());
            long costD = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t3);
            assertFalse(emptyRes.isFailed());
            assertFalse(emptyRes.isTruncated());
            assertEquals(0, emptyRes.getSearchNum());
            assertTrue(emptyRes.getRecords().isEmpty());
            assertEquals(0, benchOpen.get());
            System.out.printf("SASL_BENCH_EMPTY costMs=%d open=%d%n", costD, benchOpen.get());
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }

        // 确认全程无自动提交产生新的消费组
        try (Admin admin = Admin.create(saslProps)) {
            Set<String> groupsAfter = new HashSet<>();
            for (GroupListing listing : admin.listGroups().all().get(10, TimeUnit.SECONDS)) {
                groupsAfter.add(listing.groupId());
            }
            assertEquals(groupsBefore, groupsAfter, "No consumer groups should be created by message search");
        }
    }

    private ContextConfig buildContext(String bootstrap, Properties saslProps, int timeoutMs) {
        ContextConfig ctx = new ContextConfig();
        ctx.setClusterInfoId(99L);
        ctx.setBootstrapServer(bootstrap);
        ctx.setRequestTimeoutMs(timeoutMs);
        Properties copy = new Properties();
        copy.putAll(saslProps);
        copy.remove("bootstrap.servers");
        ctx.setProperties(copy);
        return ctx;
    }

    private long usedHeapBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }
}
