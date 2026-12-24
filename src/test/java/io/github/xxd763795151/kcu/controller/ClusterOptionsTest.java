package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.dao.ClusterRoleRelationMapper;
import io.github.xxd763795151.kcu.filter.AuthFilter;
import io.github.xxd763795151.kcu.filter.ContextSetFilter;
import io.github.xxd763795151.kcu.service.DiagnosticsService;
import io.github.xxd763795151.kcu.utils.AuthUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:cluster_options",
        "auth.enable=true",
        "auth.enable-cluster-authority=true"
})
@Transactional
class ClusterOptionsTest {
    private static final String OPTIONS = "/cluster/info/options";
    @Autowired private AuthConfig auth;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private DiagnosticsService diagnostics;
    private MockMvc mvc;
    private String token;

    @BeforeEach
    void setUp(@Autowired WebApplicationContext context, @Autowired AuthFilter login,
               @Autowired ContextSetFilter cluster) {
        mvc = MockMvcBuilders.webAppContextSetup(context).addFilters(login, cluster).build();
        jdbc.update("insert into t_sys_user(username,role_ids) values ('switcher','1')");
        jdbc.update("""
                insert into t_cluster_info(id,cluster_name,address,properties) values
                (11,'dev','dev:9092',''),
                (12,'test','test:9092','{"security.protocol":"SASL_SSL","sasl.jaas.config":"private"}'),
                (13,'prod','prod:9092','')
                """);
        jdbc.update("insert into t_cluster_role_relation(role_id,cluster_info_id) values (1,12),(2,11),(2,12)");
        Credentials credentials = new Credentials();
        credentials.setUsername("switcher");
        credentials.setExpiration(System.currentTimeMillis() + 60000);
        token = AuthUtil.generateToken(auth.getSecret(), credentials);
    }

    @AfterEach
    void restoreAuthority() {
        auth.setEnable(true);
        auth.setEnableClusterAuthority(true);
    }

    @Test
    void diagnosticsCheckTheEffectiveClusterBeforeCallingKafka() throws Exception {
        mvc.perform(get("/ops/kc/diagnostics/features").contextPath("/ops/kc")
                        .header("X-Auth-Token", token).header("X-Cluster-Info-Id", "11"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.data").doesNotExist());
        mvc.perform(get("/diagnostics/streams-topology").param("groupId", "example")
                        .header("X-Auth-Token", token).header("X-Cluster-Info-Id", "12")
                        .header("X-Specific-Cluster-Info-Id", "13"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void diagnosticsRecheckTheGrantForTheSameToken(@Autowired ClusterRoleRelationMapper relations) throws Exception {
        mvc.perform(get("/diagnostics/features").header("X-Auth-Token", token)
                        .header("X-Cluster-Info-Id", "11").header("X-Specific-Cluster-Info-Id", "12"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        Long grantId = jdbc.queryForObject(
                "select id from t_cluster_role_relation where role_id=1 and cluster_info_id=12", Long.class);
        assertThat(relations.deleteById(grantId)).isOne();
        mvc.perform(get("/diagnostics/features").header("X-Auth-Token", token).header("X-Cluster-Info-Id", "12"))
                .andExpect(status().isForbidden());
        verify(diagnostics).features();
    }

    @Test
    void removingUserRolesAlsoBlocksReadOnlyDiagnostics() throws Exception {
        jdbc.update("update t_sys_user set role_ids='' where username='switcher'");
        mvc.perform(get("/diagnostics/features").header("X-Auth-Token", token).header("X-Cluster-Info-Id", "12"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(diagnostics);
    }

    @Test
    void disabledClusterAuthorityKeepsReadOnlyDiagnosticsAvailable() throws Exception {
        auth.setEnableClusterAuthority(false);
        mvc.perform(get("/diagnostics/features").header("X-Auth-Token", token).header("X-Cluster-Info-Id", "13"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
        mvc.perform(get("/diagnostics/features").header("X-Cluster-Info-Id", "13"))
                .andExpect(status().isUnauthorized());
        verify(diagnostics).features();
    }

    @Test
    void deletingAConnectionChecksTheTargetEvenWithAnAuthorizedSelection() throws Exception {
        mvc.perform(delete("/cluster/info").header("X-Auth-Token", token).header("X-Cluster-Info-Id", "12")
                        .contentType("application/json").content("{\"id\":13}"))
                .andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("select count(*) from t_cluster_info where id=13", Integer.class)).isOne();
        mvc.perform(delete("/cluster/info").header("X-Auth-Token", token)
                        .contentType("application/json").content("{\"id\":12}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(0));
    }

    @Test
    void disabledLoginAllowsSwitchingWithoutAToken() throws Exception {
        auth.setEnable(false);
        mvc.perform(get(OPTIONS))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[*].clusterName", containsInAnyOrder("dev", "test", "prod")));
    }

    @Test
    void filtersByRoleWithoutRequiringAnExistingSelectionOrReturningConnectionDetails() throws Exception {
        mvc.perform(get(OPTIONS).header("X-Auth-Token", token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(12))
                .andExpect(jsonPath("$.data[0].clusterName").value("test"))
                .andExpect(jsonPath("$.data[0].enableSasl").value(true))
                .andExpect(jsonPath("$.data[0].address").doesNotExist())
                .andExpect(jsonPath("$.data[0].properties").doesNotExist());
    }

    @Test
    void combinesRolesAndReflectsRevocationEvenWithAStaleClusterHeader(
            @Autowired ClusterRoleRelationMapper relations) throws Exception {
        jdbc.update("update t_sys_user set role_ids='1,2' where username='switcher'");
        mvc.perform(get(OPTIONS).header("X-Auth-Token", token).header("X-Cluster-Info-Id", "99"))
                .andExpect(jsonPath("$.data[*].clusterName", containsInAnyOrder("dev", "test")));
        relations.delete(null);
        mvc.perform(get(OPTIONS).header("X-Auth-Token", token).header("X-Cluster-Info-Id", "12"))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void disabledDataAuthorityIgnoresAssignmentsButStillRequiresSwitchPermission() throws Exception {
        auth.setEnableClusterAuthority(false);
        mvc.perform(get(OPTIONS).header("X-Auth-Token", token))
                .andExpect(jsonPath("$.data[*].clusterName", containsInAnyOrder("dev", "test", "prod")));
        jdbc.update("update t_sys_user set role_ids='' where username='switcher'");
        mvc.perform(get(OPTIONS).header("X-Auth-Token", token)).andExpect(status().isForbidden());
        mvc.perform(get(OPTIONS)).andExpect(status().isUnauthorized());
    }
}
