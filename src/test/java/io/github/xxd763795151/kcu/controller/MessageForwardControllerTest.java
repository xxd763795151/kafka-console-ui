package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import io.github.xxd763795151.kcu.client.MessageConsole;
import io.github.xxd763795151.kcu.client.TopicConsole;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:forward_auth",
        "auth.enable=true", "auth.enable-cluster-authority=true", "log.print-controller-log=true",
        "kafka.config.properties[ssl.key.password]=private-default",
        "kafka.config.zookeeper-addr=legacy:2181"
})
@Transactional
@ExtendWith(OutputCaptureExtension.class)
class MessageForwardControllerTest {
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private MessageConsole messages;
    @MockitoBean private TopicConsole topics;
    private MockMvc mvc;
    private String token;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('forwarder','1')");
        jdbc.update("""
                insert into t_cluster_info(id,cluster_name,address,properties) values
                (11,'source','source:9092',''),
                (12,'target','target:9094','{"sasl.jaas.config":"private-jaas"}')
                """);
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,11),(1,12),(99,11),(99,12)");
        Credentials credentials = new Credentials();
        credentials.setUsername("forwarder");
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
    }

    private MockHttpServletRequestBuilder forward() {
        return post("/message/forward").header("X-Auth-Token", token).header("X-Cluster-Info-Id", "11")
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"message":{"topic":"orders","partition":0,"offset":1,"body":"private-body"},
                         "targetClusterId":12,"samePartition":true,"targetTopic":"copy"}
                        """);
    }

    @ParameterizedTest
    @ValueSource(ints = {11, 12})
    void eitherMissingClusterPermissionBlocksAllKafkaAccess(int denied) throws Exception {
        jdbc.update("delete from t_cluster_role_relation where role_id=1 and cluster_info_id=?", denied);
        mvc.perform(forward()).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void missingActionPermissionBlocksEvenWithBothClusterGrants() throws Exception {
        jdbc.update("update t_sys_user set role_ids='99' where username='forwarder'");
        mvc.perform(forward()).andExpect(status().isForbidden());
        verifyNoInteractions(messages);
    }

    @Test
    void targetSelectionReturnsOnlyOptionsAndChecksTheSpecificClusterHeader() throws Exception {
        mvc.perform(get("/cluster/info").param("optionsOnly", "true").header("X-Auth-Token", token))
                .andExpect(jsonPath("$.data.length()").value(2))
                .andExpect(jsonPath("$.data[*].properties").isEmpty())
                .andExpect(jsonPath("$.data[*].address").isEmpty());
        jdbc.update("delete from t_cluster_role_relation where role_id=1 and cluster_info_id=12");
        mvc.perform(get("/topic").header("X-Auth-Token", token)
                        .header("X-Cluster-Info-Id", "11").header("X-Specific-Cluster-Info-Id", "12"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(topics);
    }

    @Test
    void keepsClientFailuresAndMessageContentsOutOfAuditAndErrors(CapturedOutput output) throws Exception {
        var tp = new TopicPartition("orders", 0);
        var record = new ConsumerRecord<byte[], byte[]>("orders", 0, 1, null, null);
        when(messages.searchBy(Map.of(tp, 1L))).thenReturn(Map.of(tp, record));
        when(messages.sendSync(any())).thenReturn(new KafkaOperationResult(true, "private-result"))
                .thenReturn(new KafkaOperationResult(false, "private-producer"))
                .thenThrow(new KafkaException("private-exception", new RuntimeException("private-cause")));

        for (int code : new int[]{0, ResponseData.FAILED_CODE, ResponseData.FAILED_CODE}) {
            mvc.perform(forward()).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(code))
                    .andExpect(content().string(not(containsString("private-"))));
        }
        assertThat(output.getAll()).contains("[forwarder] 操作=消息转发 结果=成功", "操作=消息转发 结果=失败",
                "操作=消息转发 结果=异常").doesNotContain("private-");
    }

    @Test
    void clusterWritesAndDefaultConfigNeverEchoSecrets(CapturedOutput output) throws Exception {
        String properties = "sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required "
                + "username=\"reader\" password=\"private-jaas\";\nssl.key.password=private-password\nssl.keystore.key=private-key";
        String body = ConvertUtil.toJsonString(Map.of("id", 13, "clusterName", "added",
                "address", "added:9092", "properties", properties));
        for (var method : new MockHttpServletRequestBuilder[]{post("/cluster/info"), put("/cluster/info")}) {
            mvc.perform(method.header("X-Auth-Token", token).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(jsonPath("$.code").value(0))
                    .andExpect(content().string(not(containsString("private-"))));
        }
        // 强制触发含输入值的 H2 长度异常，检查异常处理和审计两条路径。
        mvc.perform(put("/cluster/info").header("X-Auth-Token", token).contentType(MediaType.APPLICATION_JSON)
                        .content(body.replace("private-jaas", "private-jaas" + "x".repeat(1100))))
                .andExpect(jsonPath("$.code").value(ResponseData.FAILED_CODE))
                .andExpect(content().string(not(containsString("private-"))));
        mvc.perform(get("/config/console").header("X-Auth-Token", token))
                .andExpect(jsonPath("$.data.zookeeperAddr").value("legacy:2181"))
                .andExpect(jsonPath("$.data.properties['ssl.key.password']").value("******"))
                .andExpect(content().string(not(containsString("private-"))));
        assertThat(output.getAll()).contains("操作=增加集群信息 结果=成功", "操作=编辑集群信息 结果=成功",
                "操作=编辑集群信息 结果=异常").doesNotContain("private-", "sasl.jaas.config", "ssl.keystore.key");
    }
}
