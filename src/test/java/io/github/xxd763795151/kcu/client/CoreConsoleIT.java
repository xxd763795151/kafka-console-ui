package io.github.xxd763795151.kcu.client;

import io.github.xxd763795151.kcu.beans.AclEntry;
import io.github.xxd763795151.kcu.beans.KafkaOperationResult;
import io.github.xxd763795151.kcu.beans.dto.ExpireDelegationTokenDTO;
import io.github.xxd763795151.kcu.beans.dto.RenewDelegationTokenDTO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.acl.AclOperation;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.security.token.delegation.TokenInformation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import static org.junit.jupiter.api.Assertions.*;

/** 只在隔离集群显式运行。Topic 必须是未使用的新名称，ACL 和消费组使用随机主体。 */
@EnabledIfEnvironmentVariable(named = "KCU_A3_TOPIC", matches = "kcu-140a3-.+")
class CoreConsoleIT {
    private final KafkaConfig config = new KafkaConfig();
    private final String topic = System.getenv("KCU_A3_TOPIC");
    private final String name = "kcu-a3-" + UUID.randomUUID();

    @AfterEach void clearContext() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    private void connect(boolean sasl) throws Exception {
        var context = new ContextConfig();
        context.setClusterInfoId(sasl ? 32L : 31L);
        context.setBootstrapServer(System.getenv(sasl ? "KCU_SASL_BOOTSTRAP" : "KCU_PLAIN_BOOTSTRAP"));
        context.setRequestTimeoutMs(15000);
        if (sasl) {
            try (var reader = Files.newBufferedReader(Path.of(System.getenv("KCU_SASL_CONFIG")))) {
                context.getProperties().load(reader);
            }
        }
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KCU_PLAIN_BOOTSTRAP", matches = ".+")
    void topicExpansionPreservesCommittedOffsetsAndReplicaSettings() throws Exception {
        connect(false);
        var topics = new TopicConsole(config);
        var operations = new OperationConsole(config, topics);
        var groups = new ConsumerConsole(config);
        var first = new TopicPartition(topic, 0);
        var second = new TopicPartition(topic, 1);
        try (var admin = Admin.create(KafkaConsole.getProps())) {
            check(topics.createTopic(new NewTopic(topic, 1, (short) 1)));
            check(new MessageConsole(config).send(topic, 0, "k", "v", 2, new String[0], new String[0], true));
            assertTrue(topics.getTopicNameList(false).contains(topic));
            assertEquals(2L, topics.getTopicOffset(topic, List.of(first)).end().get(first));
            var types = List.of(GroupType.CLASSIC, GroupType.CONSUMER);
            try {
                for (var type : types) {
                    String id = name + type.name();
                    check(groups.addSubscription(id, topic, type));
                    awaitEmpty(groups, id, type);
                    check(groups.resetPartitionToTargetOffset(id, first, 1));
                }
                check(topics.createPartitions(Map.of(topic, NewPartitions.increaseTo(2))));
                assertEquals(Set.of(first, second), operations.getTopicPartitions(topic));
                var plan = topics.currentReplicaAssignment(topic);
                int broker = plan.getPartitions().get(0).getReplicas().get(0);
                assertEquals(Map.of(first, List.of(broker), second, List.of(broker)),
                        operations.proposedAssignments(topic, List.of(broker)));
                assertTrue(operations.currentReassignments().keySet().stream().noneMatch(tp -> tp.topic().equals(topic)));
                check(topics.configThrottle(topic, List.of(1)));
                var resource = new ConfigResource(ConfigResource.Type.TOPIC, topic);
                var settings = admin.describeConfigs(List.of(resource)).values().get(resource).get(10, TimeUnit.SECONDS);
                for (String key : List.of("leader.replication.throttled.replicas", "follower.replication.throttled.replicas")) {
                    assertEquals("1:" + broker, settings.get(key).value());
                }
                check(topics.clearThrottle(topic));
                for (var type : types) {
                    String id = name + type.name();
                    check(groups.addSubscription(id, topic, type));
                    assertFalse(groups.addSubscription(id, topic, type).success());
                    var offsets = admin.listConsumerGroupOffsets(id).partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
                    assertEquals(1L, offsets.get(first).offset());
                    assertEquals(0L, offsets.get(second).offset());
                    assertEquals(1, groups.getConsumerDetail(id).stream().mapToLong(ConsumerConsole.TopicPartitionConsumeInfo::lag).sum());
                    check(groups.resetOffsetToEndpoint(id, topic, OffsetSpec.latest()));
                    assertEquals(2L, admin.listConsumerGroupOffsets(id).partitionsToOffsetAndMetadata()
                            .get(10, TimeUnit.SECONDS).get(first).offset());
                }
            } finally {
                var ids = types.stream().map(t -> name + t.name()).toList();
                var existing = groups.getConsumerGroupIdList(null);
                var created = ids.stream().filter(existing::contains).toList();
                if (!created.isEmpty()) {
                    check(groups.deleteConsumerGroups(created));
                }
            }
        }
    }

    private static void awaitEmpty(ConsumerConsole groups, String id, GroupType type) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < deadline) {
            var group = groups.getConsumerGroupList(Set.of(id)).iterator().next();
            assertEquals(type, group.type());
            if (group.groupState() == GroupState.EMPTY) {
                return;
            }
            Thread.sleep(100);
        }
        fail("Temporary member did not leave the group");
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
    void producerAclRoundTrip() throws Exception {
        connect(true);
        var acls = new KafkaAclConsole(config);
        var entry = new AclEntry();
        entry.setResourceType("TOPIC");
        entry.setName(topic);
        entry.setPrincipal(name);
        entry.setHost("*");
        try {
            acls.addProducerAcl(entry);
            var bindings = acls.getAclList(entry);
            assertEquals(3, bindings.size());
            assertEquals(Set.of(AclOperation.CREATE, AclOperation.DESCRIBE, AclOperation.WRITE),
                    Set.copyOf(bindings.stream().map(b -> b.entry().operation()).toList()));
        } finally {
            assertTrue(acls.deleteProducerAcl(entry));
        }
        assertTrue(acls.getAclList(entry).isEmpty());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "KCU_A3_TOKEN", matches = "true")
    @EnabledIfEnvironmentVariable(named = "KCU_SASL_BOOTSTRAP", matches = ".+")
    @EnabledIfEnvironmentVariable(named = "KCU_SASL_CONFIG", matches = ".+")
    void shortLivedTokenIsVerifiedBeforeRenewalAndExpiration() throws Exception {
        connect(true);
        var acls = new KafkaAclConsole(config);
        var info = acls.createDelegationToken(new CreateDelegationTokenOptions().maxLifetimeMs(120000)).tokenInfo();
        String id = info.tokenId();
        var current = awaitToken(acls, id, info.expiryTimestamp());
        try {
            var target = new RenewDelegationTokenDTO("32", id, info.owner().toString(), info.issueTimestamp(),
                    info.expiryTimestamp(), info.maxTimestamp(), "60000");
            var renewed = acls.renewDelegationToken(info.owner(), target, new RenewDelegationTokenOptions().renewTimePeriodMs(60000));
            current = awaitToken(acls, id, renewed.orElseThrow());
            assertTrue(acls.renewDelegationToken(info.owner(), target, new RenewDelegationTokenOptions()).isEmpty());
        } finally {
            var target = new ExpireDelegationTokenDTO("32", id, current.owner().toString(), current.issueTimestamp(),
                    current.expiryTimestamp(), current.maxTimestamp(), "IMMEDIATE", "", id);
            assertTrue(acls.expireDelegationToken(current.owner(), target,
                    new ExpireDelegationTokenOptions().expiryTimePeriodMs(-1)).isPresent());
        }
        awaitToken(acls, id, null);
    }

    // Controller 已确认写入时 Broker 可能还未应用该条元数据。只重试列表回读，不重发写请求。
    private static TokenInformation awaitToken(KafkaAclConsole acls, String id, Long expectedExpiry) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            var token = acls.describeDelegationTokens().stream().filter(t -> t.tokenId().equals(id)).findFirst();
            if (expectedExpiry == null && token.isEmpty()) {
                return null;
            }
            if (token.isPresent() && expectedExpiry != null && token.get().expiryTimestamp() == expectedExpiry) {
                return token.get();
            }
            Thread.sleep(100);
        }
        return fail("Token metadata did not converge");
    }

    private static void check(KafkaOperationResult result) {
        assertTrue(result.success(), result.message());
    }
}
