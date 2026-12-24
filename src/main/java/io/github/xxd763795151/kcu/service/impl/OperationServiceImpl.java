package io.github.xxd763795151.kcu.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.xxd763795151.kcu.beans.ConsoleData;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dos.*;
import io.github.xxd763795151.kcu.beans.vo.CurrentReassignmentVO;
import io.github.xxd763795151.kcu.dao.*;
import io.github.xxd763795151.kcu.service.OperationService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import io.github.xxd763795151.kcu.client.OperationConsole;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.PartitionReassignment;
import org.apache.kafka.common.TopicPartition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;
import tools.jackson.databind.json.JsonMapper;

import java.util.*;
import java.util.stream.Collectors;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-24 23:12:54
 **/
@Slf4j
@Service
public class OperationServiceImpl implements OperationService {

    private final OperationConsole operationConsole;

    private final ClusterInfoMapper clusterInfoMapper;

    private final ClusterRoleRelationMapper clusterRoleRelationMapper;

    private final SysRoleMapper sysRoleMapper;

    private final SysUserMapper sysUserMapper;

    private final KafkaUserMapper kafkaUserMapper;

    public OperationServiceImpl(OperationConsole operationConsole,
                                ClusterInfoMapper clusterInfoMapper,
                                ClusterRoleRelationMapper clusterRoleRelationMapper,
                                SysRoleMapper sysRoleMapper,
                                SysUserMapper sysUserMapper,
                                KafkaUserMapper kafkaUserMapper) {
        this.operationConsole = operationConsole;
        this.clusterInfoMapper = clusterInfoMapper;
        this.clusterRoleRelationMapper = clusterRoleRelationMapper;
        this.sysRoleMapper = sysRoleMapper;
        this.sysUserMapper = sysUserMapper;
        this.kafkaUserMapper = kafkaUserMapper;
    }

    @Override
    public ResponseData electPreferredLeader(String topic, int partition) {
        Set<TopicPartition> partitions = partition == -1 ? operationConsole.getTopicPartitions(topic)
                : Set.of(new TopicPartition(topic, partition));
        return operationConsole.electPreferredLeader(partitions).toResponse();
    }

    @Override
    public ResponseData configThrottle(List<Integer> brokerList, long size) {
        return operationConsole.modifyInterBrokerThrottle(new HashSet<>(brokerList), size).toResponse();
    }

    @Override
    public ResponseData removeThrottle(List<Integer> brokerList) {
        return operationConsole.clearBrokerLevelThrottles(new HashSet<>(brokerList)).toResponse();
    }

    @Override
    public ResponseData currentReassignments() {
        Map<TopicPartition, PartitionReassignment> reassignmentMap = operationConsole.currentReassignments();
        List<CurrentReassignmentVO> vos = reassignmentMap.entrySet().stream().map(entry -> {
            TopicPartition partition = entry.getKey();
            PartitionReassignment reassignment = entry.getValue();
            return new CurrentReassignmentVO(partition.topic(),
                    partition.partition(), reassignment.replicas(), reassignment.addingReplicas(), reassignment.removingReplicas());
        }).collect(Collectors.toList());
        return ResponseData.create().data(vos).success();
    }

    @Override
    public ResponseData cancelReassignment(TopicPartition partition) {
        Map<TopicPartition, Throwable> res = operationConsole.cancelPartitionReassignments(Collections.singleton(partition));
        if (!res.isEmpty()) {
            StringBuilder sb = new StringBuilder("Failed: ");
            res.forEach((p, t) -> {
                sb.append(p.toString()).append(": ").append(KafkaAdminResults.reason(t)).append(System.lineSeparator());
            });
            return ResponseData.create().failed(sb.toString());
        }
        return ResponseData.create().success();
    }

    @Override
    public ResponseData proposedAssignments(String topic, List<Integer> brokerList) {
        Map<TopicPartition, List<Integer>> assignments = operationConsole.proposedAssignments(topic, brokerList);
        List<CurrentReassignmentVO> res = new ArrayList<>(assignments.size());
        assignments.forEach((tp, replicas) -> {
            CurrentReassignmentVO vo = new CurrentReassignmentVO(tp.topic(), tp.partition(),
                    replicas, null, null);
            res.add(vo);
        });
        return ResponseData.create().data(res).success();
    }

    @Override
    public ResponseEntity<byte[]> export() throws Exception {

        List<ClusterInfoDO> clusterInfoList = clusterInfoMapper.selectList(null);
        List<ClusterRoleRelationDO> clusterRoleRelationList = clusterRoleRelationMapper.selectList(null);
        List<SysRoleDO> sysRoleList = sysRoleMapper.selectList(null);
        List<SysUserDO> sysUserList = sysUserMapper.selectList(null);
        List<KafkaUserDO> kafkaUserList = kafkaUserMapper.selectList(null);
        ConsoleData consoleData = new ConsoleData();
        consoleData.setClusterInfoList(clusterInfoList);
        consoleData.setClusterRoleRelationList(clusterRoleRelationList);
        consoleData.setSysRoleList(sysRoleList);
        consoleData.setSysUserList(sysUserList);
        consoleData.setKafkaUserList(kafkaUserList);

        byte[] jsonBytes = JsonMapper.shared().writerWithDefaultPrettyPrinter().writeValueAsBytes(consoleData);

        String filename = "kafka-console-ui-export.json";

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + filename)
                .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                .body(jsonBytes);
    }

    @Override
    public ResponseData importData(ConsoleData data) throws Exception {
        if (!CollectionUtils.isEmpty(data.getClusterInfoList())) {
            Set<Long> idSet = clusterInfoMapper.selectList(new QueryWrapper<ClusterInfoDO>().select("id"))
                    .stream().map(ClusterInfoDO::getId).collect(Collectors.toSet());
            for (ClusterInfoDO infoDO : data.getClusterInfoList()) {
                if (!idSet.contains(infoDO.getId())) {
                    clusterInfoMapper.insert(infoDO);
                    log.info("导入集群，ID={}", infoDO.getId());
                }
            }
        }
        if (!CollectionUtils.isEmpty(data.getClusterRoleRelationList())) {
            Set<Long> idSet = clusterRoleRelationMapper.selectList(new QueryWrapper<ClusterRoleRelationDO>().select("id"))
                    .stream().map(ClusterRoleRelationDO::getId).collect(Collectors.toSet());
            for (ClusterRoleRelationDO relationDO : data.getClusterRoleRelationList()) {
                if (!idSet.contains(relationDO.getId())) {
                    clusterRoleRelationMapper.insert(relationDO);
                    log.info("导入集群角色关联，ID={}", relationDO.getId());
                }
            }
        }
        if (!CollectionUtils.isEmpty(data.getSysRoleList())) {
            Set<Long> idSet = sysRoleMapper.selectList(new QueryWrapper<SysRoleDO>().select("id"))
                    .stream().map(SysRoleDO::getId).collect(Collectors.toSet());
            for (SysRoleDO roleDO : data.getSysRoleList()) {
                if (!idSet.contains(roleDO.getId())) {
                    sysRoleMapper.insert(roleDO);
                    log.info("导入角色，ID={}", roleDO.getId());
                }
            }
        }
        if (!CollectionUtils.isEmpty(data.getSysUserList())) {
            Set<Long> idSet = sysUserMapper.selectList(new QueryWrapper<SysUserDO>().select("id"))
                    .stream().map(SysUserDO::getId).collect(Collectors.toSet());
            for (SysUserDO userDO : data.getSysUserList()) {
                if (!idSet.contains(userDO.getId())) {
                    sysUserMapper.insert(userDO);
                    log.info("导入控制台用户，ID={}", userDO.getId());
                }
            }
        }
        if (!CollectionUtils.isEmpty(data.getKafkaUserList())) {
            Set<Long> idSet = kafkaUserMapper.selectList(new QueryWrapper<KafkaUserDO>().select("id"))
                    .stream().map(KafkaUserDO::getId).collect(Collectors.toSet());
            for (KafkaUserDO userDO : data.getKafkaUserList()) {
                if (!idSet.contains(userDO.getId())) {
                    kafkaUserMapper.insert(userDO);
                    log.info("导入 Kafka 用户，ID={}", userDO.getId());
                }
            }
        }
        return ResponseData.create().success();
    }
}
