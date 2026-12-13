package com.xuxd.kafka.console.service;

import com.xuxd.kafka.console.beans.vo.BrokerApiVersionVO;

import java.util.List;

public interface ControllerApiVersionsService {
    record ControllerApis(int nodeId, String address, List<BrokerApiVersionVO.ApiDetail> apiDetails, String error) {}

    List<ControllerApis> list();
}
