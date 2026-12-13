package com.xuxd.kafka.console.beans.dto;

import java.util.List;

public record CreateDelegationTokenDTO(String connectionId, String owner, List<String> renewers, String maxLifetimeMs) {
}
