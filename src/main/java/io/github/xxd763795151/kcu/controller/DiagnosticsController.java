package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.service.BrokerAdminService;
import io.github.xxd763795151.kcu.service.ControllerAdminService;
import io.github.xxd763795151.kcu.service.ControllerApiVersionsService;
import io.github.xxd763795151.kcu.service.DiagnosticsService;
import io.github.xxd763795151.kcu.service.QuorumVoterService;
import io.github.xxd763795151.kcu.service.TransactionService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.TransactionalIdAuthorizationException;
import org.apache.kafka.common.errors.TransactionalIdNotFoundException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.springframework.web.bind.annotation.*;

import java.util.Set;

@RestController
@RequestMapping("/diagnostics")
public class DiagnosticsController {
    private final DiagnosticsService diagnostics;
    private final ControllerApiVersionsService controllerApiVersions;
    private final TransactionService transactions;
    private final QuorumVoterService quorumVoters;
    private final BrokerAdminService brokerAdmin;
    private final ControllerAdminService controllerAdmin;

    public DiagnosticsController(DiagnosticsService diagnostics, ControllerApiVersionsService controllerApiVersions,
                                 TransactionService transactions, QuorumVoterService quorumVoters,
                                 BrokerAdminService brokerAdmin, ControllerAdminService controllerAdmin) {
        this.diagnostics = diagnostics;
        this.controllerApiVersions = controllerApiVersions;
        this.transactions = transactions;
        this.quorumVoters = quorumVoters;
        this.brokerAdmin = brokerAdmin;
        this.controllerAdmin = controllerAdmin;
    }

    @GetMapping("/features")
    public ResponseData features() {
        return ResponseData.create().data(diagnostics.features()).success();
    }

    @Permission("cluster:features:validate")
    @PostMapping("/features/validate")
    public ResponseData<DiagnosticsService.FeatureReport> validateFeatures(
            @RequestBody DiagnosticsService.FeatureValidationRequest request) {
        return ResponseData.create(DiagnosticsService.FeatureReport.class).data(diagnostics.validateFeatures(request)).success();
    }

    @Permission("cluster:features:upgrade")
    @ControllerLog("升级集群特性级别")
    @PostMapping("/features/upgrade")
    public ResponseData<DiagnosticsService.FeatureReport> upgradeFeatures(
            @RequestBody DiagnosticsService.FeatureUpgradeRequest request) {
        return ResponseData.create(DiagnosticsService.FeatureReport.class).data(diagnostics.upgradeFeatures(request)).success();
    }

    @Permission("cluster:features:upgrade")
    @GetMapping("/features/upgrade")
    public ResponseData<DiagnosticsService.Features> verifyFeatureUpgrade(@RequestParam String connectionId,
                                                                         @RequestParam String clusterId) {
        return ResponseData.create(DiagnosticsService.Features.class)
                .data(diagnostics.verifyFeatureUpgrade(connectionId, clusterId)).success();
    }

    @GetMapping("/quorum")
    public ResponseData quorum() {
        return ResponseData.create().data(diagnostics.quorum()).success();
    }

    @Permission("cluster:quorum:add-voter")
    @PostMapping("/quorum/voters/preview")
    public ResponseData<QuorumVoterService.AddVoterPlan> previewAddVoter(
            @RequestBody QuorumVoterService.AddVoterPreviewRequest request) {
        return ResponseData.create(QuorumVoterService.AddVoterPlan.class)
                .data(quorumVoters.previewAddVoter(request)).success();
    }

    @Permission("cluster:quorum:add-voter")
    @ControllerLog("动态仲裁增加 Voter")
    @PostMapping("/quorum/voters")
    public ResponseData<QuorumVoterService.AddVoterReport> addVoter(
            @RequestBody QuorumVoterService.AddVoterRequest request) {
        return ResponseData.create(QuorumVoterService.AddVoterReport.class)
                .data(quorumVoters.addVoter(request)).success();
    }

    @Permission("cluster:quorum:remove-voter")
    @PostMapping("/quorum/voters/remove/preview")
    public ResponseData<QuorumVoterService.RemoveVoterPlan> previewRemoveVoter(
            @RequestBody QuorumVoterService.RemoveVoterPreviewRequest request) {
        return ResponseData.create(QuorumVoterService.RemoveVoterPlan.class)
                .data(quorumVoters.previewRemoveVoter(request)).success();
    }

    @Permission("cluster:quorum:remove-voter")
    @ControllerLog("动态仲裁移除 Voter")
    @PostMapping("/quorum/voters/remove")
    public ResponseData<QuorumVoterService.RemoveVoterReport> removeVoter(
            @RequestBody QuorumVoterService.RemoveVoterRequest request) {
        return ResponseData.create(QuorumVoterService.RemoveVoterReport.class)
                .data(quorumVoters.removeVoter(request)).success();
    }

    @Permission({"cluster:quorum:add-voter", "cluster:quorum:remove-voter"})
    @GetMapping("/quorum/verify")
    public ResponseData<DiagnosticsService.Quorum> verifyQuorum(@RequestParam String connectionId,
                                                                @RequestParam String clusterId) {
        return ResponseData.create(DiagnosticsService.Quorum.class)
                .data(quorumVoters.verifyQuorum(connectionId, clusterId)).success();
    }

    @Permission("cluster:broker:unregister")
    @PostMapping("/brokers/unregister/preview")
    public ResponseData<BrokerAdminService.UnregisterBrokerPlan> previewUnregisterBroker(
            @RequestBody BrokerAdminService.UnregisterBrokerPreviewRequest request) {
        return ResponseData.create(BrokerAdminService.UnregisterBrokerPlan.class)
                .data(brokerAdmin.previewUnregisterBroker(request)).success();
    }

    @Permission("cluster:broker:unregister")
    @ControllerLog("注销退役 Broker")
    @PostMapping("/brokers/unregister")
    public ResponseData<BrokerAdminService.UnregisterBrokerReport> unregisterBroker(
            @RequestBody BrokerAdminService.UnregisterBrokerRequest request) {
        return ResponseData.create(BrokerAdminService.UnregisterBrokerReport.class)
                .data(brokerAdmin.unregisterBroker(request)).success();
    }

    @Permission("cluster:broker:unregister")
    @GetMapping("/brokers/verify")
    public ResponseData<BrokerAdminService.BrokerSnapshot> verifyBrokers(@RequestParam String connectionId,
                                                                         @RequestParam String clusterId) {
        return ResponseData.create(BrokerAdminService.BrokerSnapshot.class)
                .data(brokerAdmin.verifyBrokers(connectionId, clusterId)).success();
    }

    @Permission("cluster:controller:unregister")
    @GetMapping("/controllers/registered")
    public ResponseData<ControllerAdminService.ControllerSnapshot> registeredControllers(@RequestParam String connectionId) {
        return ResponseData.create(ControllerAdminService.ControllerSnapshot.class)
                .data(controllerAdmin.registeredControllers(connectionId)).success();
    }

    @Permission("cluster:controller:unregister")
    @PostMapping("/controllers/unregister/preview")
    public ResponseData<ControllerAdminService.UnregisterControllerPlan> previewUnregisterController(
            @RequestBody ControllerAdminService.UnregisterControllerPreviewRequest request) {
        return ResponseData.create(ControllerAdminService.UnregisterControllerPlan.class)
                .data(controllerAdmin.previewUnregisterController(request)).success();
    }

    @Permission("cluster:controller:unregister")
    @ControllerLog("注销 Controller")
    @PostMapping("/controllers/unregister")
    public ResponseData<ControllerAdminService.UnregisterControllerReport> unregisterController(
            @RequestBody ControllerAdminService.UnregisterControllerRequest request) {
        return ResponseData.create(ControllerAdminService.UnregisterControllerReport.class)
                .data(controllerAdmin.unregisterController(request)).success();
    }

    @Permission("cluster:controller:unregister")
    @GetMapping("/controllers/verify")
    public ResponseData<ControllerAdminService.ControllerSnapshot> verifyControllers(@RequestParam String connectionId,
                                                                                     @RequestParam String clusterId) {
        return ResponseData.create(ControllerAdminService.ControllerSnapshot.class)
                .data(controllerAdmin.verifyControllers(connectionId, clusterId)).success();
    }

    @Permission("cluster:log-dirs")
    @GetMapping("/broker-log-dirs")
    public ResponseData brokerLogDirs(@RequestParam int brokerId) {
        if (brokerId < 0) {
            return ResponseData.create().failed("Broker ID 必须是非负整数");
        }
        try {
            return ResponseData.create().data(diagnostics.brokerLogDirs(brokerId)).success();
        } catch (ClusterAuthorizationException ex) {
            return ResponseData.create().failed("查询 Broker 日志目录需要 Kafka 集群级 DESCRIBE 权限");
        }
    }

    @GetMapping("/controller-api-versions")
    public ResponseData controllerApiVersions() {
        try {
            return ResponseData.create().data(controllerApiVersions.list()).success();
        } catch (IllegalArgumentException ex) {
            return ResponseData.create().failed(ex.getMessage());
        }
    }

    @Permission("cluster:transactions")
    @GetMapping("/transactions")
    public ResponseData transactions() {
        return ResponseData.create().data(transactions.list()).success();
    }

    @Permission("cluster:transactions")
    @GetMapping("/transactions/running")
    public ResponseData runningTransactions() {
        return ResponseData.create().data(transactions.running()).success();
    }

    @Permission("cluster:transactions:terminate")
    @PostMapping("/transactions/preview")
    public ResponseData previewTermination(@RequestBody TransactionService.Target target) {
        return ResponseData.create().data(transactions.preview(target)).success();
    }

    @Permission("cluster:transactions:terminate")
    @ControllerLog("终止长事务")
    @PostMapping("/transactions/terminate")
    public ResponseData terminateTransaction(@RequestBody TransactionService.TerminationRequest request) {
        return ResponseData.create().data(transactions.terminate(request)).success();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseData invalidInput(IllegalArgumentException ex) {
        return ResponseData.create().failed(ex.getMessage());
    }

    @ExceptionHandler(TransactionalIdNotFoundException.class)
    public ResponseData missingTransaction() {
        return ResponseData.create().failed("事务 ID 不存在或已过期，请刷新事务列表");
    }

    @ExceptionHandler(TransactionalIdAuthorizationException.class)
    public ResponseData transactionPermission() {
        return ResponseData.create().failed("查询详情需要该事务 ID 的 DESCRIBE 权限");
    }

    @Permission("cluster:transactions")
    @GetMapping("/transaction")
    public ResponseData transaction(@RequestParam String transactionalId) {
        if (transactionalId.isEmpty()) {
            return ResponseData.create().failed("请填写事务 ID");
        }
        return ResponseData.create().data(transactions.describe(transactionalId)).success();
    }

    @Permission("topic:partition-detail")
    @GetMapping("/tiered-offsets")
    public ResponseData tieredOffsets(@RequestParam String topic) {
        if (topic.isBlank()) {
            return ResponseData.create().failed("请指定 Topic");
        }
        try {
            return ResponseData.create().data(diagnostics.tieredOffsets(topic.trim())).success();
        } catch (TopicAuthorizationException ex) {
            return ResponseData.create().failed("查询分层存储位点需要该 Topic 的 DESCRIBE 权限");
        } catch (UnknownTopicOrPartitionException ex) {
            return ResponseData.create().failed("Topic 不存在或已删除");
        }
    }

    @Permission("topic:producers")
    @GetMapping("/producers")
    public ResponseData activeProducers(@RequestParam String topic, @RequestParam int partition) {
        if (topic.isBlank() || partition < 0) {
            return ResponseData.create().failed("请指定 Topic 和非负分区号");
        }
        try {
            return ResponseData.create().data(transactions.activeProducers(topic, partition)).success();
        } catch (TopicAuthorizationException ex) {
            return ResponseData.create().failed("查询活跃生产者需要该 Topic 的 READ 权限");
        } catch (UnknownTopicOrPartitionException ex) {
            return ResponseData.create().failed("Topic 或分区不存在");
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
