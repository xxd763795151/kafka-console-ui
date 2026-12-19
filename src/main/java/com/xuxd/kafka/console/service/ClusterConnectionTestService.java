package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.ResponseData;
import com.xuxd.kafka.console.beans.dto.ClusterInfoDTO;

public interface ClusterConnectionTestService {
    record Endpoint(boolean connected, String clusterId, Integer onlineBrokers, Integer fencedBrokers, String message) {}
    record Report(Endpoint broker, Endpoint controller, long elapsedMs) {}

    ResponseData<Report> testAdd(ClusterInfoDTO form);

    ResponseData<Report> testUpdate(ClusterInfoDTO form);
}
