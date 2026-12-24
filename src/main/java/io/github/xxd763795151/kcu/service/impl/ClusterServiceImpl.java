package io.github.xxd763795151.kcu.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import io.github.xxd763795151.kcu.beans.BrokerNode;
import io.github.xxd763795151.kcu.beans.ClusterInfo;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;
import io.github.xxd763795151.kcu.beans.dos.ClusterRoleRelationDO;
import io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO;
import io.github.xxd763795151.kcu.beans.vo.ClusterInfoVO;
import io.github.xxd763795151.kcu.beans.vo.ClusterOptionVO;
import io.github.xxd763795151.kcu.config.AuthConfig;
import io.github.xxd763795151.kcu.dao.ClusterInfoMapper;
import io.github.xxd763795151.kcu.dao.ClusterRoleRelationMapper;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterService;
import io.github.xxd763795151.kcu.utils.KafkaAdminResults;
import io.github.xxd763795151.kcu.client.ClusterConsole;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.KafkaException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.util.CollectionUtils;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-08 14:23:09
 **/
@Slf4j
@Service
public class ClusterServiceImpl implements ClusterService {

    private final ClusterConsole clusterConsole;

    private final ClusterInfoMapper clusterInfoMapper;

    private final AuthConfig authConfig;

    private final ClusterRoleRelationMapper clusterRoleRelationMapper;

    public ClusterServiceImpl(final ObjectProvider<ClusterConsole> clusterConsole,
                              final ObjectProvider<ClusterInfoMapper> clusterInfoMapper,
                              final AuthConfig authConfig,
                              final ClusterRoleRelationMapper clusterRoleRelationMapper) {
        this.clusterConsole = clusterConsole.getIfAvailable();
        this.clusterInfoMapper = clusterInfoMapper.getIfAvailable();
        this.authConfig = authConfig;
        this.clusterRoleRelationMapper = clusterRoleRelationMapper;
    }

    @Override
    public ResponseData getClusterInfo() {
        return getClusterInfo(false);
    }

    @Override
    public ResponseData getClusterInfo(boolean includeFenced) {
        ClusterInfo clusterInfo;
        try {
            clusterInfo = clusterConsole.clusterInfo(includeFenced);
        } catch (KafkaException ex) {
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }
        Set<BrokerNode> nodes = clusterInfo.getNodes();
        if (nodes == null) {
            log.error("集群节点信息为空，集群地址可能不正确或集群内没有活跃节点");
            return ResponseData.create().failed("集群节点信息为空，集群地址可能不正确或集群内没有活跃节点");
        }
        clusterInfo.setNodes(new TreeSet<>(nodes));
        return ResponseData.create().data(clusterInfo).success();
    }

    @Override
    public ResponseData getClusterInfoListForSelect() {
        return ResponseData.create().
                data(clusterInfoMapper.selectList(null).stream().
                        map(e -> {
                            ClusterInfoVO vo = ClusterInfoVO.from(e);
                            vo.setProperties(Collections.emptyList());
                            vo.setAddress("");
                            return vo;
                        }).collect(Collectors.toList())).success();
    }

    @Override
    public ResponseData getClusterInfoList() {
        return ResponseData.create().data(visibleClusters().collect(Collectors.toList())).success();
    }

    @Override
    public ResponseData getClusterOptions() {
        return ResponseData.create().data(visibleClusterRecords().map(ClusterOptionVO::from).toList()).success();
    }

    private Stream<ClusterInfoVO> visibleClusters() {
        // 如果开启权限管理，当前用户没有集群切换->集群信息的编辑权限，隐藏集群的属性信息，避免ACL属性暴露出来
        Credentials credentials = CredentialsContext.get();
        return visibleClusterRecords().map(e -> {
            ClusterInfoVO vo = ClusterInfoVO.from(e);
            if (credentials != null && credentials.isHideClusterProperty()) {
                vo.setProperties(Collections.emptyList());
            }
            return vo;
        });
    }

    private Stream<ClusterInfoDO> visibleClusterRecords() {
        Credentials credentials = CredentialsContext.get();
        boolean enableClusterAuthority = credentials != null && authConfig.isEnableClusterAuthority();
        final Set<Long> clusterInfoIdSet = new HashSet<>();
        if (enableClusterAuthority) {
            List<Long> roleIdList = credentials.getRoleIdList();
            if (CollectionUtils.isEmpty(roleIdList)) {
                return Stream.empty();
            }
            QueryWrapper<ClusterRoleRelationDO> queryWrapper = new QueryWrapper<>();
            queryWrapper.in("role_id", roleIdList);
            clusterInfoIdSet.addAll(clusterRoleRelationMapper.selectList(queryWrapper).
                    stream().map(ClusterRoleRelationDO::getClusterInfoId).
                    collect(Collectors.toSet()));
        }
        return clusterInfoMapper.selectList(null).stream()
                .filter(e -> !enableClusterAuthority || clusterInfoIdSet.contains(e.getId()));
    }

    @Override
    public ResponseData addClusterInfo(ClusterInfoDO infoDO) {
        QueryWrapper<ClusterInfoDO> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("cluster_name", infoDO.getClusterName());
        if (clusterInfoMapper.selectCount(queryWrapper) > 0) {
            return ResponseData.create().failed("cluster name exist.");
        }
        clusterInfoMapper.insert(infoDO);
        Credentials credentials = CredentialsContext.get();
        boolean enableClusterAuthority = credentials != null && authConfig.isEnableClusterAuthority();
        if (enableClusterAuthority) {
            for (Long roleId : credentials.getRoleIdList()) {
                // 开启集群的数据权限控制，新增集群的时候必须要录入一条信息
                QueryWrapper<ClusterRoleRelationDO> relationQueryWrapper = new QueryWrapper<>();
                relationQueryWrapper.eq("role_id", roleId).
                        eq("cluster_info_id", infoDO.getId());
                Long count = clusterRoleRelationMapper.selectCount(relationQueryWrapper);
                if (count <= 0) {
                    ClusterRoleRelationDO relationDO = new ClusterRoleRelationDO();
                    relationDO.setRoleId(roleId);
                    relationDO.setClusterInfoId(infoDO.getId());
                    clusterRoleRelationMapper.insert(relationDO);
                }
            }
        }
        return ResponseData.create().success();
    }

    @Override
    public ResponseData deleteClusterInfo(Long id) {
        clusterInfoMapper.deleteById(id);
        Credentials credentials = CredentialsContext.get();
        boolean enableClusterAuthority = credentials != null && authConfig.isEnableClusterAuthority();
        if (enableClusterAuthority) {
            for (Long roleId : credentials.getRoleIdList()) {
                // 开启集群的数据权限控制，删除集群的时候必须要删除对应的数据权限
                QueryWrapper<ClusterRoleRelationDO> relationQueryWrapper = new QueryWrapper<>();
                relationQueryWrapper.eq("role_id", roleId).eq("cluster_info_id", id);
                clusterRoleRelationMapper.delete(relationQueryWrapper);
            }
        }
        return ResponseData.create().success();
    }

    @Override
    public ResponseData updateClusterInfo(ClusterInfoDO infoDO) {
        if (infoDO.getProperties() == null) {
            // null 的话不更新，这个是bug，设置为空字符串解决
            infoDO.setProperties("");
        }
        // 即使改回原地址和属性，旧请求的订阅关系也不能在新版本下复用。
        infoDO.setUpdateTime(Timestamp.from(Instant.now()).toString());
        clusterInfoMapper.updateById(infoDO);
        return ResponseData.create().success();
    }

    @Override
    public ResponseData peekClusterInfo() {
        return visibleClusters().findFirst()
                .map(cluster -> ResponseData.create().data(cluster).success())
                .orElseGet(() -> ResponseData.create().failed("No Cluster Info."));
    }

    @Override
    public ResponseData getBrokerApiVersionInfo() {
        try {
            var map = clusterConsole.listBrokerVersionInfo();
            List<BrokerApiVersionVO> list = new ArrayList<>(map.size());
            map.forEach((node, versions) -> list.add(BrokerApiVersionVO.from(node, versions)));
            list.sort(Comparator.comparingInt(BrokerApiVersionVO::getBrokerId));
            return ResponseData.create().data(list).success();
        } catch (KafkaException ex) {
            return ResponseData.create().failed(KafkaAdminResults.reason(ex));
        }
    }

}
