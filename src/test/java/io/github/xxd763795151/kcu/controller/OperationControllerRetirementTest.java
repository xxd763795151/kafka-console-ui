package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.ConsoleData;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.client.ConsumerConsole;
import io.github.xxd763795151.kcu.client.MessageConsole;
import io.github.xxd763795151.kcu.client.OperationConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.anyOf;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:op_retirement;DB_CLOSE_DELAY=-1",
        "auth.enable=true",
        "auth.enable-cluster-authority=true",
        "log.print-controller-log=true"
})
@Transactional
class OperationControllerRetirementTest {

    private static final Set<String> RETIRED_PATHS = Set.of(
            "/op/sync/min/offset/alignment",
            "/op/sync/alignment/list",
            "/op/sync/alignment",
            "/op/sync/consumer/offset"
    );

    @Autowired private JdbcTemplate jdbc;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping handlerMapping;
    @MockitoBean private OperationConsole operationConsole;
    @MockitoBean private ConsumerConsole consumerConsole;
    @MockitoBean private TopicConsole topicConsole;
    @MockitoBean private MessageConsole messageConsole;

    private MockMvc mvc;
    private String adminToken;
    private String limitedToken;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('op-admin','1'), ('op-basic','2')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (11,'primary','127.0.0.1:9092','')");
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,11),(2,11)");
        adminToken = issueToken(auth, "op-admin");
        limitedToken = issueToken(auth, "op-basic");
    }

    private String issueToken(AuthConfig auth, String username) {
        Credentials credentials = new Credentials();
        credentials.setUsername(username);
        credentials.setExpiration(System.currentTimeMillis() + 60_000);
        return AuthUtil.generateToken(auth.getSecret(), credentials);
    }

    @Test
    void retiredSyncAndAlignmentEndpointsHaveNoRouteAndNeverTouchKafka() throws Exception {
        Set<String> registeredPaths = handlerMapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .collect(Collectors.toSet());
        assertThat(registeredPaths).doesNotContainAnyElementsOf(RETIRED_PATHS);
        assertThat(registeredPaths).noneMatch(path -> path.startsWith("/op/sync"));

        String syncBody = """
                {"address":"127.0.0.1:9094","groupId":"orders-group","topic":"orders","properties":{}}
                """;
        List<MockHttpServletRequestBuilder> requests = List.of(
                post("/op/sync/min/offset/alignment").contentType(MediaType.APPLICATION_JSON).content(syncBody),
                get("/op/sync/alignment/list"),
                delete("/op/sync/alignment").param("id", "1"),
                post("/op/sync/consumer/offset").contentType(MediaType.APPLICATION_JSON).content(syncBody)
        );
        for (MockHttpServletRequestBuilder request : requests) {
            mvc.perform(request.header("X-Auth-Token", adminToken).header("X-Cluster-Info-Id", "11"))
                    .andExpect(status().is(anyOf(is(404), is(405))));
        }
        verifyNoInteractions(operationConsole, consumerConsole, topicConsole, messageConsole);
    }

    @Test
    void freshSchemaSkipsRetiredAlignmentTableAndKeepsActiveTables() {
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
    }

    @Test
    void consoleExportAndImportWorkWithoutAlignmentTableAndRespectPermissions() throws Exception {
        byte[] exported = mvc.perform(get("/op/console/export").header("X-Auth-Token", adminToken))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsByteArray();

        JsonMapper mapper = JsonMapper.shared();
        ConsoleData data = mapper.readValue(exported, ConsoleData.class);
        assertThat(data.getClusterInfoList()).extracting(ClusterInfoDO::getClusterName).contains("primary");
        assertThat(data.getSysUserList()).isNotEmpty();
        assertThat(data.getSysRoleList()).isNotEmpty();

        ClusterInfoDO extra = new ClusterInfoDO();
        extra.setId(99L);
        extra.setClusterName("imported-cluster");
        extra.setAddress("127.0.0.1:9099");
        extra.setProperties("");
        data.getClusterInfoList().add(extra);

        MockMultipartFile file = new MockMultipartFile(
                "file",
                "kafka-console-ui-export.json",
                MediaType.APPLICATION_JSON_VALUE,
                mapper.writeValueAsString(data).getBytes(StandardCharsets.UTF_8)
        );
        mvc.perform(multipart("/op/console/import").file(file).header("X-Auth-Token", adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        assertThat(jdbc.queryForObject(
                "select cluster_name from t_cluster_info where id = 99", String.class))
                .isEqualTo("imported-cluster");

        mvc.perform(get("/op/console/export").header("X-Auth-Token", limitedToken))
                .andExpect(status().isForbidden());
        mvc.perform(multipart("/op/console/import").file(file).header("X-Auth-Token", limitedToken))
                .andExpect(status().isForbidden());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void restoresLegacyExportWithoutLoggingCredentials(CapturedOutput output) throws Exception {
        String sample = """
                {
                  "clusterInfoList": [{"id":91,"clusterName":"旧集群","address":"test:9092",
                    "properties":"{\\"ssl.key.password\\":\\"private-key\\"}"}],
                  "clusterRoleRelationList": [{"id":92,"roleId":93,"clusterInfoId":91}],
                  "sysRoleList": [{"id":93,"roleName":"旧角色","description":null,"permissionIds":"172,173"}],
                  "sysUserList": [{"id":94,"username":"旧用户","password":"private-hash","salt":"private-salt","roleIds":"93"}],
                  "kafkaUserList": [{"id":95,"username":"test","password":"private-kafka","clusterInfoId":91}]
                }
                """;
        var file = new MockMultipartFile("file", "legacy.json", MediaType.APPLICATION_JSON_VALUE,
                sample.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/op/console/import").file(file).header("X-Auth-Token", adminToken))
                .andExpect(jsonPath("$.code").value(0));

        byte[] result = mvc.perform(get("/op/console/export").header("X-Auth-Token", adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        var restored = JsonMapper.shared().readValue(result, ConsoleData.class);
        var original = JsonMapper.shared().readValue(sample, ConsoleData.class);
        assertThat(restored.getClusterInfoList()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("updateTime")
                .containsAll(original.getClusterInfoList());
        assertThat(restored.getClusterRoleRelationList()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("updateTime")
                .containsAll(original.getClusterRoleRelationList());
        assertThat(restored.getSysRoleList()).containsAll(original.getSysRoleList());
        assertThat(restored.getSysUserList()).containsAll(original.getSysUserList());
        assertThat(restored.getKafkaUserList()).usingRecursiveFieldByFieldElementComparatorIgnoringFields("updateTime")
                .containsAll(original.getKafkaUserList());
        assertThat(output.getAll()).contains("操作=控制台数据导入").doesNotContain("private-");
    }

    @Test
    void rejectsUnknownBackupFieldsBeforeWritingAnyRows() throws Exception {
        String sample = """
                {"sysRoleList":[{"id":99,"roleName":"不应导入"}],"unknown":[]}
                """;
        var file = new MockMultipartFile("file", "unknown.json", MediaType.APPLICATION_JSON_VALUE,
                sample.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart("/op/console/import").file(file).header("X-Auth-Token", adminToken))
                .andExpect(jsonPath("$.code").value(-9999));
        assertThat(jdbc.queryForObject("select count(*) from t_sys_role where id=99", Integer.class)).isZero();
    }

    @Test
    void remainingOperationRoutesContinueWorkingWithoutConsumerConsoleInjection() throws Exception {
        var tp = new TopicPartition("orders", 0);
        when(operationConsole.electPreferredLeader(Set.of(tp))).thenReturn(KafkaOperationResult.ok());
        when(operationConsole.currentReassignments()).thenReturn(Map.of());

        mvc.perform(post("/op/replication/preferred")
                        .header("X-Auth-Token", adminToken)
                        .header("X-Cluster-Info-Id", "11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"topic":"orders","partition":0}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0));

        mvc.perform(get("/op/replication/reassignments")
                        .header("X-Auth-Token", adminToken)
                        .header("X-Cluster-Info-Id", "11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data").isEmpty());

        verify(operationConsole).electPreferredLeader(Set.of(tp));
        verify(operationConsole).currentReassignments();
        verifyNoInteractions(consumerConsole);
    }
}
