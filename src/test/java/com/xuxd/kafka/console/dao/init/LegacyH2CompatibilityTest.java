package com.xuxd.kafka.console.dao.init;

import com.xuxd.kafka.console.KafkaConsoleUiApplication;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.utils.ConvertUtil;
import com.xuxd.kafka.console.utils.GsonUtil;
import com.xuxd.kafka.console.utils.UUIDStrUtil;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LegacyH2CompatibilityTest {

    private static final String LEGACY_ALIGNMENT_DDL = """
            CREATE TABLE IF NOT EXISTS T_MIN_OFFSET_ALIGNMENT
            (
                ID          IDENTITY     NOT NULL,
                GROUP_ID    VARCHAR(128) NOT NULL DEFAULT '',
                TOPIC       VARCHAR(128) NOT NULL DEFAULT '',
                THAT_OFFSET VARCHAR(512) NOT NULL DEFAULT '',
                THIS_OFFSET VARCHAR(512) NOT NULL DEFAULT '',
                UPDATE_TIME TIMESTAMP    NOT NULL DEFAULT NOW(),
                PRIMARY KEY (ID),
                UNIQUE (GROUP_ID, TOPIC)
            );
            """;

    @Test
    void freshFileDatabaseInitializesWithoutRetiredTable(@TempDir Path tempDir) {
        String dbUrl = h2FileUrl(tempDir.resolve("fresh-console"));
        try (ConfigurableApplicationContext context = startApp(dbUrl)) {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            List<String> tables = jdbc.queryForList(
                    "select upper(table_name) from information_schema.tables where upper(table_schema) = 'PUBLIC'",
                    String.class);
            assertThat(tables).doesNotContain("T_MIN_OFFSET_ALIGNMENT");
            assertThat(tables).contains(
                    "T_KAFKA_USER",
                    "T_CLUSTER_INFO",
                    "T_SYS_PERMISSION",
                    "T_SYS_ROLE",
                    "T_SYS_USER",
                    "T_CLUSTER_ROLE_RELATION"
            );
            assertThat(jdbc.queryForObject("select count(*) from t_sys_user", Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from t_sys_role", Long.class)).isEqualTo(2L);
            assertThat(jdbc.queryForObject("select count(*) from t_sys_permission", Long.class)).isGreaterThan(0L);
        }
    }

    @Test
    void legacyFileDatabaseCopyStartsCleanlyAndPreservesHistoricalAlignmentRows(@TempDir Path tempDir) throws Exception {
        Path legacyOrigin = tempDir.resolve("legacy-origin");
        seedLegacyDatabase(h2FileUrl(legacyOrigin));

        Path legacyCopy = tempDir.resolve("legacy-copy");
        Files.copy(
                tempDir.resolve("legacy-origin.mv.db"),
                tempDir.resolve("legacy-copy.mv.db")
        );

        try (ConfigurableApplicationContext context = startApp(h2FileUrl(legacyCopy))) {
            JdbcTemplate jdbc = context.getBean(JdbcTemplate.class);
            int port = ((WebServerApplicationContext) context).getWebServer().getPort();

            List<Map<String, Object>> beforeRows = queryAlignmentRows(jdbc);
            assertThat(beforeRows).hasSize(2);
            assertThat(beforeRows.get(0)).containsEntry("GROUP_ID", "legacy-group-a")
                    .containsEntry("TOPIC", "orders")
                    .containsEntry("THAT_OFFSET", "{\"0\":\"10\",\"1\":\"20\"}")
                    .containsEntry("THIS_OFFSET", "{\"0\":\"100\",\"1\":\"200\"}");
            assertThat(beforeRows.get(1)).containsEntry("GROUP_ID", "legacy-group-b")
                    .containsEntry("TOPIC", "payments")
                    .containsEntry("THAT_OFFSET", "{\"0\":\"5\"}")
                    .containsEntry("THIS_OFFSET", "{\"0\":\"55\"}");

            HttpClient http = HttpClient.newHttpClient();
            String token = login(http, port, "legacy-admin", "legacy-pass");

            // 既有集群配置、用户和角色仍可正常读取和导出。
            HttpResponse<String> clustersResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/cluster/info"))
                            .timeout(Duration.ofSeconds(10))
                            .header("X-Auth-Token", token)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, clustersResp.statusCode());
            assertThat(clustersResp.body()).contains("legacy-cluster");

            HttpResponse<String> exportResp = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/op/console/export"))
                            .timeout(Duration.ofSeconds(10))
                            .header("X-Auth-Token", token)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, exportResp.statusCode());
            assertThat(exportResp.body()).contains("legacy-cluster", "legacy-admin");

            // 四个下线接口均无业务路由，且调用不会修改历史表数据。
            String payload = "{\"address\":\"127.0.0.1:9099\",\"groupId\":\"legacy-group-a\",\"topic\":\"orders\",\"properties\":{}}";
            assertRetiredStatus(http, port, token, "POST", "/op/sync/min/offset/alignment", payload);
            assertRetiredStatus(http, port, token, "GET", "/op/sync/alignment/list", null);
            assertRetiredStatus(http, port, token, "DELETE", "/op/sync/alignment?id=1", null);
            assertRetiredStatus(http, port, token, "POST", "/op/sync/consumer/offset", payload);

            List<Map<String, Object>> afterRows = queryAlignmentRows(jdbc);
            assertThat(afterRows).isEqualTo(beforeRows);
        }
    }

    private void seedLegacyDatabase(String dbUrl) throws Exception {
        JdbcDataSource ds = new JdbcDataSource();
        ds.setURL(dbUrl);
        ds.setUser("kafka");
        ds.setPassword("1234567890");
        try (Connection conn = ds.getConnection()) {
            ScriptUtils.executeSqlScript(conn, new ClassPathResource("db/schema-h2.sql"));
            try (Statement st = conn.createStatement()) {
                st.execute(LEGACY_ALIGNMENT_DDL);
                st.execute("""
                        INSERT INTO T_MIN_OFFSET_ALIGNMENT(ID, GROUP_ID, TOPIC, THAT_OFFSET, THIS_OFFSET, UPDATE_TIME) VALUES
                        (1, 'legacy-group-a', 'orders', '{"0":"10","1":"20"}', '{"0":"100","1":"200"}', TIMESTAMP '2025-05-01 10:00:00'),
                        (2, 'legacy-group-b', 'payments', '{"0":"5"}', '{"0":"55"}', TIMESTAMP '2025-05-02 12:30:00')
                        """);
                st.execute("""
                        INSERT INTO T_CLUSTER_INFO(ID, CLUSTER_NAME, ADDRESS, PROPERTIES) VALUES
                        (7, 'legacy-cluster', '127.0.0.1:9092', '')
                        """);
                st.execute("""
                        INSERT INTO t_sys_role(ID, role_name, description, permission_ids) VALUES
                        (1, '超级管理员', 'legacy super role', '161,162,163,164,165,172,173')
                        """);
                String salt = "legacy-salt-001";
                String encrypted = UUIDStrUtil.generate("legacy-pass", salt);
                st.execute(String.format(
                        "INSERT INTO t_sys_user(ID, username, password, salt, role_ids) VALUES (1, 'legacy-admin', '%s', '%s', '1')",
                        encrypted, salt));
                st.execute("INSERT INTO t_cluster_role_relation(ID, ROLE_ID, CLUSTER_INFO_ID) VALUES (1, 1, 7)");
            }
        }
    }

    private ConfigurableApplicationContext startApp(String dbUrl) {
        return new SpringApplicationBuilder(KafkaConsoleUiApplication.class)
                .web(WebApplicationType.SERVLET)
                .run(
                        "--server.port=0",
                        "--server.address=127.0.0.1",
                        "--spring.datasource.url=" + dbUrl,
                        "--spring.datasource.username=kafka",
                        "--spring.datasource.password=1234567890",
                        "--spring.sql.init.mode=always",
                        "--auth.enable=true",
                        "--auth.enable-cluster-authority=true",
                        "--auth.reload-permission=true",
                        "--kafka.config.bootstrap-server="
                );
    }

    private List<Map<String, Object>> queryAlignmentRows(JdbcTemplate jdbc) {
        return jdbc.queryForList(
                "SELECT ID, GROUP_ID, TOPIC, THAT_OFFSET, THIS_OFFSET, UPDATE_TIME FROM T_MIN_OFFSET_ALIGNMENT ORDER BY ID");
    }

    @SuppressWarnings("unchecked")
    private String login(HttpClient http, int port, String username, String password) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/auth/login"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(ConvertUtil.toJsonString(
                        Map.of("username", username, "password", password))))
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, resp.statusCode());
        ResponseData result = GsonUtil.INSTANCE.get().fromJson(resp.body(), ResponseData.class);
        assertEquals(0, result.getCode());
        Map<String, Object> data = (Map<String, Object>) result.getData();
        return String.valueOf(data.get("token"));
    }

    private void assertRetiredStatus(HttpClient http, int port, String token,
                                     String method, String path, String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Auth-Token", token)
                .header("X-Cluster-Info-Id", "7");
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertTrue(resp.statusCode() == 404 || resp.statusCode() == 405,
                () -> method + " " + path + " expected 404/405 but got " + resp.statusCode() + ": " + resp.body());
    }

    private String h2FileUrl(Path path) {
        return "jdbc:h2:file:" + path.toAbsolutePath().toString().replace('\\', '/');
    }
}
