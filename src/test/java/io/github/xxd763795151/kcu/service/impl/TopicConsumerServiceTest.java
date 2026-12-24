package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.ResponseData;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.MessageConsumerService;
import io.github.xxd763795151.kcu.service.TopicConsumerService.Detail;
import io.github.xxd763795151.kcu.service.TopicConsumerService.GroupDetail;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.GroupType;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.GroupIdNotFoundException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TopicConsumerServiceTest {
    private static final String TOPIC = "orders";
    private final Admin admin = mock(Admin.class);
    private final ClusterRoleRelationService roles = mock(ClusterRoleRelationService.class);
    private final KafkaConfig config = new KafkaConfig();
    private final ContextConfig context = new ContextConfig();
    private final AtomicLong now = new AtomicLong();
    private final Ticker ticker = new Ticker() {
        @Override
        public long read() {
            return now.get();
        }
    };
    private final ConsumerQuerySlots sharedSlots = new ConsumerQuerySlots();
    private final TopicConsumerServiceImpl service = new TopicConsumerServiceImpl(config, roles, sharedSlots, ticker) {
        @Override
        public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach
    void setup() {
        context.setClusterInfoId(1L);
        context.setBootstrapServer("broker:9092");
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach
    void clear() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
        CredentialsContext.remove();
    }

    private void describePartitions(int... partitions) {
        var described = mock(DescribeTopicsResult.class);
        var info = Arrays.stream(partitions)
                .mapToObj(p -> new TopicPartitionInfo(p, null, List.of(), List.of()))
                .toList();
        var topic = new TopicDescription(TOPIC, false, info);
        when(described.topicNameValues()).thenReturn(Map.of(TOPIC, KafkaFuture.completedFuture(topic)));
        when(admin.describeTopics(eq(List.of(TOPIC)), any(DescribeTopicsOptions.class))).thenReturn(described);
    }

    private ListGroupsResult listedGroups(List<String> ids) {
        var listing = mock(ListGroupsResult.class);
        Collection<GroupListing> groups = ids.stream()
                .map(id -> new GroupListing(id, Optional.empty(), "consumer", Optional.empty()))
                .toList();
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(groups));
        when(admin.listGroups(any(ListGroupsOptions.class))).thenReturn(listing);
        return listing;
    }

    private void stubOffsets(Map<String, Map<TopicPartition, OffsetAndMetadata>> commitsByGroup,
                             Map<String, Throwable> errorsByGroup) {
        when(admin.listConsumerGroupOffsets(anyMap(), any(ListConsumerGroupOffsetsOptions.class))).thenAnswer(call -> {
            Map<String, ListConsumerGroupOffsetsSpec> specs = call.getArgument(0);
            int totalEntries = specs.values().stream().mapToInt(s -> s.topicPartitions().size()).sum();
            assertTrue(specs.size() <= ConsumerBatchQueries.GROUP_BATCH_SIZE);
            assertTrue(totalEntries <= ConsumerBatchQueries.MAX_GROUP_PARTITIONS_PER_BATCH);
            specs.values().forEach(s -> {
                assertTrue(s.topicPartitions().size() <= ConsumerBatchQueries.PARTITIONS_PER_BATCH);
                s.topicPartitions().forEach(tp -> assertEquals(TOPIC, tp.topic()));
            });
            var result = mock(ListConsumerGroupOffsetsResult.class);
            for (var entry : specs.entrySet()) {
                String groupId = entry.getKey();
                if (errorsByGroup.containsKey(groupId)) {
                    var failed = new KafkaFutureImpl<Map<TopicPartition, OffsetAndMetadata>>();
                    failed.completeExceptionally(errorsByGroup.get(groupId));
                    when(result.partitionsToOffsetAndMetadata(groupId)).thenReturn(failed);
                } else {
                    var source = commitsByGroup.getOrDefault(groupId, Map.of());
                    var map = new HashMap<TopicPartition, OffsetAndMetadata>();
                    for (var tp : entry.getValue().topicPartitions()) {
                        map.put(tp, source.get(tp));
                    }
                    when(result.partitionsToOffsetAndMetadata(groupId)).thenReturn(KafkaFuture.completedFuture(map));
                }
            }
            return result;
        });
    }

    private void stubProgress(String... groups) {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        var commits = new HashMap<String, Map<TopicPartition, OffsetAndMetadata>>();
        for (String group : groups) {
            commits.put(group, Map.of(p0, new OffsetAndMetadata(0)));
        }
        stubOffsets(commits, Map.of());
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 10L), Map.of());
    }

    private Detail detail(boolean refresh) {
        var response = service.getTopicConsumerDetail(TOPIC, refresh);
        assertEquals(0, response.getCode(), response.getMsg());
        return response.getData();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void onlyCompleteEmptyScansAreCachedBrieflyAndExpiryFindsNewCommits(boolean noVisibleGroups) {
        describePartitions(0);
        listedGroups(noVisibleGroups ? List.of() : List.of("unrelated"));
        stubOffsets(Map.of(), Map.of());
        var empty = detail(false);
        assertFalse(empty.fromCache());
        assertNull(empty.warning());
        assertTrue(empty.groups().isEmpty());

        now.addAndGet(TimeUnit.SECONDS.toNanos(TopicSubscriptionCache.EMPTY_TTL_SECONDS - 1));
        listedGroups(List.of("new"));
        stubProgress("new");
        assertEquals(Set.of(), service.getSubscribedGroups(TOPIC).getData());
        var cached = detail(false);
        assertTrue(cached.fromCache());
        assertEquals(1, cached.totalPartitions());
        assertTrue(cached.groups().isEmpty());
        verify(admin).listGroups(any());
        verify(admin, times(noVisibleGroups ? 0 : 1)).listConsumerGroupOffsets(anyMap(), any());

        now.addAndGet(TimeUnit.SECONDS.toNanos(1));
        var after = detail(false);
        assertFalse(after.fromCache());
        assertEquals("new", after.groups().get(0).groupId());
        verify(admin, times(2)).listGroups(any());
    }

    @Test
    void refreshBypassesEmptyCacheAndCandidateRefreshNeverExtendsScanLifetime() {
        stubProgress("first", "second");
        listedGroups(List.of());
        assertEquals(Set.of(), service.getSubscribedGroups(TOPIC).getData());
        listedGroups(List.of("first"));
        assertEquals(1, detail(true).matchedGroups());
        listedGroups(List.of("first", "second"));
        now.addAndGet(TimeUnit.SECONDS.toNanos(TopicSubscriptionCache.TTL_SECONDS - 1));
        assertEquals(1, detail(false).matchedGroups());
        now.addAndGet(TimeUnit.SECONDS.toNanos(1));
        assertEquals(2, detail(false).matchedGroups());
        verify(admin, times(3)).listGroups(any());
    }

    @Test
    void idsOnlyChecksUserRoleSetAndConnectionWithoutFetchingMemberOrEndOffsets() {
        stubProgress("a", "b", "c", "d", "e");
        var user = new Credentials();
        user.setUsername("reader");
        user.setRoleIdList(List.of(1L, 2L));
        CredentialsContext.set(user);
        listedGroups(List.of("a"));
        assertEquals(Set.of("a"), service.getSubscribedGroups(TOPIC).getData());
        user.setRoleIdList(List.of(2L, 1L, 1L));
        assertEquals(Set.of("a"), service.getSubscribedGroups(TOPIC).getData());
        user.setRoleIdList(List.of(2L));
        listedGroups(List.of("b"));
        assertEquals(Set.of("b"), service.getSubscribedGroups(TOPIC).getData());
        user.setUsername("other");
        listedGroups(List.of("c"));
        assertEquals(Set.of("c"), service.getSubscribedGroups(TOPIC).getData());
        context.setClusterInfoId(2L);
        listedGroups(List.of("d"));
        assertEquals(Set.of("d"), service.getSubscribedGroups(TOPIC).getData());
        context.getProperties().setProperty("sasl.jaas.config", "changed");
        listedGroups(List.of("e"));
        assertEquals(Set.of("e"), service.getSubscribedGroups(TOPIC).getData());
        verify(admin, times(5)).listGroups(any());
        verify(roles, times(4)).requireClusterAccess(1L);
        verify(roles, times(2)).requireClusterAccess(2L);
        verify(admin, never()).describeConsumerGroups(anyCollection(), any());
        verify(admin, never()).listOffsets(anyMap(), any());
    }

    @Test
    void deniedEmptyAndFailedRefreshDoNotMaskNewGroupsOrLeaveOldCandidates() {
        describePartitions(0);
        listedGroups(List.of("denied"));
        stubOffsets(Map.of(), Map.of("denied", new GroupAuthorizationException("private")));
        var denied = detail(false);
        assertTrue(denied.groups().isEmpty());
        assertTrue(denied.warning().contains("拒绝授权"));
        assertFalse(denied.warning().contains("private"));
        assertNotEquals(0, service.getSubscribedGroups(TOPIC).getCode());
        stubProgress("g1", "g2");
        listedGroups(List.of("g1"));
        assertEquals(1, detail(false).matchedGroups());
        var failure = new KafkaFutureImpl<Collection<GroupListing>>();
        failure.completeExceptionally(new TimeoutException("private"));
        when(listedGroups(List.of()).all()).thenReturn(failure);
        assertTrue(service.getTopicConsumerDetail(TOPIC, true).getMsg().contains("超时"));
        listedGroups(List.of("g1", "g2"));
        var recovered = detail(false);
        assertFalse(recovered.fromCache());
        assertEquals(2, recovered.matchedGroups());
        verify(admin, times(5)).listGroups(any());
    }

    @Test
    void messagePreviewStillUsesAllVisibleGroupsWithTopicIdsAlreadyCached() {
        stubProgress("matched");
        listedGroups(List.of("matched", "other"));
        assertEquals(Set.of("matched"), service.getSubscribedGroups(TOPIC).getData());
        config.setConsumerConfirmThreshold(2);
        var messages = new MessageConsumerServiceImpl(config, roles, sharedSlots, ticker) {
            @Override public <T> T withAdminClient(Function<Admin, T> operation) {
                return operation.apply(admin);
            }
        };
        var preview = messages.query(new MessageConsumerService.Query(TOPIC, 0, 0L, null, true, null)).getData();
        assertEquals(2, preview.total());
        assertNotNull(preview.confirmationToken());
        verify(admin, times(2)).listGroups(any());
        verify(admin).listConsumerGroupOffsets(anyMap(), any());
    }

    private static Collection<GroupListing> groups(String id) {
        return List.of(new GroupListing(id, Optional.empty(), "consumer", Optional.empty()));
    }

    // 等到线程确实阻塞在 Kafka Future 或合并后的查询上，再让测试线程推进，不依赖固定睡眠。
    private <T> FutureTask<T> startBlocked(Callable<T> call, AtomicReference<Thread> worker) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get();
        var credentials = CredentialsContext.get();
        var task = new FutureTask<>(() -> {
            ContextConfigHolder.CONTEXT_CONFIG.set(connection);
            CredentialsContext.set(credentials);
            try {
                return call.call();
            } finally {
                ContextConfigHolder.CONTEXT_CONFIG.remove();
                CredentialsContext.remove();
            }
        });
        var thread = new Thread(task);
        worker.set(thread);
        thread.start();
        await().pollInterval(5, TimeUnit.MILLISECONDS).atMost(3, TimeUnit.SECONDS)
                .until(() -> task.isDone() || thread.getState() == Thread.State.TIMED_WAITING);
        assertFalse(task.isDone(), "请求应等待本轮扫描");
        return task;
    }

    private <T> FutureTask<T> startBlocked(Callable<T> call) {
        return startBlocked(call, new AtomicReference<>());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void concurrentColdRequestsReuseOneScanEvenWhenIdsOnlyStartsFirst(boolean idsFirst) throws Exception {
        stubProgress("a");
        var pending = new KafkaFutureImpl<Collection<GroupListing>>();
        when(listedGroups(List.of()).all()).thenReturn(pending);
        var held = sharedSlots.tryAcquire(1L);
        assertNotNull(held);
        try {
            var first = startBlocked(() -> idsFirst ? service.getSubscribedGroups(TOPIC).getData()
                    : detail(true).groups().get(0).groupId());
            var refresh = startBlocked(() -> detail(true));
            var regular = startBlocked(() -> detail(false));
            var ids = startBlocked(() -> service.getSubscribedGroups(TOPIC));
            pending.complete(groups("a"));
            assertEquals(idsFirst ? Set.of("a") : "a", first.get(3, TimeUnit.SECONDS));
            var result = refresh.get(3, TimeUnit.SECONDS);
            assertSame(result, regular.get(3, TimeUnit.SECONDS));
            assertEquals("a", result.groups().get(0).groupId());
            assertEquals(Set.of("a"), ids.get(3, TimeUnit.SECONDS).getData());
            verify(roles, times(4)).requireClusterAccess(1L);
            verify(admin).describeTopics(eq(List.of(TOPIC)), any());
            verify(admin).listGroups(any());
            verify(admin).listConsumerGroupOffsets(anyMap(), any());
            verify(admin).describeConsumerGroups(anyCollection(), any());
            verify(admin).listOffsets(anyMap(), any());
        } finally {
            pending.complete(groups("a"));
            held.release();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oldInFlightResultCannotEnterChangedConnectionOrRoleScope(boolean changeRole) throws Exception {
        stubProgress("old", "new");
        var old = new KafkaFutureImpl<Collection<GroupListing>>();
        when(listedGroups(List.of()).all()).thenReturn(old);
        var earlier = startBlocked(() -> detail(true));
        try {
            if (changeRole) {
                var user = new Credentials();
                user.setUsername("reader");
                user.setRoleIdList(List.of(7L));
                CredentialsContext.set(user);
            } else {
                var changed = new ContextConfig();
                changed.setClusterInfoId(1L);
                changed.setBootstrapServer("new:9092");
                ContextConfigHolder.CONTEXT_CONFIG.set(changed);
            }
            listedGroups(List.of("new"));
            assertEquals("new", detail(false).groups().get(0).groupId());
            old.complete(groups("old"));
            assertEquals("old", earlier.get(3, TimeUnit.SECONDS).groups().get(0).groupId());
            assertEquals(Set.of("new"), service.getSubscribedGroups(TOPIC).getData());
            verify(admin, times(2)).listGroups(any());
        } finally {
            old.complete(groups("old"));
        }
    }

    @Test
    void lateWarmRefreshCannotEraseACompletedFullRescan() throws Exception {
        stubProgress("old", "new");
        listedGroups(List.of("old"));
        assertEquals(1, detail(false).matchedGroups());
        var slow = new KafkaFutureImpl<Map<TopicPartition, OffsetAndMetadata>>();
        var result = mock(ListConsumerGroupOffsetsResult.class);
        when(result.partitionsToOffsetAndMetadata("old")).thenReturn(slow);
        doReturn(result).when(admin).listConsumerGroupOffsets(anyMap(), any());
        var warm = startBlocked(() -> detail(false));
        var joined = startBlocked(() -> detail(false));
        try {
            listedGroups(List.of("new"));
            stubProgress("new");
            assertEquals("new", detail(true).groups().get(0).groupId());
            slow.complete(Collections.singletonMap(new TopicPartition(TOPIC, 0), null));
            var earlier = warm.get(3, TimeUnit.SECONDS);
            assertTrue(earlier.fromCache());
            assertTrue(earlier.groups().isEmpty());
            assertSame(earlier, joined.get(3, TimeUnit.SECONDS));
            assertEquals(Set.of("new"), service.getSubscribedGroups(TOPIC).getData());
            verify(admin, times(2)).listGroups(any());
            verify(admin, times(3)).listConsumerGroupOffsets(anyMap(), any());
        } finally {
            slow.complete(Map.of());
        }
    }

    @Test
    void interruptingOneWaiterLeavesOtherCallersAndLeaderUnaffected() throws Exception {
        stubProgress("a");
        var pending = new KafkaFutureImpl<Collection<GroupListing>>();
        when(listedGroups(List.of()).all()).thenReturn(pending);
        var owner = startBlocked(() -> detail(true));
        var worker = new AtomicReference<Thread>();
        try {
            var waiter = startBlocked(() -> {
                var result = service.getTopicConsumerDetail(TOPIC, false);
                assertTrue(Thread.currentThread().isInterrupted());
                return result;
            }, worker);
            worker.get().interrupt();
            assertTrue(waiter.get(3, TimeUnit.SECONDS).getMsg().contains("中断"));
            var other = startBlocked(() -> detail(true));
            pending.complete(groups("a"));
            assertSame(owner.get(3, TimeUnit.SECONDS), other.get(3, TimeUnit.SECONDS));
            verify(admin).listGroups(any());
        } finally {
            pending.complete(groups("a"));
        }
    }

    @Test
    void failedSharedLookupReleasesAllWaitersAndAllowsRetry() throws Exception {
        stubProgress("a");
        var pending = new KafkaFutureImpl<Collection<GroupListing>>();
        when(listedGroups(List.of()).all()).thenReturn(pending);
        FutureTask<ResponseData<Detail>> owner = startBlocked(() -> service.getTopicConsumerDetail(TOPIC, true));
        var waiter = startBlocked(() -> service.getTopicConsumerDetail(TOPIC, false));
        pending.completeExceptionally(new GroupAuthorizationException("private"));
        assertTrue(owner.get(3, TimeUnit.SECONDS).getMsg().contains("拒绝授权"));
        assertEquals(owner.get().getMsg(), waiter.get(3, TimeUnit.SECONDS).getMsg());
        listedGroups(List.of("a"));
        assertFalse(detail(false).fromCache());
        verify(admin, times(2)).listGroups(any());
    }

    private static MemberDescription member(String memberId, String clientId, String host, Set<TopicPartition> tps) {
        return new MemberDescription(memberId, Optional.empty(), Optional.empty(), clientId, host,
                new MemberAssignment(tps), Optional.empty(), Optional.empty(), Optional.empty());
    }

    private static ConsumerGroupDescription groupDesc(String id, GroupState state, List<MemberDescription> members) {
        return new ConsumerGroupDescription(id, true, members, "", GroupType.CLASSIC, state,
                null, Set.of(), Optional.empty(), Optional.empty());
    }

    private void stubDescribeGroups(Map<String, ConsumerGroupDescription> descriptions, Map<String, Throwable> errors) {
        when(admin.describeConsumerGroups(anyCollection(), any(DescribeConsumerGroupsOptions.class))).thenAnswer(call -> {
            Collection<String> ids = call.getArgument(0);
            assertTrue(ids.size() <= ConsumerBatchQueries.GROUP_BATCH_SIZE);
            var futures = new LinkedHashMap<String, KafkaFuture<ConsumerGroupDescription>>();
            for (String id : ids) {
                if (errors.containsKey(id)) {
                    var failed = new KafkaFutureImpl<ConsumerGroupDescription>();
                    failed.completeExceptionally(errors.get(id));
                    futures.put(id, failed);
                } else {
                    var desc = descriptions.getOrDefault(id, groupDesc(id, GroupState.EMPTY, List.of()));
                    futures.put(id, KafkaFuture.completedFuture(desc));
                }
            }
            var result = mock(DescribeConsumerGroupsResult.class);
            when(result.describedGroups()).thenReturn(futures);
            return result;
        });
    }

    private void stubEndOffsets(Map<TopicPartition, Long> endOffsets, Map<TopicPartition, Throwable> errors) {
        when(admin.listOffsets(anyMap(), any(ListOffsetsOptions.class))).thenAnswer(call -> {
            Map<TopicPartition, OffsetSpec> req = call.getArgument(0);
            assertTrue(req.size() <= ConsumerBatchQueries.LIST_OFFSETS_BATCH_SIZE);
            req.keySet().forEach(tp -> assertEquals(TOPIC, tp.topic()));
            var result = mock(ListOffsetsResult.class);
            for (var tp : req.keySet()) {
                if (errors.containsKey(tp)) {
                    var failed = new KafkaFutureImpl<ListOffsetsResultInfo>();
                    failed.completeExceptionally(errors.get(tp));
                    when(result.partitionResult(tp)).thenReturn(failed);
                } else {
                    long offset = endOffsets.getOrDefault(tp, -1L);
                    when(result.partitionResult(tp))
                            .thenReturn(KafkaFuture.completedFuture(new ListOffsetsResultInfo(offset, 0L, Optional.empty())));
                }
            }
            return result;
        });
    }

    @Test
    void coldScan1000GroupsOnly3RelatedReusesOffsetsAndDeduplicatesEndOffsets() {
        describePartitions(0, 1, 2);
        var allIds = IntStream.range(0, 1000).mapToObj(i -> String.format("g%04d", i)).toList();
        listedGroups(allIds);
        var p0 = new TopicPartition(TOPIC, 0);
        var p1 = new TopicPartition(TOPIC, 1);
        var p2 = new TopicPartition(TOPIC, 2);
        var otherTopic = new TopicPartition("payments", 0);

        stubOffsets(Map.of(
                "g0007", Map.of(p0, new OffsetAndMetadata(10), p1, new OffsetAndMetadata(20)),
                "g0420", Map.of(p0, new OffsetAndMetadata(15), p2, new OffsetAndMetadata(0)),
                "g0999", Map.of(p1, new OffsetAndMetadata(25), otherTopic, new OffsetAndMetadata(99))
        ), Map.of());

        var memberA = member("m-a", "client-a", "/10.0.0.1", Set.of(p0, otherTopic));
        var memberB = member("m-b", "client-b", "/10.0.0.2", Set.of(p1));
        stubDescribeGroups(Map.of(
                "g0007", groupDesc("g0007", GroupState.STABLE, List.of(memberA)),
                "g0999", groupDesc("g0999", GroupState.STABLE, List.of(memberB))
        ), Map.of());
        stubEndOffsets(Map.of(p0, 30L, p1, 40L, p2, 5L), Map.of());

        var response = service.getTopicConsumerDetail(TOPIC, false);
        assertEquals(0, response.getCode(), response.getMsg());
        var detail = response.getData();
        assertFalse(detail.fromCache());
        assertEquals(1000, detail.visibleGroups());
        assertEquals(3, detail.matchedGroups());
        assertNull(detail.warning());
        assertTrue(detail.missingEndOffsetPartitions().isEmpty());
        assertEquals(List.of("g0007", "g0420", "g0999"), detail.groups().stream().map(GroupDetail::groupId).toList());

        var g0007 = detail.groups().get(0);
        assertTrue(g0007.lagComplete());
        assertEquals(40L, g0007.lag()); // (30-10) + (40-20)
        assertEquals("client-a", g0007.data().get(0).clientId());
        assertEquals("/10.0.0.1", g0007.data().get(0).host());
        assertEquals("", g0007.data().get(1).clientId());

        var g0420 = detail.groups().get(1);
        assertEquals(20L, g0420.lag()); // (30-15) + (5-0)
        var g0999 = detail.groups().get(2);
        assertEquals(1, g0999.data().size());
        assertEquals(15L, g0999.lag()); // 40-25
        assertEquals("client-b", g0999.data().get(0).clientId());

        verify(admin).describeTopics(eq(List.of(TOPIC)), any());
        verify(admin).listGroups(any());
        // 1,000 / 20 = 50 批；绝不二次读取已取到的 3 个相关组提交位点。
        verify(admin, times(50)).listConsumerGroupOffsets(anyMap(), any());
        verify(admin).describeConsumerGroups(argThat(ids -> Set.copyOf(ids).equals(Set.of("g0007", "g0420", "g0999"))), any());
        // 3 个组共用 p0/p1/p2，仅发 1 次去重后的 listOffsets，且不包含 payments。
        verify(admin).listOffsets(argThat(req -> req.keySet().equals(Set.of(p0, p1, p2))), any());
        verifyNoMoreInteractions(admin);
        verify(roles).requireClusterAccess(1L);
    }

    @Test
    void warmCacheSkipsListGroupsAndRefreshesCandidatesOnlyWhileRefreshFlagRescans() {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        listedGroups(List.of("g1", "g2", "g3"));
        var commits = new HashMap<String, Map<TopicPartition, OffsetAndMetadata>>();
        commits.put("g1", Map.of(p0, new OffsetAndMetadata(5)));
        stubOffsets(commits, Map.of());
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 10L), Map.of());

        var cold = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertFalse(cold.fromCache());
        assertEquals(1, cold.matchedGroups());
        assertEquals(5L, cold.groups().get(0).lag());

        // 消费进度更新，暖缓存仅刷新 g1，不再 listGroups。
        commits.put("g1", Map.of(p0, new OffsetAndMetadata(8)));
        commits.put("g2", Map.of(p0, new OffsetAndMetadata(1)));
        var warm = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertTrue(warm.fromCache());
        assertEquals(1, warm.visibleGroups());
        assertEquals(1, warm.matchedGroups());
        assertEquals(2L, warm.groups().get(0).lag());
        verify(admin, times(1)).listGroups(any());

        // 显式 refresh=true 重新枚举可见组，发现新增相关组 g2。
        var refreshed = service.getTopicConsumerDetail(TOPIC, true).getData();
        assertFalse(refreshed.fromCache());
        assertEquals(3, refreshed.visibleGroups());
        assertEquals(2, refreshed.matchedGroups());
        verify(admin, times(2)).listGroups(any());

        // 超过 TTL 后缓存过期，自动重新扫描。
        now.addAndGet(TimeUnit.SECONDS.toNanos(TopicSubscriptionCache.TTL_SECONDS + 1));
        var expired = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertFalse(expired.fromCache());
        verify(admin, times(3)).listGroups(any());
    }

    @Test
    void warmCacheHandlesDeletedCandidateGracefully() {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        listedGroups(List.of("g1"));
        stubOffsets(Map.of("g1", Map.of(p0, new OffsetAndMetadata(1))), Map.of());
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 5L), Map.of());

        assertEquals(1, service.getTopicConsumerDetail(TOPIC, false).getData().matchedGroups());

        stubOffsets(Map.of(), Map.of("g1", new GroupIdNotFoundException("gone")));
        var warm = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertTrue(warm.fromCache());
        assertTrue(warm.groups().isEmpty());
        assertNull(warm.warning());
    }

    @Test
    void manyPartitionsBatchesAcrossAllSlicesWithoutShortCircuitAndBatchesEndOffsets() {
        int partitionCount = 120;
        describePartitions(IntStream.range(0, partitionCount).toArray());
        listedGroups(List.of("g0", "g1", "g2"));
        var g0Commits = new HashMap<TopicPartition, OffsetAndMetadata>();
        var endOffsets = new HashMap<TopicPartition, Long>();
        for (int i = 0; i < 105; i++) {
            var tp = new TopicPartition(TOPIC, i);
            g0Commits.put(tp, new OffsetAndMetadata(1));
            endOffsets.put(tp, 2L);
        }
        var p119 = new TopicPartition(TOPIC, 119);
        g0Commits.put(p119, new OffsetAndMetadata(3));
        endOffsets.put(p119, 10L);
        var p75 = new TopicPartition(TOPIC, 75);
        stubOffsets(Map.of(
                "g0", g0Commits,
                "g1", Map.of(p75, new OffsetAndMetadata(0))
        ), Map.of());
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(endOffsets, Map.of());

        var detail = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertNull(detail.warning());
        assertEquals(List.of("g0", "g1"), detail.groups().stream().map(GroupDetail::groupId).toList());
        assertEquals(106, detail.groups().get(0).data().size());
        assertEquals(105L + 7L, detail.groups().get(0).lag());
        assertEquals(1, detail.groups().get(1).data().size());
        assertEquals(75, detail.groups().get(1).data().get(0).partition());
        assertEquals(2L, detail.groups().get(1).lag());
        // 120 分区按 50 分片需 3 次 listConsumerGroupOffsets；106 个已提交分区按 100 分片需 2 次 listOffsets。
        verify(admin, times(3)).listConsumerGroupOffsets(anyMap(), any());
        verify(admin, times(2)).listOffsets(anyMap(), any());
    }

    @Test
    void overMaxGroupsReturnsClearLimitPromptWithoutOffsetCalls() {
        describePartitions(0);
        var ids = IntStream.range(0, 1001).mapToObj(i -> "g" + i).toList();
        listedGroups(ids);

        var response = service.getTopicConsumerDetail(TOPIC, false);
        assertNotEquals(0, response.getCode());
        assertTrue(response.getMsg().contains("1001"));
        assertTrue(response.getMsg().contains("1000"));
        verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
        verify(admin, never()).describeConsumerGroups(anyCollection(), any());
        verify(admin, never()).listOffsets(anyMap(), any());
    }

    @Test
    void partialEndOffsetFailureLeavesHealthyGroupCompleteAndMarksAffectedGroupIncomplete() {
        describePartitions(0, 1);
        var p0 = new TopicPartition(TOPIC, 0);
        var p1 = new TopicPartition(TOPIC, 1);
        listedGroups(List.of("g0", "g1"));
        stubOffsets(Map.of(
                "g0", Map.of(p0, new OffsetAndMetadata(10), p1, new OffsetAndMetadata(5)),
                "g1", Map.of(p0, new OffsetAndMetadata(20))
        ), Map.of());
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 100L), Map.of(p1, new org.apache.kafka.common.errors.TimeoutException("slow")));

        var detail = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertEquals(List.of(1), detail.missingEndOffsetPartitions());
        assertNotNull(detail.warning());
        assertTrue(detail.warning().contains("分区 1"));

        var g0 = detail.groups().get(0);
        assertFalse(g0.lagComplete());
        assertNull(g0.lag());
        assertEquals(90L, g0.partialLag());
        assertEquals(List.of(1), g0.missingEndOffsetPartitions());
        assertNull(g0.data().get(1).logEndOffset());
        assertNull(g0.data().get(1).lag());
        assertNotNull(g0.data().get(1).error());
        assertTrue(g0.warning().contains("分区 1"));

        var g1 = detail.groups().get(1);
        assertTrue(g1.lagComplete());
        assertEquals(80L, g1.lag());
        assertNull(g1.partialLag());
        assertNull(g1.warning());
    }

    @Test
    void partialCommittedFailureAndMissingPartitionSkipCachingAndHidePrivateErrors() {
        describePartitions(0, 1);
        var p0 = new TopicPartition(TOPIC, 0);
        var p1 = new TopicPartition(TOPIC, 1);
        listedGroups(List.of("g0", "g1", "g2"));
        var offsetsResult = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenReturn(offsetsResult);
        when(offsetsResult.partitionsToOffsetAndMetadata("g0"))
                .thenReturn(KafkaFuture.completedFuture(Map.of(p0, new OffsetAndMetadata(1), p1, new OffsetAndMetadata(2))));
        // g1 返回了 p0，但缺失 p1（未包含 key），不可当作 p1 无提交。
        when(offsetsResult.partitionsToOffsetAndMetadata("g1"))
                .thenReturn(KafkaFuture.completedFuture(Map.of(p0, new OffsetAndMetadata(3))));
        var denied = new KafkaFutureImpl<Map<TopicPartition, OffsetAndMetadata>>();
        denied.completeExceptionally(new GroupAuthorizationException("secret-group-acl"));
        when(offsetsResult.partitionsToOffsetAndMetadata("g2")).thenReturn(denied);
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 10L, p1, 10L), Map.of());

        var detail = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertEquals(List.of("g0", "g1"), detail.groups().stream().map(GroupDetail::groupId).toList());
        assertTrue(detail.groups().get(0).lagComplete());
        assertEquals(17L, detail.groups().get(0).lag());

        var g1 = detail.groups().get(1);
        assertFalse(g1.lagComplete());
        assertNull(g1.lag());
        assertEquals(7L, g1.partialLag());
        assertEquals(List.of(1), g1.missingCommittedPartitions());
        assertTrue(g1.warning().contains("分区 1"));

        assertNotNull(detail.warning());
        assertTrue(detail.warning().contains("1 个组失败"));
        assertFalse(detail.toString().contains("secret-group-acl"));

        // 不完整扫描不得写入缓存：再次调用仍需 listGroups。
        service.getTopicConsumerDetail(TOPIC, false);
        verify(admin, times(2)).listGroups(any());
    }

    @Test
    void memberDescribeFailureKeepsOffsetsAndCompleteLag() {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        listedGroups(List.of("g0", "g1"));
        stubOffsets(Map.of(
                "g0", Map.of(p0, new OffsetAndMetadata(4)),
                "g1", Map.of(p0, new OffsetAndMetadata(6))
        ), Map.of());
        var member = member("m0", "c0", "/127.0.0.1", Set.of(p0));
        stubDescribeGroups(
                Map.of("g0", groupDesc("g0", GroupState.STABLE, List.of(member))),
                Map.of("g1", new GroupAuthorizationException("private"))
        );
        stubEndOffsets(Map.of(p0, 10L), Map.of());

        var detail = service.getTopicConsumerDetail(TOPIC, false).getData();
        var g0 = detail.groups().get(0);
        assertEquals("c0", g0.data().get(0).clientId());
        assertEquals(6L, g0.lag());
        assertNull(g0.memberWarning());

        var g1 = detail.groups().get(1);
        assertTrue(g1.lagComplete());
        assertEquals(4L, g1.lag());
        assertNotNull(g1.memberWarning());
        assertTrue(g1.memberWarning().contains("拒绝授权"));
        assertFalse(g1.memberWarning().contains("private"));
        assertTrue(detail.warning().contains("1 个相关组成员信息不可用"));
        stubDescribeGroups(Map.of(), Map.of());
        assertFalse(detail(false).fromCache());
        verify(admin, times(2)).listGroups(any());
    }

    @Test
    void sharedDeadlineTimeoutPreservesCompletedBatchAndMarksPendingGroups() {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        var ids = IntStream.range(0, 50).mapToObj(i -> String.format("g%02d", i)).toList();
        listedGroups(ids);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenAnswer(call -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(11));
            var result = mock(ListConsumerGroupOffsetsResult.class);
            Map<String, ListConsumerGroupOffsetsSpec> specs = call.getArgument(0);
            for (String id : specs.keySet()) {
                var value = "g00".equals(id)
                        ? Map.of(p0, new OffsetAndMetadata(5))
                        : Collections.<TopicPartition, OffsetAndMetadata>singletonMap(p0, null);
                when(result.partitionsToOffsetAndMetadata(id)).thenReturn(KafkaFuture.completedFuture(value));
            }
            return result;
        });

        var detail = service.getTopicConsumerDetail(TOPIC, false).getData();
        assertEquals(1, detail.matchedGroups());
        var g00 = detail.groups().get(0);
        assertFalse(g00.lagComplete());
        assertNull(g00.lag());
        assertEquals(List.of(0), g00.missingEndOffsetPartitions());
        assertNotNull(g00.memberWarning());
        assertTrue(detail.warning().contains("30 个组未查完"));
        verify(admin, times(1)).listConsumerGroupOffsets(anyMap(), any());
        verify(admin, never()).describeConsumerGroups(anyCollection(), any());
        verify(admin, never()).listOffsets(anyMap(), any());
        listedGroups(List.of());
        assertFalse(detail(false).fromCache());
        verify(admin, times(2)).listGroups(any());
    }

    @Test
    void blankTopicUnknownTopicAndListingFailureAreNotReportedAsEmpty() {
        assertNotEquals(0, service.getTopicConsumerDetail(" ", false).getCode());
        verifyNoInteractions(admin);

        var missing = mock(DescribeTopicsResult.class);
        var failedTopic = new KafkaFutureImpl<TopicDescription>();
        failedTopic.completeExceptionally(new UnknownTopicOrPartitionException("missing"));
        when(missing.topicNameValues()).thenReturn(Map.of(TOPIC, failedTopic));
        when(admin.describeTopics(eq(List.of(TOPIC)), any())).thenReturn(missing);
        var missingRes = service.getTopicConsumerDetail(TOPIC, false);
        assertNotEquals(0, missingRes.getCode());
        assertTrue(missingRes.getMsg().contains("不存在"));
        verify(admin, never()).listGroups(any());

        describePartitions(0);
        var listing = mock(ListGroupsResult.class);
        var failedList = new KafkaFutureImpl<Collection<GroupListing>>();
        failedList.completeExceptionally(new org.apache.kafka.common.errors.TimeoutException("timeout"));
        when(listing.all()).thenReturn(failedList);
        when(admin.listGroups(any())).thenReturn(listing);
        var listRes = service.getTopicConsumerDetail(TOPIC, false);
        assertNotEquals(0, listRes.getCode());
        assertTrue(listRes.getMsg().contains("超时"));
    }

    @Test
    void interruptedQueryFailsAndRestoresInterruptFlag() {
        try {
            Thread.currentThread().interrupt();
            var res = service.getTopicConsumerDetail(TOPIC, false);
            assertNotEquals(0, res.getCode());
            assertTrue(res.getMsg().contains("中断"));
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(admin);
    }

    @Test
    void sharedSlotsCapOverlappingD1AndD2RequestsPerCluster() throws Exception {
        describePartitions(0);
        var p0 = new TopicPartition(TOPIC, 0);
        listedGroups(List.of("g0"));
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenAnswer(call -> {
            var result = mock(ListConsumerGroupOffsetsResult.class);
            when(result.partitionsToOffsetAndMetadata(anyString())).thenAnswer(inner -> {
                entered.countDown();
                assertTrue(release.await(5, TimeUnit.SECONDS));
                return KafkaFuture.completedFuture(Map.of(p0, new OffsetAndMetadata(1)));
            });
            return result;
        });
        stubDescribeGroups(Map.of(), Map.of());
        stubEndOffsets(Map.of(p0, 2L), Map.of());

        var d1 = new MessageConsumerServiceImpl(config, roles, sharedSlots, ticker) {
            @Override
            public <T> T withAdminClient(Function<Admin, T> operation) {
                return operation.apply(admin);
            }
        };

        var pool = Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                try { return service.getTopicConsumerDetail(TOPIC, true).getCode(); }
                finally { ContextConfigHolder.CONTEXT_CONFIG.remove(); }
            });
            var f2 = pool.submit(() -> {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                try { return d1.query(new MessageConsumerService.Query(TOPIC, 0, 0L, "g0", false, null)).getCode(); }
                finally { ContextConfigHolder.CONTEXT_CONFIG.remove(); }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            // 另一 Topic 无法合并，仍受 D1/D2 共用的集群并发上限约束。
            var third = service.getTopicConsumerDetail("payments", true);
            assertNotEquals(0, third.getCode());
            assertTrue(third.getMsg().contains("繁忙"));
            release.countDown();
            assertEquals(0, f1.get(5, TimeUnit.SECONDS));
            assertEquals(0, f2.get(5, TimeUnit.SECONDS));
            assertEquals(0, service.getTopicConsumerDetail(TOPIC, false).getCode());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
