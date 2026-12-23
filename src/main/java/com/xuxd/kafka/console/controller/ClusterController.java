package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.aspect.annotation.ControllerLog;
import com.xuxd.kafka.console.aspect.annotation.Permission;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dto.ClusterInfoDTO;
import com.xuxd.kafka.console.config.ClusterConnectionForm;
import com.xuxd.kafka.console.service.ClusterConnectionTestService;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import com.xuxd.kafka.console.service.ClusterService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-08 14:26:11
 **/
@RestController
@RequiredArgsConstructor
@RequestMapping("/cluster")
public class ClusterController {

    private final ClusterService clusterService;
    private final ClusterConnectionForm connectionForm;
    private final ClusterConnectionTestService connectionTests;
    private final ClusterRoleRelationService clusterRoles;

    @ExceptionHandler(ClusterConnectionForm.InvalidForm.class)
    public Object invalidForm(ClusterConnectionForm.InvalidForm error) {
        return ResponseData.create().failed(error.getMessage());
    }

    @Permission("op:cluster-switch:add")
    @PostMapping("/info/test")
    public Object testAddClusterInfo(@RequestBody ClusterInfoDTO dto) {
        return connectionTests.testAdd(dto);
    }

    @Permission("op:cluster-switch:edit")
    @PutMapping("/info/test")
    public Object testUpdateClusterInfo(@RequestBody ClusterInfoDTO dto) {
        return connectionTests.testUpdate(dto);
    }

    @GetMapping
    public Object getClusterInfo(@RequestParam(defaultValue = "false") boolean includeFenced) {
        return clusterService.getClusterInfo(includeFenced);
    }

    @Permission({"op:cluster-switch", "user-manage:cluster-role:add"})
    @GetMapping("/info")
    public Object getClusterInfoList(@RequestParam(defaultValue = "false") boolean optionsOnly) {
        return optionsOnly ? clusterService.getClusterOptions() : clusterService.getClusterInfoList();
    }

    @Permission("op:cluster-switch:switch")
    @GetMapping("/info/options")
    public Object getClusterOptions() {
        return clusterService.getClusterOptions();
    }

    @Permission({"user-manage:cluster-role:add"})
    @GetMapping("/info/select")
    public Object getClusterInfoListForSelect() {
        return clusterService.getClusterInfoListForSelect();
    }

    @ControllerLog("增加集群信息")
    @Permission("op:cluster-switch:add")
    @PostMapping("/info")
    public Object addClusterInfo(@RequestBody ClusterInfoDTO dto) {
        return clusterService.addClusterInfo(connectionForm.parse(dto));
    }

    @ControllerLog("删除集群信息")
    @Permission("op:cluster-switch:del")
    @DeleteMapping("/info")
    public Object deleteClusterInfo(@RequestBody ClusterInfoDTO dto) {
        clusterRoles.requireClusterAccess(dto.getId());
        return clusterService.deleteClusterInfo(dto.getId());
    }

    @ControllerLog("编辑集群信息")
    @Permission("op:cluster-switch:edit")
    @PutMapping("/info")
    public Object updateClusterInfo(@RequestBody ClusterInfoDTO dto) {
        clusterRoles.requireClusterAccess(dto.getId());
        return clusterService.updateClusterInfo(connectionForm.parse(dto));
    }

    @Permission
    @GetMapping("/info/peek")
    public Object peekClusterInfo() {
        return clusterService.peekClusterInfo();
    }

    @GetMapping("/info/api/version")
    public Object getBrokerApiVersionInfo() {
        return clusterService.getBrokerApiVersionInfo();
    }
}
