package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.ClusterRoleRelationDTO;

import java.util.Set;

/**
 * Cluster info and role relation.
 *
 * @author: xuxd
 * @since: 2023/8/23 21:42
 **/
public interface ClusterRoleRelationService {

    /** 校验访问权，返回本次命中的集群授权记录 ID。未启用数据权限时返回空集。 */
    Set<Long> requireClusterAccess(Long clusterInfoId);

    ResponseData select();

    ResponseData add(ClusterRoleRelationDTO dto);

    ResponseData delete(Long id);
}
