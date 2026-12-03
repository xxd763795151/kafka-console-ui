package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.aspect.annotation.ControllerLog;
import com.xuxd.kafka.console.aspect.annotation.Permission;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.service.GroupOffsets;
import com.xuxd.kafka.console.service.StreamsGroupService;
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

    @GetMapping("/offsets")
    @Permission("group:consumer-detail")
    public ResponseData offsets(@RequestParam String groupId) {
        return ResponseData.create().data(service.offsets(groupId)).success();
    }

    public record ResetRequest(String groupId, List<GroupOffsets.OffsetInput> partitions) {}

    @PutMapping("/offsets")
    @Permission("group:streams-offset:reset")
    @ControllerLog("重置 Streams 组已提交位点")
    public ResponseData reset(@RequestBody ResetRequest request) {
        return ResponseData.create().data(service.reset(request.groupId(), request.partitions())).success();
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
