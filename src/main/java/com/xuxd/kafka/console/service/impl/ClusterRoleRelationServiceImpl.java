package com.xuxd.kafka.console.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dos.ClusterInfoDO;
import com.xuxd.kafka.console.beans.dos.ClusterRoleRelationDO;
import com.xuxd.kafka.console.beans.dos.SysRoleDO;
import com.xuxd.kafka.console.beans.dto.ClusterRoleRelationDTO;
import com.xuxd.kafka.console.beans.vo.ClusterRoleRelationVO;
import com.xuxd.kafka.console.config.AuthConfig;
import com.xuxd.kafka.console.dao.ClusterInfoMapper;
import com.xuxd.kafka.console.dao.ClusterRoleRelationMapper;
import com.xuxd.kafka.console.dao.SysRoleMapper;
import com.xuxd.kafka.console.exception.UnAuthorizedException;
import com.xuxd.kafka.console.filter.CredentialsContext;
import com.xuxd.kafka.console.service.ClusterRoleRelationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * @author: xuxd
 * @since: 2023/8/23 21:50
 **/
@Slf4j
@Service
public class ClusterRoleRelationServiceImpl implements ClusterRoleRelationService {

    private final ClusterRoleRelationMapper mapper;

    private final SysRoleMapper roleMapper;

    private final ClusterInfoMapper clusterInfoMapper;

    private final AuthConfig authConfig;

    public ClusterRoleRelationServiceImpl(final ClusterRoleRelationMapper mapper,
                                          final SysRoleMapper roleMapper,
                                          final ClusterInfoMapper clusterInfoMapper,
                                          final AuthConfig authConfig) {
        this.mapper = mapper;
        this.roleMapper = roleMapper;
        this.clusterInfoMapper = clusterInfoMapper;
        this.authConfig = authConfig;
    }

    @Override
    public void requireClusterAccess(Long clusterInfoId) {
        if (!authConfig.isEnable() || !authConfig.isEnableClusterAuthority()) {
            return;
        }
        var credentials = CredentialsContext.get();
        var roles = credentials == null ? null : credentials.getRoleIdList();
        if (clusterInfoId == null || roles == null || roles.isEmpty()
                || !mapper.exists(new QueryWrapper<ClusterRoleRelationDO>()
                .eq("cluster_info_id", clusterInfoId).in("role_id", roles))) {
            throw new UnAuthorizedException("无权访问当前集群");
        }
    }

    @Override
    public ResponseData select() {
        if (!authConfig.isEnableClusterAuthority()) {
            return ResponseData.create().data(Collections.emptyList()).success();
        }
        List<ClusterRoleRelationDO> dos = mapper.selectList(null);

        Map<Long, SysRoleDO> roleMap = roleMapper.selectList(null).stream().
                collect(Collectors.toMap(SysRoleDO::getId, Function.identity(), (e1, e2) -> e2));
        Map<Long, ClusterInfoDO> clusterMap = clusterInfoMapper.selectList(null).stream().
                collect(Collectors.toMap(ClusterInfoDO::getId, Function.identity(), (e1, e2) -> e2));
        List<ClusterRoleRelationVO> vos = dos.stream().
                map(aDo -> {
                    ClusterRoleRelationVO vo = ClusterRoleRelationVO.from(aDo);
                    if (roleMap.containsKey(vo.getRoleId())) {
                        vo.setRoleName(roleMap.get(vo.getRoleId()).getRoleName());
                    }
                    if (clusterMap.containsKey(vo.getClusterInfoId())) {
                        vo.setClusterName(clusterMap.get(vo.getClusterInfoId()).getClusterName());
                    }
                    return vo;
                }).collect(Collectors.toList());
        return ResponseData.create().data(vos).success();
    }

    @Override
    public ResponseData add(ClusterRoleRelationDTO dto) {
        if (!authConfig.isEnableClusterAuthority()) {
            return ResponseData.create().failed("未启用集群的数据权限管理");
        }
        ClusterRoleRelationDO relationDO = dto.toDO();
        if (relationDO.getClusterInfoId() == -1L) {
            // all insert
            for (ClusterInfoDO clusterInfoDO : clusterInfoMapper.selectList(null)) {
                ClusterRoleRelationDO aDo = new ClusterRoleRelationDO();
                aDo.setRoleId(relationDO.getRoleId());
                aDo.setClusterInfoId(clusterInfoDO.getId());
                insertIfNotExist(aDo);
            }
        } else {
            insertIfNotExist(relationDO);
        }
        return ResponseData.create().success();
    }

    @Override
    public ResponseData delete(Long id) {
        if (!authConfig.isEnableClusterAuthority()) {
            return ResponseData.create().failed("未启用集群的数据权限管理");
        }
        mapper.deleteById(id);
        return ResponseData.create().success();
    }

    private void insertIfNotExist(ClusterRoleRelationDO relationDO) {
        QueryWrapper<ClusterRoleRelationDO> queryWrapper = new QueryWrapper<>();
        queryWrapper.eq("role_id", relationDO.getRoleId()).
                eq("cluster_info_id", relationDO.getClusterInfoId());
        Long count = mapper.selectCount(queryWrapper);
        if (count > 0) {
            log.info("已存在，不再增加：{}", relationDO);
            return;
        }
        mapper.insert(relationDO);
    }
}
