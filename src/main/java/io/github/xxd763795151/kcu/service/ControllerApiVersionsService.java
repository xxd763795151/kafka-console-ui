package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.vo.BrokerApiVersionVO;

import java.util.List;

public interface ControllerApiVersionsService {
    record ControllerApis(int nodeId, String address, List<BrokerApiVersionVO.ApiDetail> apiDetails, String error) {}

    List<ControllerApis> list();
}
