package com.xuxd.kafka.console.service.impl;

import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dto.ClusterInfoDTO;
import com.xuxd.kafka.console.cache.RolePermCache;
import com.xuxd.kafka.console.config.AuthConfig;
import com.xuxd.kafka.console.config.ClusterConnectionForm;
import com.xuxd.kafka.console.config.ContextConfig;
import com.xuxd.kafka.console.dao.ClusterInfoMapper;
import com.xuxd.kafka.console.exception.UnAuthorizedException;
import com.xuxd.kafka.console.filter.CredentialsContext;
import com.xuxd.kafka.console.service.ClusterConnectionTestService;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Set;

@Service
@RequiredArgsConstructor
public class ClusterConnectionTestServiceImpl implements ClusterConnectionTestService {
    private final AuthConfig auth;
    private final RolePermCache permissions;
    private final ClusterRoleRelationService clusterRoles;
    private final ClusterInfoMapper clusters;
    private final ClusterConnectionForm connectionForm;
    private final ClusterConnectionProbe probe;

    @Override
    public ResponseData<Report> test(ClusterInfoDTO form) {
        var response = ResponseData.create(Report.class);
        boolean edit = form.getId() != null;
        if (auth.isEnable()) {
            // @Permission 已加载当前角色，按实际表单再核对本次操作。
            String action = edit ? "op:cluster-switch:edit" : "op:cluster-switch:add";
            var user = CredentialsContext.get();
            if (user == null || user.getRoleIdList() == null || user.getRoleIdList().stream().noneMatch(
                    role -> permissions.getRolePermCache().getOrDefault(role, Set.of()).contains(action))) {
                throw new UnAuthorizedException("无权测试该连接");
            }
        }
        if (edit) {
            clusterRoles.requireClusterAccess(form.getId());
            if (clusters.selectById(form.getId()) == null) {
                return response.failed("该集群配置已不存在");
            }
        }
        var report = probe.test(ContextConfig.from(connectionForm.parse(form)));
        response.data(report);
        if (!report.broker().connected()) {
            return response.failed("Broker 连接失败");
        }
        if (report.controller() != null) {
            if (!report.controller().connected()) {
                return response.failed("Broker 已连通，Controller 验证失败");
            }
            if (!report.controller().clusterId().equals(report.broker().clusterId())) {
                return response.failed("Broker 与 Controller 的集群 ID 不一致");
            }
        }
        return response.success("连接测试通过");
    }
}
