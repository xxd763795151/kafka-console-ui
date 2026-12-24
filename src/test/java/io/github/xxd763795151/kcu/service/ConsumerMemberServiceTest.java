package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.ConsumerMemberService.Identity;
import io.github.xxd763795151.kcu.service.ConsumerMemberService.Removal;
import io.github.xxd763795151.kcu.service.impl.ConsumerMemberServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.UnknownMemberIdException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConsumerMemberServiceTest {
    private static final String GROUP = "orders";
    private static final Identity STATIC = new Identity("member-1", "instance-1", "client", "/host", 5);
    private static final Identity DYNAMIC = new Identity("member-2", null, "client", "/host", null);
    private final Admin admin = mock(Admin.class);
    private final ConsumerMemberService service = new ConsumerMemberServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(31L);
        context.setRequestTimeoutMs(2100);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void singleStaticMemberUsesOnlyItsInstanceId() {
        describe(GroupType.CONSUMER, STATIC, DYNAMIC);
        var result = mock(RemoveMembersFromConsumerGroupResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.removeMembersFromConsumerGroup(eq(GROUP), argThat(o -> !o.removeAll()
                && o.members().equals(Set.of(new MemberToRemove("instance-1"))) && o.timeoutMs() == 2100)))
                .thenReturn(result);
        service.remove(single(STATIC));
        verify(result).all();
    }

    @Test void explicitAllWithSameMembersInDifferentOrderIncludesDynamicMembers() {
        describe(GroupType.CLASSIC, DYNAMIC, STATIC);
        var result = mock(RemoveMembersFromConsumerGroupResult.class);
        when(result.all()).thenReturn(KafkaFuture.completedFuture(null));
        when(admin.removeMembersFromConsumerGroup(eq(GROUP), argThat(o -> o.removeAll() && o.timeoutMs() == 2100)))
                .thenReturn(result);
        service.remove(new Removal("31", GROUP, "Classic", "ALL", List.of(STATIC, DYNAMIC), GROUP));
        verify(result).all();
    }

    @Test void invalidRequestsNeverBecomeAllMemberRemoval() {
        for (var request : List.of(single(DYNAMIC),
                new Removal("31", GROUP, "Consumer", null, List.of(STATIC), "instance-1"),
                new Removal("31", GROUP, "Consumer", "STATIC", List.of(STATIC, DYNAMIC), "instance-1"),
                new Removal("31", GROUP, "Consumer", "STATIC", List.of(STATIC), "member-1"),
                new Removal("31", GROUP, "Consumer", "ALL", List.of(), GROUP),
                new Removal("31", GROUP, "Consumer", "ALL", List.of(STATIC, STATIC), GROUP),
                new Removal("31", GROUP, "Consumer", "ALL", List.of(STATIC), "wrong"),
                new Removal("31", GROUP, "Share", "ALL", List.of(DYNAMIC), GROUP),
                new Removal("31", GROUP, "Streams", "ALL", List.of(DYNAMIC), GROUP),
                new Removal("32", GROUP, "Consumer", "ALL", List.of(DYNAMIC), GROUP))) {
            assertThrows(IllegalArgumentException.class, () -> service.remove(request));
        }
        verifyNoInteractions(admin);
    }

    @Test void changedGroupTypeOrMembershipBlocksAll() {
        describe(GroupType.CONSUMER, STATIC, DYNAMIC);
        for (var request : List.of(
                new Removal("31", GROUP, "Classic", "ALL", List.of(STATIC, DYNAMIC), GROUP),
                new Removal("31", GROUP, "Consumer", "ALL", List.of(STATIC), GROUP))) {
            assertThrows(IllegalArgumentException.class, () -> service.remove(request));
        }
        verify(admin, never()).removeMembersFromConsumerGroup(anyString(), any());
    }

    @Test void changedEpochOrReplacementWithSameInstanceIdBlocksSingleRemoval() {
        describe(GroupType.CONSUMER, STATIC);
        for (var stale : List.of(new Identity("member-1", "instance-1", "client", "/host", 4),
                new Identity("previous", "instance-1", "client", "/host", 5))) {
            assertThrows(IllegalArgumentException.class, () -> service.remove(single(stale)));
        }
        verify(admin, never()).removeMembersFromConsumerGroup(anyString(), any());
    }

    @Test void memberLeavingAfterCheckDoesNotReportSuccess() {
        describe(GroupType.CONSUMER, STATIC);
        var result = mock(RemoveMembersFromConsumerGroupResult.class);
        var failed = new KafkaFutureImpl<Void>();
        failed.completeExceptionally(new UnknownMemberIdException("left"));
        when(result.all()).thenReturn(failed);
        when(admin.removeMembersFromConsumerGroup(eq(GROUP), any())).thenReturn(result);
        assertThrows(UnknownMemberIdException.class, () -> service.remove(single(STATIC)));
    }

    private Removal single(Identity member) {
        return new Removal("31", GROUP, "Consumer", "STATIC", List.of(member), member.instanceId());
    }

    private void describe(GroupType type, Identity... members) {
        var descriptions = List.of(members).stream().map(m -> new MemberDescription(m.memberId(),
                Optional.ofNullable(m.instanceId()), Optional.empty(), m.clientId(), m.host(), null,
                Optional.empty(), Optional.ofNullable(m.epoch()), Optional.empty())).toList();
        var group = new ConsumerGroupDescription(GROUP, false, descriptions, "range", type, GroupState.STABLE,
                null, Set.of(), Optional.empty(), Optional.empty());
        var result = mock(DescribeConsumerGroupsResult.class);
        when(admin.describeConsumerGroups(eq(List.of(GROUP)), argThat(o -> o.timeoutMs() == 2100))).thenReturn(result);
        when(result.describedGroups()).thenReturn(Map.of(GROUP, KafkaFuture.completedFuture(group)));
    }
}
