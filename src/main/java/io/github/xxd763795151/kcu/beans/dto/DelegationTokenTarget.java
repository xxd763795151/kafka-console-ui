package io.github.xxd763795151.kcu.beans.dto;

/** 用户确认时看到的集群及令牌快照。 */
public interface DelegationTokenTarget {
    String connectionId();
    String tokenId();
    String owner();
    Long issueTimestamp();
    Long expiryTimestamp();
    Long maxTimestamp();
}
