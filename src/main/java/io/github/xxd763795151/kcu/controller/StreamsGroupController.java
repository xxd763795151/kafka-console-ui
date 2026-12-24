package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.GroupOffsetInput;
import io.github.xxd763795151.kcu.service.StreamsGroupService;
import io.github.xxd763795151.kcu.utils.GroupOffsets;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.common.KafkaException;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/consumer/streams")
public class StreamsGroupController {
    private final StreamsGroupService service;

    public StreamsGroupController(StreamsGroupService service) {
        this.service = service;
    }

    @GetMapping("/assignor")
    @Permission("group:streams-config")
    public ResponseData assignor(@RequestParam String groupId) {
        return ResponseData.create().data(service.assignor(groupId)).success();
    }

    public record AssignorUpdate(String groupId, String value) {}

    @PutMapping("/assignor")
    @Permission("group:streams-config:edit")
    @ControllerLog("设置 Streams 组分配器")
    public ResponseData updateAssignor(@RequestBody AssignorUpdate update) {
        service.changeAssignor(update.groupId(), update.value(), AlterConfigOp.OpType.SET);
        return ResponseData.create().success();
    }

    @DeleteMapping("/assignor")
    @Permission("group:streams-config:edit")
    @ControllerLog("恢复 Streams 组默认分配器")
    public ResponseData restoreAssignor(@RequestParam String groupId) {
        service.changeAssignor(groupId, null, AlterConfigOp.OpType.DELETE);
        return ResponseData.create().success();
    }

    @GetMapping("/offsets")
    @Permission("group:consumer-detail")
    public ResponseData offsets(@RequestParam String groupId) {
        return ResponseData.create().data(service.offsets(groupId)).success();
    }

    public record ResetRequest(String groupId, List<GroupOffsetInput> partitions) {}

    @PutMapping("/offsets")
    @Permission("group:streams-offset:reset")
    @ControllerLog("重置 Streams 组已提交位点")
    public ResponseData reset(@RequestBody ResetRequest request) {
        return ResponseData.create().data(service.reset(request.groupId(), request.partitions())).success();
    }

    @DeleteMapping("/group")
    @Permission("group:del")
    @ControllerLog("删除空 Streams 组")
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
