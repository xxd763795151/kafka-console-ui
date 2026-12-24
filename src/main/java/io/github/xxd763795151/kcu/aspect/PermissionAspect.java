package io.github.xxd763795151.kcu.aspect;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.dos.SysUserDO;
import io.github.xxd763795151.kcu.cache.RolePermCache;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.dao.SysUserMapper;
import io.github.xxd763795151.kcu.exception.UnAuthorizedException;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import org.apache.commons.lang3.StringUtils;
import org.aspectj.lang.JoinPoint;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * @author: xuxd
 * @date: 2023/5/17 22:32
 **/
@Order(1)
@Aspect
@Component
public class PermissionAspect {

    private final AuthConfig authConfig;

    private final SysUserMapper userMapper;

    private final ClusterRoleRelationService clusterRoles;

    private final RolePermCache rolePermCache;

    public PermissionAspect(AuthConfig authConfig,
                            SysUserMapper userMapper,
                            ClusterRoleRelationService clusterRoles,
                            RolePermCache rolePermCache) {
        this.authConfig = authConfig;
        this.userMapper = userMapper;
        this.clusterRoles = clusterRoles;
        this.rolePermCache = rolePermCache;
    }

    @Before("@annotation(io.github.xxd763795151.kcu.aspect.annotation.Permission) || "
            + "(within(io.github.xxd763795151.kcu.controller..*) && "
            + "!@annotation(org.springframework.web.bind.annotation.ExceptionHandler))")
    public void before(JoinPoint joinPoint) {
        if (!authConfig.isEnable()) {
            return;
        }
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Permission permission = signature.getMethod().getAnnotation(Permission.class);
        // 无操作权限标注的只读接口也必须校验过滤器实际选中的集群。
        var cluster = ContextConfigHolder.CONTEXT_CONFIG.get();
        boolean checkCluster = authConfig.isEnableClusterAuthority() && cluster != null;
        if (permission == null && !checkCluster) {
            return;
        }
        List<String> actions = permission == null ? List.of() : List.of(permission.value());

        Credentials credentials = CredentialsContext.get();
        if (credentials == null || credentials.isInvalid()) {
            throw new UnAuthorizedException("credentials is invalid");
        }
        QueryWrapper<SysUserDO> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("username", credentials.getUsername());
        SysUserDO userDO = userMapper.selectOne(queryWrapper);
        if (userDO == null) {
            throw new UnAuthorizedException("用户不存在");
        }

        boolean unauthorized = !actions.isEmpty();
        boolean notFoundHideProperty = true;
        String roleIds = StringUtils.defaultString(userDO.getRoleIds());
        List<Long> roleIdList = Arrays.stream(roleIds.split(","))
                .map(String::trim).filter(StringUtils::isNotEmpty)
                .map(Long::valueOf).toList();
        for (Long roleId : roleIdList) {
            Set<String> permSet = rolePermCache.getRolePermCache().getOrDefault(roleId, Collections.emptySet());
            if (!Collections.disjoint(permSet, actions)) {
                unauthorized = false;
            }
            if (permSet.contains(authConfig.getHideClusterPropertyPerm())) {
                notFoundHideProperty = false;
            }
        }
        if (unauthorized) {
            throw new UnAuthorizedException("无权限执行此操作");
        }
        if (authConfig.isHideClusterProperty() && notFoundHideProperty) {
            credentials.setHideClusterProperty(true);
        }
        credentials.setRoleIdList(roleIdList);
        if (checkCluster) {
            clusterRoles.requireClusterAccess(cluster.getClusterInfoId());
        }
    }

}
