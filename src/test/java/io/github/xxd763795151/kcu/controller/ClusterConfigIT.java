package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.config.TopicConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** 仅用于隔离集群。新建一个 Topic，使用随机的 SCRAM 用户与联合配额实体。 */
@EnabledIfEnvironmentVariable(named = "KCU_A2_TOPIC", matches = "kcu-140a2-.+")
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:cluster_config_it", "auth.enable=true",
        "auth.enable-cluster-authority=true", "log.print-controller-log=true"})
@ExtendWith(OutputCaptureExtension.class)
@Transactional
class ClusterConfigIT {
    private static final int PLAIN = 21;
    private static final int SASL = 22;
    private final String name = "kcu-" + UUID.randomUUID();
    private final Properties sasl = new Properties();
    @Autowired JdbcTemplate jdbc;
    private MockMvc mvc;
    private String token;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        try (var reader = Files.newBufferedReader(Path.of(System.getenv("KCU_SASL_CONFIG")))) {
            sasl.load(reader);
        }
        jdbc.update("insert into t_sys_user(username,role_ids) values ('config-it','1')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (21,'plain',?,'{}'),(22,'sasl',?,?)",
                System.getenv("KCU_PLAIN_BOOTSTRAP"), System.getenv("KCU_SASL_BOOTSTRAP"), ConvertUtil.toJsonString(sasl));
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,21),(1,22)");
        sasl.setProperty("bootstrap.servers", System.getenv("KCU_SASL_BOOTSTRAP"));
        var user = new Credentials();
        user.setUsername("config-it");
        user.setExpiration(System.currentTimeMillis() + 120000);
        token = AuthUtil.generateToken(auth.getSecret(), user);
    }

    @Test void clusterAndResourceConfigs() throws Exception {
        var topic = System.getenv("KCU_A2_TOPIC");
        try (var admin = Admin.create(Map.of("bootstrap.servers", System.getenv("KCU_PLAIN_BOOTSTRAP")))) {
            var cluster = admin.describeCluster();
            var id = cluster.clusterId().get(10, TimeUnit.SECONDS);
            var broker = cluster.nodes().get(10, TimeUnit.SECONDS).iterator().next().idString();
            call(PLAIN, get("/cluster").param("includeFenced", "true"))
                    .andExpect(jsonPath("$.data.clusterId").value(id))
                    .andExpect(jsonPath("$.data.fencedBrokersSupported").value(true));
            for (var path : List.of("/config/broker", "/config/broker/logger")) {
                call(PLAIN, get(path).param("brokerId", broker)).andExpect(jsonPath("$.data").isNotEmpty());
            }
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
            var resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
            var body = Map.of("entity", topic, "name", TopicConfig.RETENTION_MS_CONFIG, "value", "7200000");
            call(PLAIN, json(post("/config/topic"), body));
            // Controller 确认写入后，Broker 可能尚未应用元数据。只等待回读，不重复写入。
            await().atMost(10, TimeUnit.SECONDS).untilAsserted(() -> {
                var entry = retention(admin, resource);
                assertEquals(ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG, entry.source());
                assertEquals("7200000", entry.value());
            });
            call(PLAIN, get("/config/topic").param("topic", topic))
                    .andExpect(jsonPath("$.data[?(@.name == 'retention.ms' && @.value == '7200000')]").isNotEmpty());
            call(PLAIN, json(delete("/config/topic"), body));
            await().atMost(10, TimeUnit.SECONDS).untilAsserted(() ->
                    assertNotEquals(ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG, retention(admin, resource).source()));
        }
    }

    private ConfigEntry retention(Admin admin, ConfigResource resource) throws Exception {
        return admin.describeConfigs(List.of(resource)).values().get(resource)
                .get(10, TimeUnit.SECONDS).get(TopicConfig.RETENTION_MS_CONFIG);
    }

    @Test void scramCreationUpdateAndRemoval(CapturedOutput output) throws Exception {
        try (var admin = Admin.create(sasl)) {
            try {
                for (int i = 0; i < 2; i++) {
                    var password = UUID.randomUUID().toString();
                    call(SASL, json(post("/user"), Map.of("username", name, "password", password)));
                    assertTrue(admin.describeUserScramCredentials(List.of(name)).users()
                            .get(10, TimeUnit.SECONDS).contains(name));
                    var login = new Properties();
                    login.putAll(sasl);
                    login.setProperty("sasl.jaas.config", "org.apache.kafka.common.security.scram.ScramLoginModule"
                            + " required username=\"" + name + "\" password=\"" + password + "\";");
                    try (var client = Admin.create(login)) {
                        assertEquals(admin.describeCluster().clusterId().get(10, TimeUnit.SECONDS),
                                client.describeCluster().clusterId().get(10, TimeUnit.SECONDS));
                    }
                    assertTrue(password.equals(jdbc.queryForObject(
                            "select password from t_kafka_user where username=? and cluster_info_id=?", String.class, name, SASL)));
                    assertFalse(output.getAll().contains(password));
                }
                call(SASL, get("/user")).andExpect(jsonPath("$.data").value(org.hamcrest.Matchers.hasItem(name)));
            } finally {
                call(SASL, json(delete("/user"), Map.of("username", name)));
            }
            assertTrue(admin.describeUserScramCredentials(List.of(name)).users().get(10, TimeUnit.SECONDS).isEmpty());
        }
    }

    @Test void combinedQuotaChangesAreIsolatedByCluster() throws Exception {
        var types = List.of("user", "client-id");
        var names = List.of(name, name);
        var filter = Map.of("types", types, "names", List.of("", name));
        var target = Map.of("type", "user&client-id", "types", types, "names", names);
        try {
            call(SASL, json(post("/client/quota"), Map.of("type", "user&client-id", "types", types,
                    "names", names, "producerRate", "1024", "consumerRate", "4096")));
            call(SASL, json(post("/client/quota/list"), filter))
                    .andExpect(jsonPath("$.data[0].producerRate").value("1.0 KB"));
            call(SASL, json(post("/client/quota"), Map.of("type", "user&client-id", "types", types,
                    "names", names, "consumerRate", "2048", "deleteConfigs", List.of("producerRate"))));
            call(SASL, json(post("/client/quota/list"), filter))
                    .andExpect(jsonPath("$.data[0].consumerRate").value("2.0 KB"))
                    .andExpect(jsonPath("$.data[0].producerRate").value(""));
            call(PLAIN, json(post("/client/quota/list"), filter)).andExpect(jsonPath("$.data").isEmpty());
        } finally {
            call(SASL, json(delete("/client/quota"), target));
        }
        call(SASL, json(post("/client/quota/list"), filter)).andExpect(jsonPath("$.data").isEmpty());
    }

    private MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, Object body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(ConvertUtil.toJsonString(body));
    }

    private ResultActions call(int id, MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("X-Auth-Token", token).header("X-Cluster-Info-Id", id))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }
}
