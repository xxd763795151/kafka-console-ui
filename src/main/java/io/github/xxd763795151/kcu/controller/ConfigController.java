package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AlterConfigDTO;
import io.github.xxd763795151.kcu.beans.enums.AlterType;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ConfigService;
import java.util.HashMap;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-09-08 16:08:22
 **/
@RestController
@RequestMapping("/config")
public class ConfigController {

    private final Map<String, Object> configMap;

    private final ConfigService configService;

    public ConfigController(KafkaConfig config, ConfigService configService) {
        // 只公开首页约定的字段，后续新增的连接配置不应自动出现在响应中。
        this.configMap = new HashMap<>();
        configMap.put("cacheAdminConnection", config.isCacheAdminConnection());
        configMap.put("cacheProducerConnection", config.isCacheProducerConnection());
        configMap.put("cacheConsumerConnection", config.isCacheConsumerConnection());
        configMap.put("consumerConfirmThreshold", config.getConsumerConfirmThreshold());
        if (config.getBootstrapServer() != null) {
            configMap.put("bootstrapServer", config.getBootstrapServer());
        }
        if (config.getZookeeperAddr() != null) {
            configMap.put("zookeeperAddr", config.getZookeeperAddr());
        }
        // 首页仅展示已配置的属性名，不能把默认集群的凭据发给浏览器。
        if (config.getProperties() != null) {
            Map<String, String> masked = new HashMap<>();
            config.getProperties().stringPropertyNames().forEach(key -> masked.put(key, "******"));
            this.configMap.put("properties", masked);
        }
        this.configService = configService;
    }

    @GetMapping("/console")
    public Object getConfig() {
        return ResponseData.create().data(configMap).success();
    }

    @Permission("topic:property-config")
    @GetMapping("/topic")
    public Object getTopicConfig(String topic) {
        return configService.getTopicConfig(topic);
    }

    @ControllerLog("编辑topic配置")
    @Permission("topic:property-config:edit")
    @PostMapping("/topic")
    public Object setTopicConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterTopicConfig(dto.getEntity(), dto.to(), AlterType.SET);
    }

    public record RemoteCopyLagRequest(String topic, String lagMs, String lagBytes) {}

    @ControllerLog("设置 Topic 分层存储上传延迟")
    @Permission("topic:property-config:edit")
    @PostMapping("/topic/remote-copy-lag")
    public Object setRemoteCopyLag(@RequestBody RemoteCopyLagRequest request) {
        return configService.setRemoteCopyLag(request.topic(), request.lagMs(), request.lagBytes());
    }

    @ControllerLog("删除topic配置")
    @Permission("topic:property-config:del")
    @DeleteMapping("/topic")
    public Object deleteTopicConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterTopicConfig(dto.getEntity(), dto.to(), AlterType.DELETE);
    }

    @Permission("cluster:property-config")
    @GetMapping("/broker")
    public Object getBrokerConfig(String brokerId) {
        return configService.getBrokerConfig(brokerId);
    }

    @ControllerLog("设置broker配置")
    @Permission("cluster:edit")
    @PostMapping("/broker")
    public Object setBrokerConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterBrokerConfig(dto.getEntity(), dto.to(), AlterType.SET);
    }

    @ControllerLog("编辑broker配置")
    @Permission("cluster:edit")
    @DeleteMapping("/broker")
    public Object deleteBrokerConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterBrokerConfig(dto.getEntity(), dto.to(), AlterType.DELETE);
    }

    @Permission("cluster:log-config")
    @GetMapping("/broker/logger")
    public Object getBrokerLoggerConfig(String brokerId) {
        return configService.getBrokerLoggerConfig(brokerId);
    }

    @ControllerLog("编辑broker日志配置")
    @Permission("cluster:edit")
    @PostMapping("/broker/logger")
    public Object setBrokerLoggerConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterBrokerLoggerConfig(dto.getEntity(), dto.to(), AlterType.SET);
    }

    @ControllerLog("删除broker日志配置")
    @Permission("cluster:edit")
    @DeleteMapping("/broker/logger")
    public Object deleteBrokerLoggerConfig(@RequestBody AlterConfigDTO dto) {
        return configService.alterBrokerLoggerConfig(dto.getEntity(), dto.to(), AlterType.DELETE);
    }
}
