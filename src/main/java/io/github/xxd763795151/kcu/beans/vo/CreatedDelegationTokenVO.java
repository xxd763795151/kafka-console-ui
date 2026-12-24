package io.github.xxd763795151.kcu.beans.vo;

import org.apache.kafka.common.security.token.delegation.DelegationToken;

/** 仅供申请成功的单次响应使用。列表和日志均不包含密钥。 */
public record CreatedDelegationTokenVO(DelegationTokenVO token, String hmac) {
    public static CreatedDelegationTokenVO from(DelegationToken result) {
        return new CreatedDelegationTokenVO(DelegationTokenVO.from(result.tokenInfo()), result.hmacAsBase64String());
    }

    @Override
    public String toString() {
        return "CreatedDelegationTokenVO[tokenId=" + token.tokenId() + "]";
    }
}
