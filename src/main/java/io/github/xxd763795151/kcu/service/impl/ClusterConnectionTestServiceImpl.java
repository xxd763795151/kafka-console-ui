package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.ClusterInfoDTO;
import io.github.xxd763795151.kcu.config.ClusterConnectionForm;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.service.ClusterConnectionTestService;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ClusterConnectionTestServiceImpl implements ClusterConnectionTestService {
    private final ClusterRoleRelationService clusterRoles;
    private final ClusterInfoMapper clusters;
    private final ClusterConnectionForm connectionForm;
    private final ClusterConnectionProbe probe;

    @Override
    public ResponseData<Report> testAdd(ClusterInfoDTO form) {
        return probe(form);
    }

    @Override
    public ResponseData<Report> testUpdate(ClusterInfoDTO form) {
        clusterRoles.requireClusterAccess(form.getId());
        if (form.getId() == null || clusters.selectById(form.getId()) == null) {
            return ResponseData.create(Report.class).failed("该集群配置已不存在");
        }
        return probe(form);
    }

    private ResponseData<Report> probe(ClusterInfoDTO form) {
        var response = ResponseData.create(Report.class);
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
