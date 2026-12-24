package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.MessageFilter;
import io.github.xxd763795151.kcu.beans.MessageSearchLimits;
import io.github.xxd763795151.kcu.beans.MessageSearchResult;
import io.github.xxd763795151.kcu.beans.QueryMessage;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import io.github.xxd763795151.kcu.beans.vo.ConsumerRecordVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.client.ClientCacheKey;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 在隔离集群新建三分区测试 Topic，不复用已有数据。 */
@EnabledIfEnvironmentVariable(named = "KCU_G_TOPIC", matches = "kcu-131g-.+")
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
class MessageLatestIT {
    @Test
    void committedSnapshotWithMarkersAbortsAndAdditionalWrites() throws Exception {
        String topic = System.getenv("KCU_G_TOPIC");
        String bootstrap = System.getenv("KCU_PLAIN_BOOTSTRAP");
        var ctx = new ContextConfig();
        ctx.setClusterInfoId(1L);
        ctx.setBootstrapServer(bootstrap);
        ctx.getProperties().setProperty("isolation.level", "read_committed");
        ContextConfigHolder.CONTEXT_CONFIG.set(ctx);
        var cfg = new KafkaConfig();
        cfg.setCacheAdminConnection(false);
        var limits = MessageSearchLimits.forRequest(5000, 10000);
        try (var admin = Admin.create(Map.of("bootstrap.servers", bootstrap));
             var tx = new KafkaProducer<>(Map.of("bootstrap.servers", bootstrap, "transactional.id", "kcu-" + UUID.randomUUID()),
                     new StringSerializer(), new StringSerializer());
             var producer = new KafkaProducer<>(Map.of("bootstrap.servers", bootstrap),
                     new StringSerializer(), new StringSerializer())) {
            admin.createTopics(List.of(new NewTopic(topic, 3, (short) 1))).all().get(15, TimeUnit.SECONDS);
            tx.initTransactions();
            tx.beginTransaction();
            tx.send(new ProducerRecord<>(topic, 0, "a", "first"));
            tx.send(new ProducerRecord<>(topic, 0, "b", "second"));
            tx.commitTransaction();
            tx.beginTransaction();
            tx.send(new ProducerRecord<>(topic, 0, "aborted", "hidden")).get(10, TimeUnit.SECONDS);
            tx.abortTransaction();
            producer.send(new ProducerRecord<>(topic, 0, "c", "last"));
            producer.send(new ProducerRecord<>(topic, 1, null, null));
            producer.send(new ProducerRecord<>(topic, 1, "中".repeat(100), "x".repeat(65537)));
            producer.flush();

            MessageConsole appending = new MessageConsole(cfg) {
                @Override
                public KafkaConsumer<byte[], byte[]> createConsumer(ClientCacheKey key) {
                    // 位点快照已固定，在第一次 poll 前追加，必须排除在本次查询之外。
                    for (int i = 0; i < 12; i++) {
                        producer.send(new ProducerRecord<>(topic, 0, "order-" + i, "body-" + i));
                    }
                    producer.flush();
                    return super.createConsumer(key);
                }
            };
            var all = List.of(new TopicPartition(topic, -1));
            var result = appending.searchLatest(all, 3, limits, new MessageFilter());
            assertFalse(result.isFailed(), result.getErrorMessage());
            assertFalse(result.isTruncated(), result.buildTruncationMessage(limits));
            assertEquals(5, result.getSearchNum());
            assertEquals(List.of(5L, 1L, 0L, 1L, 0L), result.getRecords().stream().map(ConsumerRecordVO::getOffset).toList());
            assertEquals(List.of(new MessageSearchResult.PartitionWindow(0, 3, "FILLED"),
                    new MessageSearchResult.PartitionWindow(1, 2, "EXHAUSTED"),
                    new MessageSearchResult.PartitionWindow(2, 0, "EXHAUSTED")), result.getWindows());
            assertEquals("中".repeat(85), result.getRecords().get(3).getKeyPreview());
            assertTrue(result.getRecords().get(3).isKeyTruncated());
            assertEquals(300, result.getRecords().get(3).getKeySize());
            assertEquals(65537, result.getRecords().get(3).getValueSize());

            var console = new MessageConsole(cfg);
            var query = new QueryMessage();
            query.setFilter(FilterType.BODY);
            query.setRegex(true);
            query.setValue("^body-1[01]$");
            var regex = MessageFilter.from(query, Map.of("String", new StringDeserializer()));
            var filtered = console.searchLatest(all, 2, limits, regex);
            assertEquals(4, filtered.getSearchNum());
            assertEquals(1, filtered.getRegexSkipped());
            assertEquals(List.of(17L, 16L), filtered.getRecords().stream().map(ConsumerRecordVO::getOffset).toList());

            query.setFilter(FilterType.KEY);
            query.setRegex(false);
            query.setValue("order-9");
            var byKey = MessageFilter.from(query, Map.of("String", new StringDeserializer()));
            var lastTwo = console.searchLatest(List.of(new TopicPartition(topic, 0)), 2, limits, byKey);
            assertEquals(2, lastTwo.getSearchNum());
            assertTrue(lastTwo.getRecords().isEmpty());
            assertFalse(lastTwo.isTruncated());
        } finally {
            ContextConfigHolder.CONTEXT_CONFIG.remove();
        }
    }
}
