package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dos.ClusterInfoDO;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-10-08 14:22:30
 **/
public interface ClusterService {
    ResponseData getClusterInfo();

    ResponseData getClusterInfo(boolean includeFenced);

    ResponseData getClusterInfoListForSelect();

    ResponseData getClusterInfoList();

    ResponseData getClusterOptions();

    ResponseData addClusterInfo(ClusterInfoDO infoDO);

    ResponseData deleteClusterInfo(Long id);

    ResponseData updateClusterInfo(ClusterInfoDO infoDO);

    ResponseData peekClusterInfo();

    ResponseData getBrokerApiVersionInfo();
}
