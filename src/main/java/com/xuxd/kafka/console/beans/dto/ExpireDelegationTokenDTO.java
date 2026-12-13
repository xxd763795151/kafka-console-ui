package com.xuxd.kafka.console.beans.dto;

public record ExpireDelegationTokenDTO(String connectionId, String tokenId, String owner, Long issueTimestamp,
                                       Long expiryTimestamp, Long maxTimestamp, String mode, String expiryTimePeriodMs,
                                       String confirmation) implements DelegationTokenTarget {
}
