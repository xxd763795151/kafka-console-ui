package com.xuxd.kafka.console.controller;

import com.xuxd.kafka.console.aspect.annotation.Permission;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.service.ControllerApiVersionsService;
import com.xuxd.kafka.console.service.DiagnosticsService;
import com.xuxd.kafka.console.utils.KafkaAdminResults;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/diagnostics")
public class DiagnosticsController {
    private final DiagnosticsService diagnostics;
    private final ControllerApiVersionsService controllerApiVersions;

    public DiagnosticsController(DiagnosticsService diagnostics, ControllerApiVersionsService controllerApiVersions) {
        this.diagnostics = diagnostics;
        this.controllerApiVersions = controllerApiVersions;
    }

    @GetMapping("/features")
    public ResponseData features() {
        return ResponseData.create().data(diagnostics.features()).success();
    }

    @GetMapping("/quorum")
    public ResponseData quorum() {
        return ResponseData.create().data(diagnostics.quorum()).success();
    }

    @GetMapping("/controller-api-versions")
    public ResponseData controllerApiVersions() {
        try {
            return ResponseData.create().data(controllerApiVersions.list()).success();
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        }
    }

    public record GroupQuery(String groupId, Set<GroupState> states, GroupType type) {}

    @PostMapping("/groups")
    public ResponseData groups(@RequestBody GroupQuery query) {
        return ResponseData.create().data(diagnostics.groups(query.groupId(), query.states(), query.type())).success();
    }

    @Permission("group:client")
    @GetMapping("/members")
    public ResponseData members(@RequestParam String groupId, @RequestParam String type) {
        return ResponseData.create().data(diagnostics.members(groupId, GroupType.parse(type))).success();
    }

    @Permission("group:client")
    @GetMapping("/streams-topology")
    public ResponseData streamsTopology(@RequestParam String groupId) {
        return ResponseData.create().data(diagnostics.streamsTopology(groupId)).success();
    }

    @Permission("group:consumer-detail")
    @GetMapping("/share-offsets")
    public ResponseData shareOffsets(@RequestParam String groupId) {
        return ResponseData.create().data(diagnostics.shareOffsets(groupId)).success();
    }

    @ExceptionHandler(KafkaException.class)
    public ResponseData kafkaError(KafkaException ex) {
        return ResponseData.create().failed(KafkaAdminResults.reason(ex));
    }
}
