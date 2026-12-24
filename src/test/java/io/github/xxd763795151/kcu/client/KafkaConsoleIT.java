package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** 仅在隔离的 Kafka 4.4 测试集群运行，创建独占的两分区 Topic，使用随机消费组。 */
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_A_TOPIC", matches = "kcu-140a-.+")
class KafkaConsoleIT {
    @Test
    void brokerVersionsAndTimestampOffsetsAcrossConsoles() throws Exception {
        var topic = System.getenv("KCU_A_TOPIC");
        var context = new ContextConfig();
        context.setClusterInfoId(1L);
        context.setBootstrapServer(System.getenv("KCU_PLAIN_BOOTSTRAP"));
        context.setRequestTimeoutMs(10000);
        var config = new KafkaConfig();
        config.setCacheAdminConnection(true);
        config.setCacheProducerConnection(true);
        var group = "kcu-140a-" + UUID.randomUUID();
        var first = new TopicPartition(topic, 0);
        var empty = new TopicPartition(topic, 1);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
        try (var admin = Admin.create(KafkaConsole.getProps())) {
            var versions = new ClusterConsole(config).listBrokerVersionInfo();
            var nodes = admin.describeCluster().nodes().get(10, TimeUnit.SECONDS);
            assertFalse(nodes.isEmpty());
            assertEquals(nodes.size(), versions.size());
            for (var node : nodes) {
                var row = BrokerApiVersionVO.from(node, versions.get(node));
                assertEquals("4.4", row.getBrokerVersion());
                assertTrue(row.getSupportNums() > 0);
            }

            admin.createTopics(List.of(new NewTopic(topic, 2, (short) 1))).all().get(15, TimeUnit.SECONDS);
            var messages = new MessageConsole(config);
            for (int i = 0; i < 2; i++) {
                var sent = messages.send(topic, 0, "key", "v" + i, 1, new String[0], new String[0], true);
                assertTrue(sent.success(), sent.message());
            }
            var topics = new TopicConsole(config);
            assertEquals(Map.of(first, 0L, empty, 0L), topics.getOffsetForTimestamp(topic, 0L));
            assertEquals(Map.of(first, 2L, empty, 0L), topics.getOffsetForTimestamp(topic, Long.MAX_VALUE));

            var reset = new ConsumerConsole(config).resetOffsetByTimestamp(group, List.of(first, empty), Long.MAX_VALUE);
            assertTrue(reset.success(), reset.message());
            try {
                var offsets = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata()
                        .get(10, TimeUnit.SECONDS);
                assertEquals(2L, offsets.get(first).offset());
                assertEquals(0L, offsets.get(empty).offset());
            } finally {
                admin.deleteConsumerGroups(List.of(group)).all().get(10, TimeUnit.SECONDS);
            }
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }
}
