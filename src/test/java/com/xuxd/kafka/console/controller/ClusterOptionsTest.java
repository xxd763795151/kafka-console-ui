package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.beans.Credentials;
import com.xuxd.kafka.console.config.AuthConfig;
import com.xuxd.kafka.console.dao.ClusterRoleRelationMapper;
import com.xuxd.kafka.console.filter.AuthFilter;
import com.xuxd.kafka.console.filter.ContextSetFilter;
import com.xuxd.kafka.console.utils.AuthUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsInAnyOrder;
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
