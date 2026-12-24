package io.github.xxd763795151.kcu.controller;

import io.github.xxd763795151.kcu.aspect.annotation.ControllerLog;
import io.github.xxd763795151.kcu.aspect.annotation.Permission;
import io.github.xxd763795151.kcu.beans.AclEntry;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.AddAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.ConsumerAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.CreateDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.DeleteAclDTO;
import io.github.xxd763795151.kcu.beans.dto.ExpireDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.ProducerAuthDTO;
import io.github.xxd763795151.kcu.beans.dto.QueryAclDTO;
import io.github.xxd763795151.kcu.beans.dto.RenewDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.vo.CreatedDelegationTokenVO;
import io.github.xxd763795151.kcu.beans.vo.DelegationTokenVO;
import io.github.xxd763795151.kcu.service.AclService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:47:48
 **/
@RestController
@RequestMapping("/acl")
public class AclAuthController {

    @Autowired
    private AclService aclService;

    @Permission("acl:delegation-token")
    @GetMapping("/delegation-tokens")
    public ResponseEntity<ResponseData<List<DelegationTokenVO>>> getDelegationTokens() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(aclService.getDelegationTokens());
    }

    // 响应含一次性展示的 HMAC，禁止记录响应内容。
    @Permission("acl:delegation-token:create")
    @PostMapping("/delegation-tokens")
    public ResponseEntity<ResponseData<CreatedDelegationTokenVO>> createDelegationToken(
            @RequestBody CreateDelegationTokenDTO request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(aclService.createDelegationToken(request));
    }

    @Permission("acl:delegation-token:renew")
    @PostMapping("/delegation-tokens/renew")
    public ResponseEntity<ResponseData<Long>> renewDelegationToken(@RequestBody RenewDelegationTokenDTO request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(aclService.renewDelegationToken(request));
    }

    @Permission("acl:delegation-token:expire")
    @PostMapping("/delegation-tokens/expire")
    public ResponseEntity<ResponseData<Long>> expireDelegationToken(@RequestBody ExpireDelegationTokenDTO request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(aclService.expireDelegationToken(request));
    }

    @Permission({"acl:authority:detail", "acl:sasl-scram:detail"})
    @PostMapping("/detail")
    public Object getAclDetailList(@RequestBody QueryAclDTO param) {
        return aclService.getAclDetailList(param.toEntry());
    }

    @GetMapping("/operation/list")
    public Object getAclOperationList() {
        return aclService.getOperationList();
    }

    @Permission("acl:authority")
    @PostMapping("/list")
    public Object getAclList(@RequestBody QueryAclDTO param) {
        return aclService.getAclList(param.toEntry());
    }

    public record HostRequest(String host) {}

    @Permission({"acl:authority:add-principal", "acl:authority:add", "acl:sasl-scram:add-auth"})
    @PostMapping("/validate-host")
    public Object validateHost(@RequestBody HostRequest request) {
        return aclService.validateHost(request.host());
    }

    @ControllerLog("增加Acl")
    @Permission({"acl:authority:add-principal", "acl:authority:add", "acl:sasl-scram:add-auth"})
    @PostMapping
    public Object addAcl(@RequestBody AddAuthDTO param) {
        return aclService.addAcl(param.toAclEntry());
    }

    /**
     * add producer acl.
     *
     * @param param entry.topic && entry.username must.
     * @return
     */
    @ControllerLog("增加ProducerAcl")
    @Permission({"acl:authority:producer", "acl:sasl-scram:producer"})
    @PostMapping("/producer")
    public Object addProducerAcl(@RequestBody ProducerAuthDTO param) {

        return aclService.addProducerAcl(param.toEntry());
    }

    /**
     * add consumer acl.
     *
     * @param param entry.topic && entry.groupId entry.username must.
     * @return
     */
    @ControllerLog("增加ConsumerAcl")
    @Permission({"acl:authority:consumer", "acl:sasl-scram:consumer"})
    @PostMapping("/consumer")
    public Object addConsumerAcl(@RequestBody ConsumerAuthDTO param) {

        return aclService.addConsumerAcl(param.toTopicEntry(), param.toGroupEntry());
    }

    /**
     * delete acl .
     *
     * @param entry entry
     * @return
     */
    @ControllerLog("删除Acl")
    @Permission({"acl:authority:clean", "acl:sasl-scram:pure"})
    @DeleteMapping
    public Object deleteAclByUser(@RequestBody AclEntry entry) {
        return aclService.deleteAcl(entry);
    }

    /**
     * delete user acl .
     *
     * @param param entry.username
     * @return
     */
    @ControllerLog("删除Acl")
    @Permission({"acl:authority:clean", "acl:sasl-scram:pure"})
    @DeleteMapping("/user")
    public Object deleteAclByUser(@RequestBody DeleteAclDTO param) {
        return aclService.deleteUserAcl(param.toUserEntry());
    }

    /**
     * delete producer acl.
     *
     * @param param entry.topic && entry.username must.
     * @return
     */
    @ControllerLog("删除ProducerAcl")
    @Permission({"acl:authority:clean", "acl:sasl-scram:pure"})
    @DeleteMapping("/producer")
    public Object deleteProducerAcl(@RequestBody ProducerAuthDTO param) {

        return aclService.deleteProducerAcl(param.toEntry());
    }

    /**
     * delete consumer acl.
     *
     * @param param entry.topic && entry.groupId entry.username must.
     * @return
     */
    @ControllerLog("删除ConsumerAcl")
    @Permission({"acl:authority:clean", "acl:sasl-scram:pure"})
    @DeleteMapping("/consumer")
    public Object deleteConsumerAcl(@RequestBody ConsumerAuthDTO param) {

        return aclService.deleteConsumerAcl(param.toTopicEntry(), param.toGroupEntry());
    }

    /**
     * clear principal acls.
     *
     * @param param acl principal.
     * @return true or false.
     */
    @ControllerLog("清除Acl")
    @Permission({"acl:authority:clean", "acl:sasl-scram:pure"})
    @DeleteMapping("/clear")
    public Object clearAcl(@RequestBody DeleteAclDTO param) {
        return aclService.clearAcl(param.toUserEntry());
    }
}
