package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.cache.RolePermCache;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:delivery",
        "auth.enable=true", "auth.enable-cluster-authority=true"})
@Transactional
class MessageDeliveryControllerTest {
    @MockitoBean MessageConsole console;
    @MockitoBean RolePermCache roles;
    @Autowired JdbcTemplate jdbc;
    private MockMvc mvc;
    private String token;
    private final TopicPartition tp = new TopicPartition("orders", 1);

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('sender','11')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (7,'test','test:9092','')");
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (11,7)");
        var credentials = new Credentials();
        credentials.setUsername("sender");
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
        permissions("message:detail", "message:send", "message:resend");
    }

    private void permissions(String... actions) {
        when(roles.getRolePermCache()).thenReturn(Map.of(11L, Set.of(actions)));
    }

    private MockHttpServletRequestBuilder request(String endpoint, String fields) {
        return post("/message/" + endpoint).header("X-Auth-Token", token)
                .header("X-Cluster-Info-Id", "7").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topic\":\"orders\",\"partition\":1,\"offset\":5," + fields + "}");
    }

    private ConsumerRecord<byte[], byte[]> read(byte[] key, byte[] value) {
        var record = new ConsumerRecord<>(tp.topic(), tp.partition(), 5L, key, value);
        when(console.searchBy(Map.of(tp, 5L))).thenReturn(Map.of(tp, record));
        return record;
    }

    private MockHttpServletRequestBuilder detail(String format) {
        return request("search/detail", "\"includeConsumers\":false,\"keyDeserializer\":\"" + format
                + "\",\"valueDeserializer\":\"" + format + "\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {"ByteArray", "Byte", "Integer", "Long", "Double", "Float", "Hex", "Base64"})
    void viewsKeepTheirTypesAndAreNeverEditable(String format) throws Exception {
        var bytes = switch (format) {
            case "Integer" -> ByteBuffer.allocate(4).putInt(123).array();
            case "Float" -> ByteBuffer.allocate(4).putFloat(1.25f).array();
            case "Double" -> ByteBuffer.allocate(8).putDouble(1.25).array();
            case "Long" -> ByteBuffer.allocate(8).putLong(Long.MAX_VALUE).array();
            default -> new byte[]{65, 66};
        };
        read(bytes, bytes);
        var result = mvc.perform(detail(format)).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.textEditable").value(false));
        switch (format) {
            case "Long" -> result.andExpect(jsonPath("$.data.valueText").value("9223372036854775807"));
            case "Byte" -> result.andExpect(jsonPath("$.data.valueText").value("AB"));
            case "Integer" -> result.andExpect(jsonPath("$.data.value").value(123));
            case "Double", "Float" -> result.andExpect(jsonPath("$.data.value").value(1.25));
            case "Hex" -> result.andExpect(jsonPath("$.data.key").value("4142"));
            default -> result.andExpect(jsonPath("$.data.value").value("QUI="));
        }
    }

    @Test
    void preservesDuplicateAndNullHeadersAndDistinguishesReplacementCharacters() throws Exception {
        var record = read(null, "�".getBytes(UTF_8));
        record.headers().add("dup", null).add("dup", new byte[0]).add("dup", "null".getBytes(UTF_8));
        mvc.perform(detail("String")).andExpect(jsonPath("$.data.textEditable").value(true))
                .andExpect(jsonPath("$.data.headers.length()").value(3))
                .andExpect(jsonPath("$.data.headers[0].value").doesNotExist())
                .andExpect(jsonPath("$.data.headers[1].value").value(""))
                .andExpect(jsonPath("$.data.headers[2].value").value("null"));
        record.headers().add("dup", new byte[]{-1});
        mvc.perform(detail("String")).andExpect(jsonPath("$.data.textEditable").value(false))
                .andExpect(jsonPath("$.data.headers[3].base64").value("/w=="));
    }

    @Test
    void rejectsLossyDraftsAndKeepsNullDistinctInBinaryViews() throws Exception {
        read(null, null);
        mvc.perform(detail("Hex")).andExpect(jsonPath("$.data.value").doesNotExist());
        mvc.perform(detail("String")).andExpect(jsonPath("$.data.textEditable").value(false));
        read(new byte[]{-1}, new byte[0]);
        mvc.perform(detail("String")).andExpect(jsonPath("$.data.textEditable").value(false));
        read(new byte[0], new byte[]{-2, 0});
        mvc.perform(detail("String")).andExpect(jsonPath("$.data.textEditable").value(false));
        mvc.perform(detail("Integer")).andExpect(jsonPath("$.data.textEditable").value(false))
                .andExpect(jsonPath("$.data.value").value(org.hamcrest.Matchers.startsWith("ValueDeserializer Error")));
        mvc.perform(detail("Hex")).andExpect(jsonPath("$.data.key").value(""))
                .andExpect(jsonPath("$.data.value").value("fe00"));
    }

    @Test
    void sendPermissionOnlyAllowsExplicitTextAndNullValues() throws Exception {
        permissions("message:send");
        mvc.perform(request("resend", "\"body\":\"changed\"")).andExpect(status().isForbidden());
        when(console.send("orders", 1, "", "", 1, new String[]{"dup", "dup", "dup", ""},
                new String[]{null, "", "null", ""}, false)).thenReturn(KafkaOperationResult.ok());
        mvc.perform(request("send", """
                "num":1,"key":"","body":"","headers":[{},{"headerKey":"","headerValue":""},
                {"headerKey":"dup","headerValue":null},{"headerKey":"dup","headerValue":""},
                {"headerKey":"dup","headerValue":"null"},{"headerKey":"","headerValue":"","preserveEmpty":true}]
                """)).andExpect(jsonPath("$.code").value(0));
        when(console.send("orders", 1, null, "null", 1, new String[0], new String[0], false))
                .thenReturn(KafkaOperationResult.ok());
        mvc.perform(request("send", "\"num\":1,\"key\":null,\"body\":\"null\"")).andExpect(jsonPath("$.code").value(0));
        when(console.send("orders", 1, "键", null, 1, new String[0], new String[0], true))
                .thenReturn(KafkaOperationResult.ok());
        mvc.perform(request("send", "\"num\":1,\"sync\":true,\"key\":\"键\",\"tombstone\":true,\"body\":null"))
                .andExpect(jsonPath("$.code").value(0));
        verify(console, never()).searchBy(anyMap());
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"tombstone\":true", "\"tombstone\":true,\"key\":\" \"",
            "\"tombstone\":true,\"key\":\"k\",\"body\":\"\"", "\"key\":\"k\",\"body\":null",
            "\"key\":\"k\",\"body\":\"v\",\"headers\":[{\"headerValue\":\"lost\"}]"})
    void invalidInputDoesNotSend(String fields) throws Exception {
        mvc.perform(request("send", "\"num\":1," + fields)).andExpect(jsonPath("$.code").value(-9999));
        verifyNoInteractions(console);
    }

    @Test
    void resendPermissionOnlyAllowsReplayingTheOriginalRecord() throws Exception {
        permissions("message:resend");
        mvc.perform(request("send", "\"num\":1,\"body\":\"changed\"")).andExpect(status().isForbidden());
        var original = read(new byte[]{0, -1}, new byte[]{-2});
        original.headers().add("dup", null).add("dup", new byte[]{-1});
        when(console.sendSync(any())).thenAnswer(call -> {
            ProducerRecord<byte[], byte[]> replay = call.getArgument(0);
            assertEquals(tp.topic(), replay.topic());
            assertEquals(tp.partition(), replay.partition());
            assertArrayEquals(original.key(), replay.key());
            assertArrayEquals(original.value(), replay.value());
            assertArrayEquals(original.headers().toArray(), replay.headers().toArray());
            return KafkaOperationResult.ok();
        });
        mvc.perform(request("resend", "\"body\":\"changed\"")).andExpect(jsonPath("$.code").value(0));
        when(console.searchBy(Map.of(tp, 5L))).thenReturn(Map.of());
        mvc.perform(request("resend", "\"key\":\"ignored\"")).andExpect(jsonPath("$.code").value(-9999));
        verify(console).sendSync(any());
    }

    @Test
    void clusterAccessIsRequiredForBothActions() throws Exception {
        jdbc.update("delete from t_cluster_role_relation where cluster_info_id=7");
        mvc.perform(request("send", "\"num\":1,\"body\":\"text\"")).andExpect(status().isForbidden());
        mvc.perform(request("resend", "\"body\":null")).andExpect(status().isForbidden());
        verifyNoInteractions(console);
    }
}
