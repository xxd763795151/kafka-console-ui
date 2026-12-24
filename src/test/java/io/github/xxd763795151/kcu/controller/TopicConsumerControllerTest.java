package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.dto.ClusterRoleRelationDTO;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.ClusterService;
import io.github.xxd763795151.kcu.service.impl.TopicConsumerServiceImpl;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.util.*;
import java.util.function.Function;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:topic_consumer_auth",
        "auth.enable=true",
        "auth.enable-cluster-authority=true"
})
@Transactional
class TopicConsumerControllerTest {
    @Autowired private JdbcTemplate jdbc;
    @MockitoSpyBean private TopicConsumerServiceImpl topicConsumers;
    private final Admin admin = mock(Admin.class);
    private MockMvc mvc;
    private String token;

    @BeforeEach
    void setup(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster, @Autowired AuthConfig auth) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('reader','1')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (21,'test','test:9092','')");
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,21),(99,21)");
        var credentials = new Credentials();
        credentials.setUsername("reader");
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
        doAnswer(call -> call.<Function<Admin, Object>>getArgument(0).apply(admin))
                .when(topicConsumers).withAdminClient(any());
    }

    private MockHttpServletRequestBuilder request(String path) {
        return get(path)
                .header("X-Auth-Token", token)
                .header("X-Cluster-Info-Id", "21");
    }

    @Test
    void detailAndLegacyEndpointsRescanIncompleteLagAndOnlyCacheAfterRecovery() throws Exception {
        var p0 = new TopicPartition("orders", 0);
        var p1 = new TopicPartition("orders", 1);

        var described = mock(DescribeTopicsResult.class);
        var info = List.of(
                new TopicPartitionInfo(0, null, List.of(), List.of()),
                new TopicPartitionInfo(1, null, List.of(), List.of())
        );
        when(described.topicNameValues()).thenReturn(Map.of("orders",
                KafkaFuture.completedFuture(new TopicDescription("orders", false, info))));
        when(admin.describeTopics(eq(List.of("orders")), any())).thenReturn(described);

        var listing = mock(ListGroupsResult.class);
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(List.of(
                new GroupListing("g-orders", Optional.empty(), "consumer", Optional.empty()))));
        when(admin.listGroups(any())).thenReturn(listing);

        var offsetsResult = mock(ListConsumerGroupOffsetsResult.class);
        when(offsetsResult.partitionsToOffsetAndMetadata("g-orders")).thenReturn(KafkaFuture.completedFuture(Map.of(
                p0, new OffsetAndMetadata(5),
                p1, new OffsetAndMetadata(2)
        )));
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenReturn(offsetsResult);

        var describedGroups = mock(DescribeConsumerGroupsResult.class);
        var member = new MemberDescription("m1", Optional.empty(), Optional.empty(), "c1", "/127.0.0.1",
                new MemberAssignment(Set.of(p0)), Optional.empty(), Optional.empty(), Optional.empty());
        when(describedGroups.describedGroups()).thenReturn(Map.of("g-orders", KafkaFuture.completedFuture(
                new ConsumerGroupDescription("g-orders", true, List.of(member), "", GroupType.CLASSIC, GroupState.STABLE,
                        null, Set.of(), Optional.empty(), Optional.empty()))));
        when(admin.describeConsumerGroups(anyCollection(), any())).thenReturn(describedGroups);

        var endResult = mock(ListOffsetsResult.class);
        when(endResult.partitionResult(p0)).thenReturn(KafkaFuture.completedFuture(
                new ListOffsetsResultInfo(12L, 0L, Optional.empty())));
        var failedEnd = new KafkaFutureImpl<ListOffsetsResultInfo>();
        failedEnd.completeExceptionally(new org.apache.kafka.common.errors.TimeoutException("slow"));
        when(endResult.partitionResult(p1)).thenReturn(failedEnd);
        when(admin.listOffsets(anyMap(), any())).thenReturn(endResult);

        mvc.perform(request("/consumer/topic/subscribed/detail?topic=orders&refresh=true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.fromCache").value(false))
                .andExpect(jsonPath("$.data.matchedGroups").value(1))
                .andExpect(jsonPath("$.data.groups[0].groupId").value("g-orders"))
                .andExpect(jsonPath("$.data.groups[0].lagComplete").value(false))
                .andExpect(jsonPath("$.data.groups[0].lag").doesNotExist())
                .andExpect(jsonPath("$.data.groups[0].partialLag").value(7))
                .andExpect(jsonPath("$.data.groups[0].missingEndOffsetPartitions[0]").value(1))
                .andExpect(jsonPath("$.data.groups[0].data[0].clientId").value("c1"));

        // 末端位点查询超时，即使提交位点完整，下次查询也应重试全量扫描。
        mvc.perform(request("/consumer/topic/subscribed?topic=orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data['g-orders'].lagComplete").value(false))
                .andExpect(jsonPath("$.data['g-orders'].lag").doesNotExist())
                .andExpect(jsonPath("$.data['g-orders'].data.length()").value(2));

        verify(admin, times(2)).listGroups(any());
        when(endResult.partitionResult(p1)).thenReturn(KafkaFuture.completedFuture(
                new ListOffsetsResultInfo(6L, 0L, Optional.empty())));
        mvc.perform(request("/consumer/topic/subscribed/detail?topic=orders"))
                .andExpect(jsonPath("$.data.fromCache").value(false))
                .andExpect(jsonPath("$.data.groups[0].lag").value(11));
        mvc.perform(request("/consumer/topic/subscribed?topic=orders"))
                .andExpect(jsonPath("$.data['g-orders'].lag").value(11));
        verify(admin, times(3)).listGroups(any());
    }

    @Test
    void cacheMissesAfterGrantReplacementOrRestoringAnEditedConnection(@Autowired ClusterService clusters,
            @Autowired ClusterRoleRelationService grants) throws Exception {
        var described = mock(DescribeTopicsResult.class);
        var info = List.of(new TopicPartitionInfo(0, null, List.of(), List.of()));
        when(described.topicNameValues()).thenReturn(Map.of("empty",
                KafkaFuture.completedFuture(new TopicDescription("empty", false, info))));
        when(admin.describeTopics(eq(List.of("empty")), any())).thenReturn(described);
        var listing = mock(ListGroupsResult.class);
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(List.of()));
        when(admin.listGroups(any())).thenReturn(listing);

        var path = "/consumer/topic/subscribed/detail?topic=empty";
        mvc.perform(request(path)).andExpect(jsonPath("$.data.fromCache").value(false));
        mvc.perform(request(path)).andExpect(jsonPath("$.data.fromCache").value(true));
        grants.delete(jdbc.queryForObject(
                "select id from t_cluster_role_relation where cluster_info_id=21 and role_id=1", Long.class));
        mvc.perform(request(path)).andExpect(status().isForbidden());
        verify(admin, times(2)).describeTopics(eq(List.of("empty")), any());
        var grant = new ClusterRoleRelationDTO();
        grant.setClusterInfoId(21L);
        grant.setRoleId(1L);
        grants.add(grant);
        mvc.perform(request(path)).andExpect(jsonPath("$.data.fromCache").value(false));

        var infoDO = new ClusterInfoDO();
        infoDO.setId(21L);
        infoDO.setAddress("changed:9092");
        clusters.updateClusterInfo(infoDO);
        infoDO.setAddress("test:9092");
        clusters.updateClusterInfo(infoDO);
        mvc.perform(request(path)).andExpect(jsonPath("$.data.fromCache").value(false));
        mvc.perform(request(path)).andExpect(jsonPath("$.data.fromCache").value(true));
        verify(admin, times(3)).listGroups(any());
    }

    @Test
    void bothEndpointsEnforceActionAndClusterPermissionsWithoutKafkaCalls() throws Exception {
        jdbc.update("update t_sys_user set role_ids='99' where username='reader'");
        assertDenied();
        jdbc.update("update t_sys_user set role_ids='1' where username='reader'");
        jdbc.update("delete from t_cluster_role_relation where cluster_info_id=21");
        assertDenied();
        verifyNoInteractions(admin);
    }

    private void assertDenied() throws Exception {
        mvc.perform(request("/consumer/topic/subscribed?topic=orders")).andExpect(status().isForbidden());
        mvc.perform(request("/consumer/topic/subscribed/detail?topic=orders")).andExpect(status().isForbidden());
        mvc.perform(request("/consumer/topic/subscribed/detail?topic=orders&refresh=true")).andExpect(status().isForbidden());
    }
}
