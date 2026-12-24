package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.vo.MessageDetailVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.service.MessageConsumerService.Query;
import io.github.xxd763795151.kcu.service.MessageConsumerService.Result;
import io.github.xxd763795151.kcu.service.MessageService;
import io.github.xxd763795151.kcu.service.impl.MessageConsumerServiceImpl;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ListGroupsOptions;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 显式提供两个测试集群及各自的测试 Topic（分区 1 有 offset 0 的消息），可另指定无关 Topic 验证过滤。
 * 不写入消息，只设置本次随机组的位点，在 finally 中删除这些组。
 */
@EnabledIfEnvironmentVariable(named = "KCU_D1_PLAIN_TOPIC", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_D1_SASL_TOPIC", matches = ".+")
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:message_consumer_it",
        "kafka.config.consumer-confirm-threshold=50", "kafka.config.cache-admin-connection=true"})
class MessageConsumerIT {
    @Autowired MessageConsumerServiceImpl consumers;
    @Autowired MessageService messages;

    @Test void plainAndSasl() throws Exception {
        exercise(1L, "PLAIN", new Properties());
        var sasl = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getenv("KCU_SASL_CONFIG")))) {
            sasl.load(reader);
        }
        exercise(2L, "SASL", sasl);
    }

    private void exercise(long id, String name, Properties properties) throws Exception {
        String topic = System.getenv("KCU_D1_" + name + "_TOPIC");
        String other = System.getenv("KCU_D1_" + name + "_OTHER_TOPIC");
        if (other != null) {
            assertNotEquals(topic, other);
        }
        String bootstrap = System.getenv("KCU_" + name + "_BOOTSTRAP");
        var context = new ContextConfig();
        context.setClusterInfoId(id);
        context.setBootstrapServer(bootstrap);
        context.setProperties(properties);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
        var tp = new TopicPartition(topic, 1);
        var prefix = "kcu-131d1-" + UUID.randomUUID() + "-";
        var created = new ArrayList<String>();
        var props = new Properties();
        props.putAll(properties);
        props.setProperty("bootstrap.servers", bootstrap);
        try (Admin admin = Admin.create(props)) {
            var msg = new QueryMessage();
            msg.setTopic(topic);
            msg.setPartition(1);
            msg.setOffset(0);
            msg.setIncludeConsumers(false);
            var detail = (MessageDetailVO) messages.searchDetail(msg).getData();
            assertNotNull(detail);
            assertNull(detail.getConsumers());
            assertEquals(0, detail.getOffset());
            int existing = admin.listGroups(ListGroupsOptions.forConsumerGroups()).all().get(10, TimeUnit.SECONDS).size();
            try {
                for (int size : List.of(50, 100)) {
                    while (created.size() < size) {
                        int i = created.size();
                        var group = prefix + i;
                        var partition = i == 2 ? new TopicPartition(topic, 0) : tp;
                        if (i == 3 && other != null) {
                            partition = new TopicPartition(other, 0);
                        }
                        admin.alterConsumerGroupOffsets(group, Map.of(partition, new OffsetAndMetadata(i % 2)))
                                .all().get(10, TimeUnit.SECONDS);
                        created.add(group);
                    }
                    var single = query(topic, prefix + 1, null);
                    assertEquals("consumed", single.rows().get(0).status());
                    assertEquals("no_commit", query(topic, prefix + 2, null).rows().get(0).status());
                    long before = requests();
                    long start = System.nanoTime();
                    Result preview = query(topic, null, null);
                    long listed = System.nanoTime();
                    assertEquals(existing + size, preview.total());
                    assertNotNull(preview.confirmationToken());
                    assertTrue(preview.rows().isEmpty());
                    var result = query(topic, null, preview.confirmationToken());
                    long end = System.nanoTime();
                    assertEquals(size - (other == null ? 0 : 1),
                            result.rows().stream().filter(r -> r.groupId().startsWith(prefix)).count());
                    if (other != null) {
                        assertTrue(result.rows().stream().noneMatch(r -> r.groupId().equals(prefix + 3)));
                    }
                    assertNull(result.warning());
                    assertTrue(result.rows().stream().anyMatch(r -> r.groupId().equals(prefix + 0) && "unconsume".equals(r.status())));
                    assertTrue(result.rows().stream().anyMatch(r -> r.groupId().equals(prefix + 1) && "consumed".equals(r.status())));
                    assertTrue(result.rows().stream().anyMatch(r -> r.groupId().equals(prefix + 2) && "no_commit".equals(r.status())));
                    System.out.printf("D1 %s visible=%d matched=%d listMs=%d offsetsMs=%d adminRequests=%d%n", name, preview.total(), result.rows().size(),
                            (listed - start) / 1_000_000, (end - listed) / 1_000_000, requests() - before);
                }
                msg.setIncludeConsumers(true);
                var legacy = (MessageDetailVO) messages.searchDetail(msg).getData();
                assertNull(legacy.getConsumerWarning());
                assertEquals(other == null ? 99 : 98, legacy.getConsumers().stream().filter(r -> r.getGroupId().startsWith(prefix)).count());
            } finally {
                if (!created.isEmpty()) {
                    admin.deleteConsumerGroups(created).all().get(30, TimeUnit.SECONDS);
                    assertTrue(admin.listGroups().all().get(10, TimeUnit.SECONDS).stream()
                            .noneMatch(g -> g.groupId().startsWith(prefix)));
                    System.out.printf("D1 %s cleaned=%d%n", name, created.size());
                }
            }
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }

    private Result query(String topic, String groupId, String token) {
        var response = consumers.query(new Query(topic, 1, 0L, groupId, groupId == null, token));
        assertEquals(0, response.getCode(), response.getMsg());
        return response.getData();
    }

    private long requests() {
        return consumers.withAdminClient(admin -> admin.metrics().entrySet().stream()
                .filter(e -> "request-total".equals(e.getKey().name()) && "admin-client-metrics".equals(e.getKey().group()))
                .mapToLong(e -> ((Number) e.getValue().metricValue()).longValue()).sum());
    }
}
