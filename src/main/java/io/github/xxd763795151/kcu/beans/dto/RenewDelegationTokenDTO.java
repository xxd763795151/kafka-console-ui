package io.github.xxd763795151.kcu.beans.dto;

public record RenewDelegationTokenDTO(String connectionId, String tokenId, String owner, Long issueTimestamp,
                                      Long expiryTimestamp, Long maxTimestamp, String renewTimePeriodMs)
        implements DelegationTokenTarget {
}
