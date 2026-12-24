package io.github.xxd763795151.kcu.service;

import java.util.List;

public interface ConsumerMemberService {
    record Identity(String memberId, String instanceId, String clientId, String host, Integer epoch) {}

    record Removal(String connectionId, String groupId, String type, String scope,
                   List<Identity> members, String confirmation) {}

    void remove(Removal request);
}
