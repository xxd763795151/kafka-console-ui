package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.aspect.annotation.ControllerLog;
import com.xuxd.kafka.console.aspect.annotation.Permission;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.service.ClientMetricsService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/config/client-metrics")
public class ClientMetricsController {
    private final ClientMetricsService service;

    public ClientMetricsController(ClientMetricsService service) {
        this.service = service;
    }

    @Permission("cluster:client-metrics")
    @GetMapping
    public ResponseData list() {
        return ResponseData.create().data(service.list()).success();
    }

    @Permission("cluster:client-metrics:edit")
    @ControllerLog("保存客户端遥测订阅")
    @PostMapping
    public ResponseData save(@RequestBody ClientMetricsService.Change change) {
        service.save(change);
        return ResponseData.create().success();
    }

    @Permission("cluster:client-metrics:delete")
    @ControllerLog("删除客户端遥测订阅")
    @DeleteMapping
    public ResponseData delete(@RequestBody ClientMetricsService.Deletion deletion) {
        service.delete(deletion);
        return ResponseData.create().success();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseData invalid(IllegalArgumentException ex) {
        return ResponseData.create().failed(ex.getMessage());
    }

    @ExceptionHandler(KafkaException.class)
    public ResponseData kafkaError(KafkaException ex) {
        if (ex instanceof ClusterAuthorizationException) {
            return ResponseData.create().failed("查询订阅需要 Kafka 集群级 DESCRIBE_CONFIGS 权限，保存和删除还需 ALTER_CONFIGS 权限");
        }
        if (ex instanceof TimeoutException) {
            return ResponseData.create().failed("Kafka 请求超时，请刷新核对实际订阅后再重试");
        }
        return ResponseData.create().failed(KafkaAdminResults.reason(ex));
    }
}
