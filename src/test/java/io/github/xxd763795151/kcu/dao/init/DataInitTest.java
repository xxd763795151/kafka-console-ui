package io.github.xxd763795151.kcu.dao.init;

import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.dao.SysPermissionMapper;
import io.github.xxd763795151.kcu.dao.SysRoleMapper;
import io.github.xxd763795151.kcu.dao.SysUserMapper;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DataInitTest {

    @Test
    void mergedPermissionsPreserveStatementBoundariesAndChineseNames() throws Exception {
        var sql = new SqlParse();
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:permission_seed_test");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE t_sys_permission (id BIGINT PRIMARY KEY, name VARCHAR, type INT, "
                    + "parent_id BIGINT, permission VARCHAR)");
            statement.execute(sql.getMergeSql(SqlParse.PERM_TABLE));
            try (var rows = statement.executeQuery("SELECT COUNT(*) FROM t_sys_permission")) {
                rows.next();
                assertEquals(sql.getSqlList(SqlParse.PERM_TABLE).size(), rows.getInt(1));
            }
            try (var rows = statement.executeQuery("SELECT name FROM t_sys_permission "
                    + "WHERE permission IN ('home', 'op:console-import') ORDER BY id")) {
                for (var name : List.of("主页", "控制台数据导入")) {
                    rows.next();
                    assertEquals(name, rows.getString(1));
                }
            }
        }
    }

    @Test
    void newRoleGetsIdAfterSeededRoles() throws Exception {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:role_seed_test;DB_CLOSE_DELAY=-1");
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE t_sys_role (id IDENTITY PRIMARY KEY, role_name VARCHAR(100), "
                    + "description VARCHAR(100), permission_ids VARCHAR(500))");
        }

        AuthConfig authConfig = new AuthConfig();
        authConfig.setEnable(true);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        SysRoleMapper roleMapper = mock(SysRoleMapper.class);
        SysPermissionMapper permissionMapper = mock(SysPermissionMapper.class);
        when(userMapper.selectCount(null)).thenReturn(1L);
        when(roleMapper.selectCount(null)).thenReturn(0L);
        when(permissionMapper.selectCount(null)).thenReturn(1L);

        new DataInit(authConfig, userMapper, roleMapper, permissionMapper, dataSource,
                mock(ApplicationEventPublisher.class)).afterSingletonsInstantiated();

        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO t_sys_role(role_name) VALUES ('new role')");
            try (ResultSet resultSet = statement.executeQuery("SELECT id FROM t_sys_role WHERE role_name = 'new role'")) {
                resultSet.next();
                assertEquals(3L, resultSet.getLong(1));
            }
        }
    }
}
