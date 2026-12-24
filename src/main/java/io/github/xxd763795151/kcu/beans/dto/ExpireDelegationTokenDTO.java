package io.github.xxd763795151.kcu.beans.dto;

public record ExpireDelegationTokenDTO(String connectionId, String tokenId, String owner, Long issueTimestamp,
                                       Long expiryTimestamp, Long maxTimestamp, String mode, String expiryTimePeriodMs,
                                       String confirmation) implements DelegationTokenTarget {
}
