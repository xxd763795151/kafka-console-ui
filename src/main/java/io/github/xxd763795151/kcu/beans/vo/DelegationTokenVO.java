package io.github.xxd763795151.kcu.beans.vo;

import org.apache.kafka.common.security.token.delegation.TokenInformation;

import java.util.List;

public record DelegationTokenVO(String tokenId, String owner, String requester, List<String> renewers,
                                long issueTimestamp, long expiryTimestamp, long maxTimestamp) {
    public static DelegationTokenVO from(TokenInformation info) {
        // 旧版响应没有请求人字段，客户端可能用空的主体类型和名称填充。
        var requester = info.tokenRequester();
        return new DelegationTokenVO(info.tokenId(), info.ownerAsString(),
                requester == null || requester.getPrincipalType().isEmpty() ? null : requester.toString(),
                List.copyOf(info.renewersAsString()), info.issueTimestamp(), info.expiryTimestamp(), info.maxTimestamp());
    }
}
