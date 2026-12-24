package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.service.ShareGroupService;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.common.KafkaException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/consumer/share")
public class ShareGroupController {
    private final ShareGroupService service;

    public ShareGroupController(ShareGroupService service) {
        this.service = service;
    }

    @GetMapping("/config")
    @Permission("group:share-config")
    public ResponseData settings(@RequestParam String groupId) {
        return ResponseData.create().data(service.settings(groupId)).success();
    }

    public record SettingUpdate(String groupId, String name, String value) {}

    @GetMapping("/config/dlq")
    @Permission("group:share-config")
    public ResponseData dlqSettings(@RequestParam String groupId) {
        return ResponseData.create().data(service.dlqSettings(groupId)).success();
    }

    @PutMapping("/config")
    @Permission("group:share-config:edit")
    @ControllerLog("更新 Share 组配置")
    public ResponseData update(@RequestBody SettingUpdate update) {
        service.changeSetting(update.groupId(), update.name(), update.value(), AlterConfigOp.OpType.SET);
        return ResponseData.create().success();
    }

    @DeleteMapping("/config")
    @Permission("group:share-config:edit")
    @ControllerLog("恢复 Share 组配置默认值")
    public ResponseData restore(@RequestParam String groupId, @RequestParam String name) {
        service.changeSetting(groupId, name, null, AlterConfigOp.OpType.DELETE);
        return ResponseData.create().success();
    }

    public record ResetRequest(String groupId, List<GroupOffsetInput> partitions) {}

    @GetMapping("/offsets/committed")
    @Permission("group:consumer-detail")
    public ResponseData committed(@RequestParam String sourceGroup) {
        return ResponseData.create().data(service.committedOffsets(sourceGroup)).success();
    }

    public record CsvPreview(String groupId, String csv) {}

    @PostMapping("/offsets/csv-preview")
    @Permission("group:share-offset:initialize")
    public ResponseData csvPreview(@RequestBody CsvPreview request) {
        return ResponseData.create().data(service.offsetsFromCsv(request.groupId(), request.csv())).success();
    }

    @PutMapping("/offsets/initialize")
    @Permission("group:share-offset:initialize")
    @ControllerLog("初始化 Share 组分区起始位点")
    public ResponseData initialize(@RequestBody ResetRequest request) {
        return ResponseData.create().data(service.initialize(request.groupId(), request.partitions())).success();
    }

    @PutMapping("/offsets")
    @Permission("group:share-offset:reset")
    @ControllerLog("重置 Share 组分区起始位点")
    public ResponseData reset(@RequestBody ResetRequest request) {
        return ResponseData.create().data(service.reset(request.groupId(), request.partitions())).success();
    }

    public record DeleteOffsetsRequest(String groupId, List<String> topics) {}

    @DeleteMapping("/offsets")
    @Permission("group:share-offset:delete")
    @ControllerLog("按 Topic 删除 Share 组位点")
    public ResponseData deleteOffsets(@RequestBody DeleteOffsetsRequest request) {
        return ResponseData.create().data(service.deleteOffsets(request.groupId(), request.topics())).success();
    }

    @DeleteMapping("/group")
    @Permission("group:del")
    @ControllerLog("删除空 Share 组")
    public ResponseData deleteGroup(@RequestParam String groupId) {
        service.deleteGroup(groupId);
        return ResponseData.create().success();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseData invalidInput(IllegalArgumentException ex) {
        return ResponseData.create().failed(ex.getMessage());
    }

    @ExceptionHandler(KafkaException.class)
    public ResponseData kafkaError(KafkaException ex) {
        return ResponseData.create().failed(GroupOffsets.failure(ex));
    }
}
