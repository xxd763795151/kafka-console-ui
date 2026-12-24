package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AlterClientQuotaDTO;
import io.github.xxd763795151.kcu.beans.dto.QueryClientQuotaDTO;
import io.github.xxd763795151.kcu.service.ClientQuotaService;
import org.springframework.web.bind.annotation.*;

/**
 * @author: xuxd
 * @date: 2023/1/9 21:50
 **/
@RestController
@RequestMapping("/client/quota")
public class ClientQuotaController {

    private final ClientQuotaService clientQuotaService;

    public ClientQuotaController(ClientQuotaService clientQuotaService) {
        this.clientQuotaService = clientQuotaService;
    }

    @Permission({"quota:user", "quota:client", "quota:user-client"})
    @PostMapping("/list")
    public Object getClientQuotaConfigs(@RequestBody QueryClientQuotaDTO request) {
        return clientQuotaService.getClientQuotaConfigs(request.getTypes(), request.getNames());
    }

    @ControllerLog("增加限流配额")
    @Permission({"quota:user:add", "quota:client:add", "quota:user-client:add", "quota:edit"})
    @PostMapping
    public Object alterClientQuotaConfigs(@RequestBody AlterClientQuotaDTO request) {
        if (!validDimensions(request)) {
            return ResponseData.create().failed("types length and names length is invalid.");
        }
        return clientQuotaService.alterClientQuotaConfigs(request);
    }

    @ControllerLog("删除限流配额")
    @Permission("quota:del")
    @DeleteMapping
    public Object deleteClientQuotaConfigs(@RequestBody AlterClientQuotaDTO request) {
        if (!validDimensions(request)) {
            return ResponseData.create().failed("types length and names length is invalid.");
        }
        return clientQuotaService.deleteClientQuotaConfigs(request);
    }

    private boolean validDimensions(AlterClientQuotaDTO request) {
        var types = request.getTypes();
        var names = request.getNames();
        return types != null && !types.isEmpty()
                && (types.size() == 2 || names != null && types.size() == names.size());
    }
}
