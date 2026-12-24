package io.github.xxd763795151.kcu.dao.init;

import io.github.xxd763795151.kcu.beans.RolePermUpdateEvent;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.dao.SysPermissionMapper;
import io.github.xxd763795151.kcu.dao.SysRoleMapper;
import io.github.xxd763795151.kcu.dao.SysUserMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * @author: xuxd
 * @date: 2023/5/17 13:10
 **/
@Slf4j
@Component
public class DataInit implements SmartInitializingSingleton {

    private final AuthConfig authConfig;

    private final SysUserMapper userMapper;

    private final SysRoleMapper roleMapper;

    private final SysPermissionMapper permissionMapper;

    private final DataSource dataSource;

    private final SqlParse sqlParse;

    private final ApplicationEventPublisher publisher;


    public DataInit(AuthConfig authConfig,
                    SysUserMapper userMapper,
                    SysRoleMapper roleMapper,
                    SysPermissionMapper permissionMapper,
                    DataSource dataSource,
                    ApplicationEventPublisher publisher) {
        this.authConfig = authConfig;
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.dataSource = dataSource;
        this.publisher = publisher;
        this.sqlParse = new SqlParse();
    }

    @Override
    public void afterSingletonsInstantiated() {
        if (!authConfig.isEnable()) {
            log.info("Disable login authentication, no longer try to initialize the data");
            return;
        }
        try (Connection connection = dataSource.getConnection()) {
            Long userCount = userMapper.selectCount(null);
            if (userCount == null || userCount == 0) {
                initData(connection, SqlParse.USER_TABLE);
            }

            Long roleCount = roleMapper.selectCount(null);
            if (roleCount == null || roleCount == 0) {
                initData(connection, SqlParse.ROLE_TABLE);
            }

            if (authConfig.isReloadPermission()) {
                permissionMapper.delete(null);
            }
            Long permCount = permissionMapper.selectCount(null);
            if (permCount == null || permCount == 0) {
                initData(connection, SqlParse.PERM_TABLE);
            }
            RolePermUpdateEvent event = new RolePermUpdateEvent(this);
            event.setReload(true);
            publisher.publishEvent(event);
        } catch (SQLException e) {
            throw new RuntimeException(e);
        }

    }

    private void initData(Connection connection, String table) throws SQLException {
        log.info("Init default data for {}", table);
        String sql = sqlParse.getMergeSql(table);
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
        // Seed rows specify IDs explicitly, so H2's identity value must be moved past them.
        long nextId;
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("SELECT COALESCE(MAX(id), 0) + 1 FROM " + table)) {
            resultSet.next();
            nextId = resultSet.getLong(1);
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ALTER COLUMN id RESTART WITH " + nextId);
        }
    }
}
