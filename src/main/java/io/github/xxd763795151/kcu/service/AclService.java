package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.beans.AclEntry;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.beans.dto.CreateDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.ExpireDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.RenewDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.vo.CreatedDelegationTokenVO;
import io.github.xxd763795151.kcu.beans.vo.DelegationTokenVO;
import java.util.List;
import java.util.Set;

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-08-28 11:44:06
 **/
public interface AclService {

    ResponseData<List<DelegationTokenVO>> getDelegationTokens();

    ResponseData<CreatedDelegationTokenVO> createDelegationToken(CreateDelegationTokenDTO request);

    ResponseData<Long> renewDelegationToken(RenewDelegationTokenDTO request);

    ResponseData<Long> expireDelegationToken(ExpireDelegationTokenDTO request);

    ResponseData<Set<String>> getUserList();

    ResponseData addOrUpdateUser(String name, String pass);

    ResponseData deleteUser(String name);

    ResponseData deleteUserAndAuth(String name);

    ResponseData getAclDetailList(AclEntry entry);

    ResponseData getAclList(AclEntry entry);

    ResponseData deleteAcl(AclEntry entry);

    ResponseData validateHost(String host);

    ResponseData addAcl(AclEntry entry);

    ResponseData addProducerAcl(AclEntry entry);

    ResponseData addConsumerAcl(AclEntry topic, AclEntry group);

    ResponseData deleteProducerAcl(AclEntry entry);

    ResponseData deleteConsumerAcl(AclEntry topic, AclEntry group);

    ResponseData deleteUserAcl(AclEntry entry);

    ResponseData getOperationList();

    ResponseData getUserDetail(String username);

    ResponseData clearAcl(AclEntry entry);

    ResponseData getSaslScramUserList(AclEntry entry);
}
