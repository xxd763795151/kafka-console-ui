package io.github.xxd763795151.kcu.beans.dto;

import java.util.List;

public record CreateDelegationTokenDTO(String connectionId, String owner, List<String> renewers, String maxLifetimeMs) {
}
