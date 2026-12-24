package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.service.MessageConsumerService;
import io.github.xxd763795151.kcu.service.TopicConsumerService.Detail;
import io.github.xxd763795151.kcu.service.impl.MessageConsumerServiceImpl;
import io.github.xxd763795151.kcu.service.impl.TopicConsumerServiceImpl;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListGroupsOptions;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 显式提供明文与 SASL 两个测试集群及目标/无关 Topic，对比 D1 与 D2 在 50/100/1000 组、
 * 冷/热缓存、并发访问及超限（1001 组）场景下的实际请求数、协调器节点数、响应字节数与耗时。
 * D3 通过 KCU_D3_TOPIC 指定两端已有的同名 Topic。仅操作随机临时消费组，结束后删除并回查。
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:topic_consumer_it",
        "kafka.config.consumer-confirm-threshold=50",
        "kafka.config.cache-admin-connection=true"
})
class TopicConsumerDetailIT {
    @Autowired TopicConsumerServiceImpl topicConsumers;
    @Autowired MessageConsumerServiceImpl messageConsumers;

    private record Metrics(long requests, long incomingBytes, long outgoingBytes, Map<String, Long> nodeRequests) {
        int touchedNodes(Metrics before) {
            int count = 0;
            for (var entry : nodeRequests.entrySet()) {
                long delta = entry.getValue() - before.nodeRequests.getOrDefault(entry.getKey(), 0L);
                if (delta > 0) {
                    count++;
                }
            }
            return count;
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KCU_D2_PLAIN_TOPIC", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "KCU_D2_SASL_TOPIC", matches = ".+")
    void benchmarkAndVerifyPlainAndSasl() throws Exception {
        exercise(1L, "PLAIN", new Properties(), false);
        var sasl = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getenv("KCU_SASL_CONFIG")))) {
            sasl.load(reader);
        }
        exercise(2L, "SASL", sasl, true);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KCU_D3_TOPIC", matches = ".+")
    void subscriptionsAreIsolatedAcrossClustersWithTheSameTopic() throws Exception {
        var topic = System.getenv("KCU_D3_TOPIC");
        var target = new TopicPartition(topic, 0);
        var prefix = "kcu-131d3-" + UUID.randomUUID() + "-";
        var plain = new ContextConfig();
        plain.setClusterInfoId(31L);
        plain.setBootstrapServer(System.getenv("KCU_PLAIN_BOOTSTRAP"));
        var sasl = new ContextConfig();
        sasl.setClusterInfoId(32L);
        sasl.setBootstrapServer(System.getenv("KCU_SASL_BOOTSTRAP"));
        try (var reader = Files.newBufferedReader(Path.of(System.getenv("KCU_SASL_CONFIG")))) {
            sasl.getProperties().load(reader);
        }
        var created = new LinkedHashMap<ContextConfig, String>();
        try {
            ContextConfigHolder.CONTEXT_CONFIG.set(sasl);
            var initial = readDetail(topic, true);
            var cached = readDetail(topic, false);
            assertTrue(cached.fromCache());
            assertEquals(initial.matchedGroups(), cached.visibleGroups());
            System.out.printf("D3 SASL initial groups=%d matched=%d cached=%s%n",
                    initial.visibleGroups(), initial.matchedGroups(), cached.fromCache());

            for (var context : List.of(plain, sasl)) {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                var id = prefix + context.getClusterInfoId();
                topicConsumers.withAdminClient(admin -> admin.alterConsumerGroupOffsets(
                        id, Map.of(target, new OffsetAndMetadata(0))).all()).get(15, TimeUnit.SECONDS);
                created.put(context, id);
            }
            for (var context : List.of(plain, sasl)) {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                var detail = readDetail(topic, true);
                assertFalse(detail.fromCache());
            }
            for (var context : List.of(plain, sasl)) {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                var detail = readDetail(topic, false);
                assertTrue(detail.fromCache());
                assertEquals(List.of(created.get(context)), detail.groups().stream().map(g -> g.groupId())
                        .filter(id -> id.startsWith(prefix)).toList());
                assertEquals(0L, detail.groups().stream().filter(g -> g.groupId().equals(created.get(context)))
                        .findFirst().orElseThrow().data().get(0).consumerOffset());
            }

            // 同一连接 ID 改用另一套实际地址和认证属性时，必须重新扫描。
            var edited = new ContextConfig();
            edited.setClusterInfoId(plain.getClusterInfoId());
            edited.setBootstrapServer(sasl.getBootstrapServer());
            edited.setProperties(sasl.getProperties());
            ContextConfigHolder.CONTEXT_CONFIG.set(edited);
            var switched = readDetail(topic, false);
            assertFalse(switched.fromCache());
            assertEquals(List.of(created.get(sasl)), switched.groups().stream().map(g -> g.groupId())
                    .filter(id -> id.startsWith(prefix)).toList());
            assertTrue(readDetail(topic, false).fromCache());

            var singleBefore = captureMetrics();
            long singleStart = System.nanoTime();
            var single = readDetail(topic, true);
            printRow("D3-single", "SASL", single.visibleGroups(), single.totalPartitions(),
                    (System.nanoTime() - singleStart) / 1_000_000, singleBefore, captureMetrics());
            var before = captureMetrics();
            var pool = Executors.newFixedThreadPool(6);
            try {
                var barrier = new CyclicBarrier(6);
                var calls = new ArrayList<Future<Detail>>();
                long start = System.nanoTime();
                for (int i = 0; i < 6; i++) {
                    calls.add(pool.submit(() -> {
                        ContextConfigHolder.CONTEXT_CONFIG.set(edited);
                        try {
                            barrier.await(5, TimeUnit.SECONDS);
                            return readDetail(topic, true);
                        } finally {
                            ContextConfigHolder.CONTEXT_CONFIG.remove();
                        }
                    }));
                }
                var results = Collections.newSetFromMap(new IdentityHashMap<Detail, Boolean>());
                for (var call : calls) {
                    results.add(call.get(15, TimeUnit.SECONDS));
                }
                var first = results.iterator().next();
                printRow("D3-6-threads", "SASL", first.visibleGroups(), first.totalPartitions(),
                        (System.nanoTime() - start) / 1_000_000, before, captureMetrics());
                assertEquals(1, results.size());
                assertFalse(first.fromCache());
                assertEquals(List.of(created.get(sasl)), first.groups().stream().map(g -> g.groupId())
                        .filter(id -> id.startsWith(prefix)).toList());
            } finally {
                pool.shutdownNow();
            }
        } finally {
            try {
                assertAll(created.entrySet().stream().map(entry -> () -> {
                    ContextConfigHolder.CONTEXT_CONFIG.set(entry.getKey());
                    topicConsumers.withAdminClient(admin -> admin.deleteConsumerGroups(List.of(entry.getValue())).all())
                            .get(15, TimeUnit.SECONDS);
                    assertTrue(topicConsumers.withAdminClient(admin -> admin.listGroups().all()).get(15, TimeUnit.SECONDS)
                            .stream().noneMatch(g -> g.groupId().startsWith(prefix)));
                }));
            } finally {
                ContextConfigHolder.CONTEXT_CONFIG.remove();
            }
        }
    }

    private Detail readDetail(String topic, boolean refresh) {
        var result = topicConsumers.getTopicConsumerDetail(topic, refresh);
        assertEquals(0, result.getCode(), result.getMsg());
        assertNull(result.getData().warning());
        return result.getData();
    }

    private void exercise(long clusterId, String name, Properties baseProps, boolean runScaleLimit) throws Exception {
        String topic = System.getenv("KCU_D2_" + name + "_TOPIC");
        String otherTopic = System.getenv("KCU_D2_" + name + "_OTHER_TOPIC");
        String bootstrap = System.getenv("KCU_" + name + "_BOOTSTRAP");
        assertNotEquals(topic, otherTopic);

        var context = new ContextConfig();
        context.setClusterInfoId(clusterId);
        context.setBootstrapServer(bootstrap);
        context.setProperties(baseProps);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);

        var adminProps = new Properties();
        adminProps.putAll(baseProps);
        adminProps.setProperty("bootstrap.servers", bootstrap);

        var prefix = "kcu-131d2-" + UUID.randomUUID().toString().substring(0, 8) + "-";
        var created = Collections.synchronizedList(new ArrayList<String>());

        try (Admin admin = Admin.create(adminProps)) {
            var topicDesc = admin.describeTopics(List.of(topic)).topicNameValues().get(topic).get(10, TimeUnit.SECONDS);
            int partitionCount = topicDesc.partitions().size();
            assertTrue(partitionCount >= 2, "Target topic needs >= 2 partitions: " + topic);
            var p0 = new TopicPartition(topic, 0);
            var p1 = new TopicPartition(topic, 1);
            var pLast = new TopicPartition(topic, partitionCount - 1);
            var otherP0 = new TopicPartition(otherTopic, 0);

            int existing = admin.listGroups(ListGroupsOptions.forConsumerGroups()).all().get(10, TimeUnit.SECONDS).size();
            // 预热缓存的 AdminClient，避免首次握手计入对比差值。
            topicConsumers.getTopicConsumerDetail(topic, true);

            String activeGroup = prefix + "0";
            try {
                // 为 3 个相关组写入提交位点：共用分区 + 一个组同时消费其他 Topic。
                var g0 = prefix + "0";
                var g1 = prefix + "1";
                var g2 = prefix + "2";
                admin.alterConsumerGroupOffsets(g0, Map.of(p0, new OffsetAndMetadata(0), p1, new OffsetAndMetadata(0)))
                        .all().get(10, TimeUnit.SECONDS);
                admin.alterConsumerGroupOffsets(g1, Map.of(p0, new OffsetAndMetadata(0), pLast, new OffsetAndMetadata(0)))
                        .all().get(10, TimeUnit.SECONDS);
                admin.alterConsumerGroupOffsets(g2, Map.of(p1, new OffsetAndMetadata(0), otherP0, new OffsetAndMetadata(0)))
                        .all().get(10, TimeUnit.SECONDS);
                created.addAll(List.of(g0, g1, g2));

                // 启动一个活跃 Consumer 成员加入 g0，验证成员分配信息。
                try (var activeConsumer = startMember(adminProps, activeGroup, topic)) {
                    for (int targetSize : List.of(50, 100)) {
                        ensureGroups(admin, prefix, created, targetSize, otherP0);
                        int visible = existing + targetSize;

                        // D1: 预检 + 确认查询全部消费组
                        var d1Before = captureMetrics();
                        long d1Start = System.nanoTime();
                        var preview = messageConsumers.query(new MessageConsumerService.Query(topic, 1, 0L, null, true, null));
                        assertEquals(0, preview.getCode(), preview.getMsg());
                        assertNotNull(preview.getData().confirmationToken());
                        var d1Res = messageConsumers.query(new MessageConsumerService.Query(
                                topic, 1, 0L, null, true, preview.getData().confirmationToken()));
                        long d1Ms = (System.nanoTime() - d1Start) / 1_000_000;
                        var d1After = captureMetrics();
                        assertEquals(0, d1Res.getCode(), d1Res.getMsg());
                        assertNull(d1Res.getData().warning());
                        assertEquals(3, d1Res.getData().rows().stream().filter(r -> r.groupId().startsWith(prefix)).count());
                        printRow("D1-all", name, visible, partitionCount, d1Ms, d1Before, d1After);

                        // D2 Cold: refresh=true
                        var d2ColdBefore = captureMetrics();
                        long d2ColdStart = System.nanoTime();
                        var coldRes = topicConsumers.getTopicConsumerDetail(topic, true);
                        long d2ColdMs = (System.nanoTime() - d2ColdStart) / 1_000_000;
                        var d2ColdAfter = captureMetrics();
                        assertEquals(0, coldRes.getCode(), coldRes.getMsg());
                        Detail cold = coldRes.getData();
                        assertFalse(cold.fromCache());
                        assertEquals(visible, cold.visibleGroups());
                        assertNull(cold.warning());
                        assertMatchedGroups(cold, prefix, g0, g1, g2, topic);
                        printRow("D2-cold", name, visible, partitionCount, d2ColdMs, d2ColdBefore, d2ColdAfter);

                        // D2 Warm: refresh=false (命中缓存，仅刷新候选组)
                        var d2WarmBefore = captureMetrics();
                        long d2WarmStart = System.nanoTime();
                        var warmRes = topicConsumers.getTopicConsumerDetail(topic, false);
                        long d2WarmMs = (System.nanoTime() - d2WarmStart) / 1_000_000;
                        var d2WarmAfter = captureMetrics();
                        assertEquals(0, warmRes.getCode(), warmRes.getMsg());
                        Detail warm = warmRes.getData();
                        assertTrue(warm.fromCache());
                        assertNull(warm.warning());
                        assertMatchedGroups(warm, prefix, g0, g1, g2, topic);
                        printRow("D2-warm", name, warm.visibleGroups(), partitionCount, d2WarmMs, d2WarmBefore, d2WarmAfter);
                    }

                    // 普通刷新和显式重扫可以合并，同一范围的 4 个请求均可完成。
                    var concPool = Executors.newFixedThreadPool(4);
                    var concBefore = captureMetrics();
                    long concStart = System.nanoTime();
                    var okCount = new AtomicInteger();
                    var busyCount = new AtomicInteger();
                    try {
                        var barrier = new CyclicBarrier(4);
                        var futures = new ArrayList<Future<?>>();
                        for (int i = 0; i < 4; i++) {
                            final int idx = i;
                            futures.add(concPool.submit(() -> {
                                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                                try {
                                    barrier.await(5, TimeUnit.SECONDS);
                                    var r = (idx % 2 == 0)
                                            ? topicConsumers.getTopicConsumerDetail(topic, true)
                                            : topicConsumers.getTopicConsumerDetail(topic, false);
                                    if (r.getCode() == 0) {
                                        okCount.incrementAndGet();
                                    } else if (r.getMsg() != null && r.getMsg().contains("繁忙")) {
                                        busyCount.incrementAndGet();
                                    } else {
                                        fail("Unexpected failure: " + r.getMsg());
                                    }
                                } catch (Exception e) {
                                    throw new RuntimeException(e);
                                } finally {
                                    ContextConfigHolder.CONTEXT_CONFIG.remove();
                                }
                            }));
                        }
                        for (var f : futures) {
                            f.get(15, TimeUnit.SECONDS);
                        }
                    } finally {
                        concPool.shutdownNow();
                    }
                    long concMs = (System.nanoTime() - concStart) / 1_000_000;
                    var concAfter = captureMetrics();
                    assertEquals(4, okCount.get());
                    System.out.printf("D2-conc-4t %s ok=%d busy=%d ms=%d req=%d inBytes=%d%n",
                            name, okCount.get(), busyCount.get(), concMs,
                            concAfter.requests() - concBefore.requests(),
                            concAfter.incomingBytes() - concBefore.incomingBytes());

                    // 离开活跃组，便于后续删除
                    assertNotNull(activeConsumer);
                }

                // 1,000 组满载与 1,001 组超限验证（在 SASL 12 分区集群实测）
                if (runScaleLimit) {
                    int targetFor1000 = Math.max(0, 1000 - existing);
                    ensureGroups(admin, prefix, created, targetFor1000, otherP0);
                    var b1000 = captureMetrics();
                    long t1000 = System.nanoTime();
                    var r1000 = topicConsumers.getTopicConsumerDetail(topic, true);
                    long ms1000 = (System.nanoTime() - t1000) / 1_000_000;
                    var a1000 = captureMetrics();
                    assertEquals(0, r1000.getCode(), r1000.getMsg());
                    assertEquals(1000, r1000.getData().visibleGroups());
                    assertEquals(3, r1000.getData().groups().stream().filter(g -> g.groupId().startsWith(prefix)).count());
                    assertNull(r1000.getData().warning());
                    printRow("D2-cold-1000", name, 1000, partitionCount, ms1000, b1000, a1000);

                    var bWarm1000 = captureMetrics();
                    long tWarm1000 = System.nanoTime();
                    var rWarm1000 = topicConsumers.getTopicConsumerDetail(topic, false);
                    long msWarm1000 = (System.nanoTime() - tWarm1000) / 1_000_000;
                    var aWarm1000 = captureMetrics();
                    assertEquals(0, rWarm1000.getCode(), rWarm1000.getMsg());
                    assertTrue(rWarm1000.getData().fromCache());
                    printRow("D2-warm-1000", name, rWarm1000.getData().visibleGroups(), partitionCount, msWarm1000, bWarm1000, aWarm1000);

                    // 1,001 组超限提示
                    ensureGroups(admin, prefix, created, targetFor1000 + 1, otherP0);
                    var overRes = topicConsumers.getTopicConsumerDetail(topic, true);
                    assertNotEquals(0, overRes.getCode());
                    assertTrue(overRes.getMsg().contains("1001"));
                    assertTrue(overRes.getMsg().contains("1000"));
                    System.out.printf("D2-over-limit %s msg=%s%n", name, overRes.getMsg());
                }
            } finally {
                deleteGroupsBatched(admin, created);
                assertTrue(admin.listGroups().all().get(15, TimeUnit.SECONDS).stream()
                        .noneMatch(g -> g.groupId().startsWith(prefix)));
                System.out.printf("D2 %s cleaned=%d%n", name, created.size());
            }
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    private KafkaConsumer<byte[], byte[]> startMember(Properties baseProps, String groupId, String topic) {
        var props = new Properties();
        props.putAll(baseProps);
        props.setProperty(ConsumerConfig.GROUP_ID_CONFIG, groupId);
        props.setProperty(ConsumerConfig.CLIENT_ID_CONFIG, "kcu-d2-member");
        props.setProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        var consumer = new KafkaConsumer<>(props, new ByteArrayDeserializer(), new ByteArrayDeserializer());
        consumer.subscribe(List.of(topic));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (consumer.assignment().isEmpty() && System.nanoTime() < deadline) {
            consumer.poll(Duration.ofMillis(100));
        }
        assertFalse(consumer.assignment().isEmpty(), "Active test member failed to get assignment");
        return consumer;
    }

    private void assertMatchedGroups(Detail detail, String prefix, String g0, String g1, String g2, String topic) {
        var matched = detail.groups().stream().filter(g -> g.groupId().startsWith(prefix)).toList();
        assertEquals(List.of(g0, g1, g2), matched.stream().map(g -> g.groupId()).toList());
        for (var g : matched) {
            assertTrue(g.lagComplete(), "Expected complete lag for " + g.groupId());
            assertNotNull(g.lag());
            assertTrue(g.data().stream().allMatch(p -> topic.equals(p.topic())));
        }
        assertTrue(matched.get(0).data().stream().anyMatch(p -> "kcu-d2-member".equals(p.clientId())),
                "Expected active member clientId on " + g0);
    }

    private void ensureGroups(Admin admin, String prefix, List<String> created, int target, TopicPartition otherP0) throws Exception {
        int current = created.size();
        if (current >= target) {
            return;
        }
        var pool = Executors.newFixedThreadPool(16);
        try {
            var futures = new ArrayList<Future<?>>();
            for (int i = current; i < target; i++) {
                final String groupId = prefix + i;
                futures.add(pool.submit(() -> {
                    try {
                        admin.alterConsumerGroupOffsets(groupId, Map.of(otherP0, new OffsetAndMetadata(0)))
                                .all().get(15, TimeUnit.SECONDS);
                        created.add(groupId);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                }));
            }
            for (var f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    private void deleteGroupsBatched(Admin admin, List<String> groups) throws Exception {
        for (int i = 0; i < groups.size(); i += 100) {
            var slice = groups.subList(i, Math.min(i + 100, groups.size()));
            admin.deleteConsumerGroups(slice).all().get(30, TimeUnit.SECONDS);
        }
    }

    private Metrics captureMetrics() {
        return topicConsumers.withAdminClient(admin -> {
            long requests = 0;
            long incoming = 0;
            long outgoing = 0;
            var nodeRequests = new HashMap<String, Long>();
            for (var entry : admin.metrics().entrySet()) {
                var name = entry.getKey();
                Object raw = entry.getValue().metricValue();
                if (!(raw instanceof Number num)) {
                    continue;
                }
                long val = num.longValue();
                if ("admin-client-metrics".equals(name.group())) {
                    if ("request-total".equals(name.name())) {
                        requests += val;
                    } else if ("incoming-byte-total".equals(name.name())) {
                        incoming += val;
                    } else if ("outgoing-byte-total".equals(name.name())) {
                        outgoing += val;
                    }
                } else if ("admin-client-node-metrics".equals(name.group()) && "request-total".equals(name.name())) {
                    String nodeId = name.tags().get("node-id");
                    if (nodeId != null) {
                        nodeRequests.merge(nodeId, val, Long::sum);
                    }
                }
            }
            return new Metrics(requests, incoming, outgoing, nodeRequests);
        });
    }

    private static void printRow(String label, String cluster, int groups, int partitions, long ms, Metrics before, Metrics after) {
        System.out.printf("BENCH %-13s cluster=%-5s groups=%-4d partitions=%-2d ms=%-4d req=%-3d nodes=%d inBytes=%-7d outBytes=%d%n",
                label, cluster, groups, partitions, ms,
                after.requests() - before.requests(),
                after.touchedNodes(before),
                after.incomingBytes() - before.incomingBytes(),
                after.outgoingBytes() - before.outgoingBytes());
    }
}
