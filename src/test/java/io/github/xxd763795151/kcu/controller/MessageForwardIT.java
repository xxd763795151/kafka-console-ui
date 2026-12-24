package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.io.StringReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 显式指定两个测试集群后执行 -Dtest=MessageForwardIT。每轮创建并保留三个独立 Topic。
 */
@EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "spring.datasource.url=jdbc:h2:mem:forward_it",
        "auth.enable=true", "auth.enable-cluster-authority=true", "log.print-controller-log=true"
})
class MessageForwardIT {
    @LocalServerPort private int port;
    @Autowired private AuthConfig auth;
    @Autowired private JdbcTemplate jdbc;
    private final HttpClient http = HttpClient.newHttpClient();
    private String token;

    @Test
    void roundTripThroughBothBrokers(CapturedOutput output) throws Exception {
        String plainAddress = System.getenv("KCU_PLAIN_BOOTSTRAP");
        String saslAddress = System.getenv("KCU_SASL_BOOTSTRAP");
        String settings = Files.readString(Path.of(System.getenv("KCU_SASL_CONFIG")));
        Properties plain = new Properties();
        plain.setProperty("bootstrap.servers", plainAddress);
        Properties sasl = new Properties();
        sasl.load(new StringReader(settings));
        sasl.setProperty("bootstrap.servers", saslAddress);
        String prefix = "kcu-131a-" + UUID.randomUUID().toString().substring(0, 8);
        String source = prefix + "-source";
        String relay = prefix + "-relay";
        String back = prefix + "-return";
        try (Admin first = Admin.create(plain); Admin second = Admin.create(sasl)) {
            assertNotEquals(first.describeCluster().clusterId().get(10, TimeUnit.SECONDS),
                    second.describeCluster().clusterId().get(10, TimeUnit.SECONDS));
            first.createTopics(List.of(new NewTopic(source, 2, (short) 1), new NewTopic(back, 1, (short) 1)))
                    .all().get(15, TimeUnit.SECONDS);
            second.createTopics(List.of(new NewTopic(relay, 2, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }

        jdbc.update("insert into t_sys_user(username,role_ids) values ('forward-it','1')");
        Credentials credentials = new Credentials();
        credentials.setUsername("forward-it");
        credentials.setExpiration(System.currentTimeMillis() + 120000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
        post("/cluster/info", 0, Map.of("clusterName", "plain", "address", plainAddress), 0);
        post("/cluster/info", 0, Map.of("clusterName", "sasl", "address", saslAddress, "properties",
                settings + "\nbootstrap.servers=127.0.0.1:1\nrequest.timeout.ms=8000\nmax.block.ms=10000"), 0);
        long plainId = clusterId("plain");
        long saslId = clusterId("sasl");

        var original = new ProducerRecord<>(source, 1, new byte[]{0, -1, 1}, new byte[]{-2, 0, 1, 127});
        original.headers().add("dup", new byte[]{-1, 0}).add("dup", null).add("empty", new byte[0]);
        try (var producer = new KafkaProducer<>(plain, new ByteArraySerializer(), new ByteArraySerializer())) {
            assertEquals(0L, producer.send(original).get(15, TimeUnit.SECONDS).offset());
        }
        var outbound = Map.of("message", Map.of("topic", source, "partition", 1, "offset", 0),
                "targetClusterId", saslId, "targetTopic", relay, "samePartition", true);
        post("/message/forward", plainId, outbound, 0);
        verifyCopy(sasl, relay, 1, original);
        post("/message/forward", saslId, Map.of("message", Map.of("topic", relay, "partition", 1, "offset", 0),
                "targetClusterId", plainId, "targetTopic", back, "samePartition", false), 0);
        verifyCopy(plain, back, 0, original);

        // 使用临时连接模拟目标认证失败，原连接与两端的 Broker 配置保持不变。
        post("/cluster/info", 0, Map.of("clusterName", "invalid", "address", saslAddress, "properties",
                settings + "\nmax.block.ms=5000\nsasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule"
                        + " required username=\"kcu-invalid\" password=\"private-negative\";"), 0);
        post("/message/forward", plainId, Map.of("message", outbound.get("message"),
                "targetClusterId", clusterId("invalid"), "targetTopic", relay, "samePartition", true),
                ResponseData.FAILED_CODE);
        verifyCopy(sasl, relay, 1, original);
        assertTrue(output.getAll().contains("操作=消息转发 结果=失败"));
        assertFalse(output.getAll().contains("private-negative"));
        assertFalse(output.getAll().contains("sasl.jaas.config"));
        assertFalse(output.getAll().contains("ScramLoginModule"));
    }

    private long clusterId(String name) {
        return jdbc.queryForObject("select id from t_cluster_info where cluster_name=?", Long.class, name);
    }

    private void post(String path, long sourceId, Map<String, ?> body, int expectedCode) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(30)).header("Content-Type", "application/json")
                .header("X-Auth-Token", token).header("X-Cluster-Info-Id", Long.toString(sourceId))
                .POST(HttpRequest.BodyPublishers.ofString(ConvertUtil.toJsonString(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertFalse(response.body().contains("private-negative"));
        assertFalse(response.body().contains("ScramLoginModule"));
        var result = JsonMapper.shared().readValue(response.body(), ResponseData.class);
        assertEquals(expectedCode, result.getCode());
    }

    private void verifyCopy(Properties settings, String topic, int partition,
                            ProducerRecord<byte[], byte[]> original) {
        var tp = new TopicPartition(topic, partition);
        var props = new Properties();
        props.putAll(settings);
        props.setProperty("enable.auto.commit", "false");
        try (var reader = new KafkaConsumer<>(props, new ByteArrayDeserializer(), new ByteArrayDeserializer())) {
            reader.assign(List.of(tp));
            assertEquals(1L, reader.endOffsets(List.of(tp)).get(tp));
            reader.seek(tp, 0);
            var rows = reader.poll(Duration.ofSeconds(10)).records(tp);
            assertEquals(1, rows.size());
            var row = rows.get(0);
            assertEquals(topic, row.topic());
            assertEquals(partition, row.partition());
            assertEquals(0L, row.offset());
            assertArrayEquals(original.key(), row.key());
            assertArrayEquals(original.value(), row.value());
            assertArrayEquals(original.headers().toArray(), row.headers().toArray());
            System.out.printf("Verified %s partition=%d offset=%d headers=%d%n",
                    topic, partition, row.offset(), row.headers().toArray().length);
        }
    }
}
