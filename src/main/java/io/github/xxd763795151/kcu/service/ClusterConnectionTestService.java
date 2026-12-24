package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.ClusterInfoDTO;

public interface ClusterConnectionTestService {
    record Endpoint(boolean connected, String clusterId, Integer onlineBrokers, Integer fencedBrokers, String message) {}
    record Report(Endpoint broker, Endpoint controller, long elapsedMs) {}

    ResponseData<Report> testAdd(ClusterInfoDTO form);

    ResponseData<Report> testUpdate(ClusterInfoDTO form);
}
