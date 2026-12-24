package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.MessageSearchResult;
import io.github.xxd763795151.kcu.beans.enums.FilterType;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.service.impl.MessageConsumerServiceImpl;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.client.MessageConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:message_consumer_auth",
        "auth.enable=true", "auth.enable-cluster-authority=true"})
@Transactional
class MessageConsumerControllerTest {
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private MessageConsole messages;
    @MockitoSpyBean private MessageConsumerServiceImpl consumers;
    private final Admin admin = mock(Admin.class);
    private MockMvc mvc;
    private String token;

    @BeforeEach void setup(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
                           @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('reader','1')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (11,'test','test:9092','')");
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,11),(99,11)");
        var credentials = new Credentials();
        credentials.setUsername("reader");
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
        doAnswer(call -> call.<Function<Admin, Object>>getArgument(0).apply(admin)).when(consumers).withAdminClient(any());
    }

    private MockHttpServletRequestBuilder request(String endpoint, String fields) {
        return post("/message/search/" + endpoint).header("X-Auth-Token", token)
                .header("X-Cluster-Info-Id", "11").contentType(MediaType.APPLICATION_JSON)
                .content("{\"topic\":\"orders\",\"partition\":0,\"offset\":1" + fields + "}");
    }

    @Test void messageOnlyRequestsSkipAllAdminCallsAndOmittedFlagKeepsLegacyResponse() throws Exception {
        var tp = new TopicPartition("orders", 0);
        when(messages.searchBy(Map.of(tp, 1L))).thenReturn(Map.of(tp,
                new ConsumerRecord<>("orders", 0, 1L, null, "test".getBytes())));
        for (var format : List.of("String", "ByteArray")) {
            mvc.perform(request("detail", ",\"includeConsumers\":false,\"valueDeserializer\":\"" + format + "\""))
                    .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.consumers").doesNotExist());
        }
        verifyNoInteractions(admin);
        var listing = mock(ListGroupsResult.class);
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(List.of()));
        when(admin.listGroups(any())).thenReturn(listing);
        mvc.perform(request("detail", "")).andExpect(jsonPath("$.data.value").value("test"))
                .andExpect(jsonPath("$.data.consumers").isEmpty());
        verify(admin).listGroups(any());
        mvc.perform(request("consumers", ",\"all\":true")).andExpect(jsonPath("$.data.total").value(0));
    }

    @Test void offsetSearchReturnsOnlySummaryFields() throws Exception {
        var tp = new TopicPartition("orders", 0);
        when(messages.searchBy(Map.of(tp, 1L))).thenReturn(Map.of(tp,
                new ConsumerRecord<>("orders", 0, 1L, "key".getBytes(), "body".getBytes())));
        mvc.perform(request("offset", "")).andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].keyPreview").value("key"))
                .andExpect(jsonPath("$.data[0].key").doesNotExist())
                .andExpect(jsonPath("$.data[0].value").doesNotExist())
                .andExpect(jsonPath("$.data[0].headers").doesNotExist());
    }

    @Test void latestSearchUsesSelectedPartitionsAndDefaultWindow() throws Exception {
        when(messages.searchLatest(anyCollection(), eq(50), any(), any())).thenReturn(new MessageSearchResult());
        mvc.perform(request("time", ",\"latest\":true,\"partitions\":[2,0],\"filter\":\"KEY\","
                        + "\"keyDeserializer\":\"String\",\"value\":\"order\""))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.latestCount").value(50));
        verify(messages).searchLatest(argThat(partitions -> List.copyOf(partitions).equals(
                        List.of(new TopicPartition("orders", 2), new TopicPartition("orders", 0)))),
                eq(50), any(), argThat(filter -> filter.getFilterType() == FilterType.KEY));
    }

    @Test void detailAndAllQueryModesCheckBothActionAndCurrentCluster() throws Exception {
        jdbc.update("update t_sys_user set role_ids='99' where username='reader'");
        assertDenied();
        jdbc.update("update t_sys_user set role_ids='1' where username='reader'");
        jdbc.update("delete from t_cluster_role_relation where cluster_info_id=11");
        assertDenied();
        verifyNoInteractions(messages, admin);
    }

    private void assertDenied() throws Exception {
        mvc.perform(request("time", "")).andExpect(status().isForbidden());
        mvc.perform(request("time", ",\"latest\":true")).andExpect(status().isForbidden());
        mvc.perform(request("offset", "")).andExpect(status().isForbidden());
        mvc.perform(request("detail", ",\"includeConsumers\":false")).andExpect(status().isForbidden());
        for (var fields : List.of(",\"groupId\":\"g\"", ",\"all\":true", ",\"all\":true,\"confirmationToken\":\"old\"")) {
            mvc.perform(request("consumers", fields)).andExpect(status().isForbidden());
        }
    }
}
