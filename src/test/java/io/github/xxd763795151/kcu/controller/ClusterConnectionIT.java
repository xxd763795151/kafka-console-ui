package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_PLAIN_CONTROLLER", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
@EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:connection_it",
        "auth.enable=true", "auth.enable-cluster-authority=true", "log.print-controller-log=true"})
@ExtendWith(OutputCaptureExtension.class)
class ClusterConnectionIT {
    @Autowired JdbcTemplate jdbc;
    private MockMvc mvc;
    private String token;

    @Test void testBeforeSaving(CapturedOutput output, @Autowired WebApplicationContext context,
            @Autowired AuthFilter login, @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) throws Exception {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('probe-it','1')");
        var user = new Credentials();
        user.setUsername("probe-it");
        user.setExpiration(System.currentTimeMillis() + 120000);
        token = AuthUtil.generateToken(auth.getSecret(), user);

        String plain = System.getenv("KCU_PLAIN_BOOTSTRAP");
        String sasl = System.getenv("KCU_SASL_BOOTSTRAP");
        String props = Files.readString(Path.of(System.getenv("KCU_SASL_CONFIG")));
        var before = jdbc.queryForList("select * from t_cluster_info");
        var plainForm = Map.of("clusterName", "plain", "address", plain, "properties",
                "bootstrap.servers=127.0.0.1:1\nbootstrap.controllers=" + System.getenv("KCU_PLAIN_CONTROLLER"));
        var saslForm = Map.of("clusterName", "sasl", "address", sasl, "properties", props);
        // 同一 JVM 的其他用例可能已缓存 Admin。只检查本轮探测新建的线程是否全部退出。
        var existingThreads = Thread.getAllStackTraces().keySet();
        var plainId = probe(plainForm, true);
        var saslId = probe(saslForm, true);
        assertNotEquals(plainId, saslId);

        var bad = props + "\nsasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule"
                + " required username=\"probe-invalid\" password=\"private-negative\";";
        probe(Map.of("address", sasl, "properties", bad), false);
        probe(Map.of("address", "127.0.0.1:1", "properties", "request.timeout.ms=500"), false);
        assertEquals(plainId, probe(Map.of("address", plain, "properties",
                "request.timeout.ms=1500\nbootstrap.controllers=127.0.0.1:1"), false));
        assertEquals(before, jdbc.queryForList("select * from t_cluster_info"));
        await().atMost(5, TimeUnit.SECONDS).until(() -> Thread.getAllStackTraces().keySet().stream()
                .noneMatch(t -> t.getName().startsWith("kafka-admin-client-thread") && !existingThreads.contains(t)));
        assertFalse(output.getAll().contains("private-negative"));
        assertFalse(output.getAll().contains("ScramLoginModule"));
        saveAndRead(plainForm, plainId);
        saveAndRead(saslForm, saslId);
    }

    private String probe(Map<String, String> form, boolean success) throws Exception {
        var response = mvc.perform(post("/cluster/info/test").header("X-Auth-Token", token)
                        .contentType(MediaType.APPLICATION_JSON).content(ConvertUtil.toJsonString(form)))
                .andExpect(status().isOk()).andExpect(content().string(not(containsString("private-negative"))))
                .andExpect(jsonPath("$.code").value(success ? 0 : -9999))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var data = JsonMapper.shared().readTree(response).required("data");
        var broker = data.required("broker");
        System.out.printf("Probe %s ms, broker=%s%n", data.get("elapsedMs"), broker.get("message"));
        if (!broker.required("connected").booleanValue()) {
            return null;
        }
        String id = broker.required("clusterId").stringValue();
        if (form.get("properties").contains("bootstrap.controllers=")) {
            var controller = data.required("controller");
            assertEquals(success, controller.required("connected").booleanValue());
            if (success) {
                assertEquals(id, controller.required("clusterId").stringValue());
            }
        }
        return id;
    }

    private void saveAndRead(Map<String, String> form, String id) throws Exception {
        mvc.perform(post("/cluster/info").header("X-Auth-Token", token)
                        .contentType(MediaType.APPLICATION_JSON).content(ConvertUtil.toJsonString(form)))
                .andExpect(jsonPath("$.code").value(0));
        var saved = jdbc.queryForObject("select id from t_cluster_info where cluster_name=?", Long.class, form.get("clusterName"));
        mvc.perform(get("/cluster").header("X-Auth-Token", token).header("X-Cluster-Info-Id", saved))
                .andExpect(jsonPath("$.data.clusterId").value(id));
    }
}
