package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.client.ClientCacheKey;

import java.util.Set;

/** 与 Admin 相同的连接快照，加上本次请求的配置版本和授权范围。 */
record ConsumerQueryScope(ClientCacheKey connection, String version, String username,
                          Set<Long> roles, Set<Long> grants) {
    static ConsumerQueryScope current(Set<Long> grants) {
        var user = CredentialsContext.get();
        return new ConsumerQueryScope(ClientCacheKey.current(),
                ContextConfigHolder.CONTEXT_CONFIG.get().getConnectionVersion(),
                user == null ? null : user.getUsername(),
                user == null || user.getRoleIdList() == null ? Set.of() : Set.copyOf(user.getRoleIdList()),
                Set.copyOf(grants));
    }
}
