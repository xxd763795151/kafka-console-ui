package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AlterClientQuotaDTO;

import java.util.List;

/**
 * @author 晓东哥哥
 */
public interface ClientQuotaService {

    ResponseData getClientQuotaConfigs(List<String> types, List<String> names);

    ResponseData alterClientQuotaConfigs(AlterClientQuotaDTO request);

    ResponseData deleteClientQuotaConfigs(AlterClientQuotaDTO request);
}
