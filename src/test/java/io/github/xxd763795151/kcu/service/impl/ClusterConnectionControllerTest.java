package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.cache.RolePermCache;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.service.ClusterConnectionTestService.Endpoint;
import io.github.xxd763795151.kcu.service.ClusterConnectionTestService.Report;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import io.github.xxd763795151.kcu.utils.ConvertUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.util.Map;
import java.util.Set;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:connection_test",
        "auth.enable=true", "auth.enable-cluster-authority=true",
        "kafka.config.allowed-bootstrap-addresses=broker:9092,ctrl:9093"})
@Transactional
class ClusterConnectionControllerTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AuthConfig auth;
    @MockitoBean ClusterConnectionProbe probe;
    @MockitoBean RolePermCache roles;
    private MockMvc mvc;

    @BeforeEach void setup(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
                           @Autowired ContextSetFilter cluster) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        when(roles.getRolePermCache()).thenReturn(Map.of(11L, Set.of("op:cluster-switch:add"),
                12L, Set.of("op:cluster-switch:edit")));
        jdbc.update("insert into t_sys_user(username,role_ids) values ('creator','11'),('editor','12'),('viewer','13')");
        jdbc.update("insert into t_cluster_info(id,cluster_name,address,properties) values (31,'old','old:9092','')");
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (12,31)");
    }

    private ResultActions testAdd(String user, Map<String, ?> form) throws Exception {
        return testRequest(post("/cluster/info/test"), user, form);
    }

    private ResultActions testUpdate(String user, Map<String, ?> form) throws Exception {
        return testRequest(put("/cluster/info/test"), user, form);
    }

    private ResultActions testRequest(MockHttpServletRequestBuilder builder, String user, Map<String, ?> form) throws Exception {
        var credentials = new Credentials();
        credentials.setUsername(user);
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        return mvc.perform(builder.header("X-Auth-Token", AuthUtil.generateToken(auth.getSecret(), credentials))
                .contentType(MediaType.APPLICATION_JSON).content(ConvertUtil.toJsonString(form)));
    }

    @Test void requiresMatchingActionAndClusterGrantBeforeConnecting() throws Exception {
        testUpdate("creator", Map.of("id", 31)).andExpect(status().isForbidden());
        testAdd("editor", Map.of("address", "broker:9092")).andExpect(status().isForbidden());
        testUpdate("editor", Map.of("address", "broker:9092")).andExpect(status().isForbidden());
        testAdd("viewer", Map.of()).andExpect(status().isForbidden());
        testUpdate("viewer", Map.of("id", 31)).andExpect(status().isForbidden());
        testUpdate("editor", Map.of("id", 32)).andExpect(status().isForbidden());
        verifyNoInteractions(probe);
    }

    @Test void rejectsMissingClusterOnUpdateTest() throws Exception {
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (12,99)");
        testUpdate("editor", Map.of("id", 99, "address", "broker:9092"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(-9999))
                .andExpect(jsonPath("$.msg").value(containsString("不存在")));
        verifyNoInteractions(probe);
    }

    @Test void testsWithoutSelectedClusterAndDoesNotPersistOrMaskMismatch() throws Exception {
        var broker = new Endpoint(true, "a", 2, 1, "已连通");
        var controller = new Endpoint(true, "b", null, null, "已连通");
        when(probe.test(any())).thenReturn(new Report(broker, null, 1), new Report(broker, controller, 5));
        var before = jdbc.queryForList("select * from t_cluster_info");
        testAdd("creator", Map.of("address", "broker:9092"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.broker.onlineBrokers").value(2));
        testUpdate("editor", Map.of("id", 31, "address", "broker:9092", "properties", "bootstrap.controllers=ctrl:9093"))
                .andExpect(jsonPath("$.code").value(-9999)).andExpect(jsonPath("$.msg").value(containsString("不一致")))
                .andExpect(jsonPath("$.data.broker.clusterId").value("a"))
                .andExpect(jsonPath("$.data.controller.clusterId").value("b"));
        assertEquals(before, jdbc.queryForList("select * from t_cluster_info"));
        verify(probe, times(2)).test(argThat(c -> "broker:9092".equals(c.getBootstrapServer())));
    }

    @Test void blocksInvalidInputsOnTestAndSave() throws Exception {
        var data = Map.of("address", "broker:9092", "properties", "bootstrap.controllers=private-host:9093");
        testAdd("creator", data).andExpect(jsonPath("$.code").value(-9999))
                .andExpect(content().string(not(containsString("private-host"))));
        var user = new Credentials();
        user.setUsername("creator");
        user.setExpiration(System.currentTimeMillis() + 60000);
        mvc.perform(get("/config/console").header("X-Auth-Token", AuthUtil.generateToken(auth.getSecret(), user)))
                .andExpect(jsonPath("$.data.allowedBootstrapAddresses").doesNotExist());
        mvc.perform(post("/cluster/info").header("X-Auth-Token", AuthUtil.generateToken(auth.getSecret(), user))
                .contentType(MediaType.APPLICATION_JSON).content(ConvertUtil.toJsonString(data)))
                .andExpect(jsonPath("$.msg").value(containsString("允许连接")));
        verifyNoInteractions(probe);
    }
}
