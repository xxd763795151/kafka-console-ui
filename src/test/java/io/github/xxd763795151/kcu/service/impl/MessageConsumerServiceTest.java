package io.github.xxd763795151.kcu.service.impl;

import com.google.common.base.Ticker;
import io.github.xxd763795151.kcu.beans.Credentials;
import io.github.xxd763795151.kcu.beans.vo.MessageDetailVO;
import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.filter.CredentialsContext;
import io.github.xxd763795151.kcu.service.ClusterRoleRelationService;
import io.github.xxd763795151.kcu.service.MessageConsumerService.Query;
import io.github.xxd763795151.kcu.service.MessageConsumerService.Row;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MessageConsumerServiceTest {
    private static final TopicPartition TP = new TopicPartition("orders", 1);
    private final Admin admin = mock(Admin.class);
    private final ClusterRoleRelationService roles = mock(ClusterRoleRelationService.class);
    private final KafkaConfig config = new KafkaConfig();
    private final ContextConfig context = new ContextConfig();
    private final AtomicLong now = new AtomicLong();
    private final MessageConsumerServiceImpl service = new MessageConsumerServiceImpl(config, roles,
            new Ticker() { public long read() { return now.get(); } }) {
        @Override public <T> T withAdminClient(Function<Admin, T> operation) {
            return operation.apply(admin);
        }
    };

    @BeforeEach void setup() {
        context.setClusterInfoId(1L);
        context.setBootstrapServer("broker:9092");
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clear() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
        CredentialsContext.remove();
    }

    private Query all(String token) { return new Query("orders", 1, 10L, null, true, token); }
    private Query single(String group) { return new Query("orders", 1, 10L, group, false, null); }

    private ListGroupsResult listed(int count) {
        describePartitions(1);
        var listing = mock(ListGroupsResult.class);
        Collection<GroupListing> groups = IntStream.range(0, count)
                .mapToObj(i -> new GroupListing("g" + i, Optional.empty(), "consumer", Optional.empty())).toList();
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(groups));
        when(admin.listGroups(any())).thenReturn(listing);
        return listing;
    }

    private void describePartitions(int... partitions) {
        var described = mock(DescribeTopicsResult.class);
        var info = Arrays.stream(partitions)
                .mapToObj(p -> new TopicPartitionInfo(p, null, List.of(), List.of())).toList();
        var topic = new TopicDescription(TP.topic(), false, info);
        when(described.topicNameValues()).thenReturn(Map.of(TP.topic(), KafkaFuture.completedFuture(topic)));
        when(admin.describeTopics(eq(List.of(TP.topic())), any(DescribeTopicsOptions.class))).thenReturn(described);
    }

    private ListConsumerGroupOffsetsResult offsets() {
        var result = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenAnswer(call -> {
            Map<String, ListConsumerGroupOffsetsSpec> specs = call.getArgument(0);
            assertTrue(specs.size() <= 20);
            specs.values().forEach(s -> assertEquals(List.of(TP), List.copyOf(s.topicPartitions())));
            assertTrue(call.<ListConsumerGroupOffsetsOptions>getArgument(1).timeoutMs() <= 5000);
            return result;
        });
        when(result.partitionsToOffsetAndMetadata(anyString()))
                .thenReturn(KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(10))));
        return result;
    }

    @Test void singleGroupDoesNotListOrDescribeAndPreservesExactId() {
        offsets();
        var result = service.query(single(" exact id ")).getData();
        assertEquals(List.of(new Row(" exact id ", "unconsume", "10", null)), result.rows());
        verify(admin).listConsumerGroupOffsets(argThat((Map<String, ListConsumerGroupOffsetsSpec> m) ->
                m.keySet().equals(Set.of(" exact id "))), any());
        verifyNoMoreInteractions(admin);
        verify(roles).requireClusterAccess(1L);
    }

    @Test void rejectsAmbiguousAndInvalidRequestsWithoutKafkaAccess() {
        for (var invalid : List.of(single(" "), single(null), all("unknown"),
                new Query("orders", 1, 0L, "g", true, null), new Query("", 1, 0L, "g", false, null),
                new Query("orders", -1, 0L, "g", false, null), new Query("orders", 1, null, "g", false, null))) {
            assertNotEquals(0, service.query(invalid).getCode());
        }
        verifyNoInteractions(admin);
    }

    @ParameterizedTest
    @ValueSource(ints = {0, 49, 50, 100, 1001})
    void thresholdAndHardLimit(int n) {
        listed(n);
        offsets();
        var first = service.query(all(null));
        if (n > 1000) {
            assertTrue(first.getMsg().contains("1001"));
            verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
            return;
        }
        var data = first.getData();
        assertEquals(n, data.total());
        if (n >= 50) {
            verify(admin, never()).describeTopics(anyCollection(), any());
            verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
            assertTrue(data.rows().isEmpty());
            var token = data.confirmationToken();
            assertNotNull(token);
            data = service.query(all(token)).getData();
            assertNotEquals(0, service.query(all(token)).getCode());
        }
        assertNull(data.confirmationToken());
        assertEquals(n, data.rows().size());
        assertNull(data.warning());
        verify(admin).listGroups(any());
        verify(admin, times(n == 0 ? 0 : 1)).describeTopics(eq(List.of(TP.topic())), any());
        verify(admin, times((n + 19) / 20)).listConsumerGroupOffsets(anyMap(), any());
        verifyNoMoreInteractions(admin);
    }

    @Test void previewIsBoundToUserRolesConnectionConfigAndMessageAndExpires() {
        config.setConsumerConfirmThreshold(1);
        listed(1);
        Credentials user = new Credentials();
        user.setUsername("reader");
        user.setRoleIdList(List.of(1L));
        CredentialsContext.set(user);
        for (Runnable change : List.<Runnable>of(() -> user.setUsername("other"),
                () -> user.setRoleIdList(List.of(2L)), () -> context.setClusterInfoId(2L),
                () -> context.getProperties().setProperty("client.id", "changed"),
                () -> when(roles.requireClusterAccess(2L)).thenReturn(Set.of(42L)),
                () -> now.addAndGet(TimeUnit.SECONDS.toNanos(61)))) {
            String token = service.query(all(null)).getData().confirmationToken();
            change.run();
            assertNotEquals(0, service.query(all(token)).getCode());
        }
        String token = service.query(all(null)).getData().confirmationToken();
        assertNotEquals(0, service.query(new Query("orders", 1, 11L, null, true, token)).getCode());
        verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
    }

    @Test void onlyAnExplicitNullMeansNoCommitAndLegacyKeepsOnlyKnownProgress() {
        listed(6);
        var results = offsets();
        when(results.partitionsToOffsetAndMetadata("g0")).thenReturn(KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(9))));
        when(results.partitionsToOffsetAndMetadata("g2")).thenReturn(KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(11))));
        when(results.partitionsToOffsetAndMetadata("g3")).thenReturn(KafkaFuture.completedFuture(Collections.singletonMap(TP, null)));
        when(results.partitionsToOffsetAndMetadata("g4")).thenReturn(KafkaFuture.completedFuture(Map.of()));
        var failed = new KafkaFutureImpl<Map<TopicPartition, OffsetAndMetadata>>();
        failed.completeExceptionally(new GroupAuthorizationException("private"));
        when(results.partitionsToOffsetAndMetadata("g5")).thenReturn(failed);
        var result = service.query(all(null)).getData();
        assertEquals(List.of("unconsume", "unconsume", "consumed"),
                result.rows().stream().map(Row::status).toList());
        assertTrue(result.warning().contains("2 个组失败"));
        assertFalse(result.toString().contains("private"));
        assertEquals("no_commit", service.query(single("g3")).getData().rows().get(0).status());
        assertEquals("failed", service.query(single("g4")).getData().rows().get(0).status());
        assertEquals("failed", service.query(single("g5")).getData().rows().get(0).status());
        config.setConsumerConfirmThreshold(1);
        var detail = new MessageDetailVO();
        detail.setTopic("orders");
        detail.setPartition(1);
        detail.setOffset(10);
        service.populateLegacyConsumers(detail);
        assertEquals(List.of("unconsume", "unconsume", "consumed"),
                detail.getConsumers().stream().map(MessageDetailVO.ConsumerVO::getStatus).toList());
        assertNotNull(detail.getConsumerWarning());
    }

    @Test void allGroupsRequiresACommitOnThisTopicButProgressAlwaysUsesCurrentPartition() {
        listed(5);
        describePartitions(0, 1);
        var other = new TopicPartition("orders", 0);
        var result = mock(ListConsumerGroupOffsetsResult.class);
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenAnswer(call -> {
            Map<String, ListConsumerGroupOffsetsSpec> specs = call.getArgument(0);
            specs.values().forEach(s -> assertEquals(Set.of(TP, other), Set.copyOf(s.topicPartitions())));
            return result;
        });
        var unrelated = new HashMap<TopicPartition, OffsetAndMetadata>();
        unrelated.put(TP, null);
        unrelated.put(other, null);
        unrelated.put(new TopicPartition("unrelated", 1), new OffsetAndMetadata(10));
        when(result.partitionsToOffsetAndMetadata("g0")).thenReturn(KafkaFuture.completedFuture(unrelated));
        var otherOnly = new HashMap<>(unrelated);
        otherOnly.put(other, new OffsetAndMetadata(0));
        when(result.partitionsToOffsetAndMetadata("g1")).thenReturn(KafkaFuture.completedFuture(otherOnly));
        when(result.partitionsToOffsetAndMetadata("g2")).thenReturn(KafkaFuture.completedFuture(
                Map.of(TP, new OffsetAndMetadata(5), other, new OffsetAndMetadata(99))));
        when(result.partitionsToOffsetAndMetadata("g3")).thenReturn(KafkaFuture.completedFuture(
                Map.of(other, new OffsetAndMetadata(11))));
        when(result.partitionsToOffsetAndMetadata("g4")).thenReturn(KafkaFuture.completedFuture(
                Collections.singletonMap(TP, null)));
        var data = service.query(all(null)).getData();
        assertEquals(List.of("g1", "g2", "g3"), data.rows().stream().map(Row::groupId).toList());
        assertEquals(List.of("no_commit", "unconsume", "failed"), data.rows().stream().map(Row::status).toList());
        assertNull(data.rows().get(0).committedOffset());
        assertTrue(data.warning().contains("2 个组失败"));
    }

    @Test void noMatchingGroupsProducesACompleteEmptyResult() {
        listed(1);
        var result = offsets();
        when(result.partitionsToOffsetAndMetadata("g0")).thenReturn(KafkaFuture.completedFuture(Collections.singletonMap(TP, null)));
        var data = service.query(all(null)).getData();
        assertTrue(data.rows().isEmpty());
        assertNull(data.warning());
    }

    @Test void largeTopicSkipsResolvedGroupsAndFindsCommitsInLaterBatches() {
        listed(2);
        describePartitions(IntStream.range(0, 51).toArray());
        var currentOffsets = new HashMap<TopicPartition, OffsetAndMetadata>();
        IntStream.range(0, 50).forEach(i -> currentOffsets.put(new TopicPartition("orders", i), null));
        var first = mock(ListConsumerGroupOffsetsResult.class);
        when(first.partitionsToOffsetAndMetadata("g0")).thenReturn(KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(15))));
        when(first.partitionsToOffsetAndMetadata("g1")).thenReturn(KafkaFuture.completedFuture(currentOffsets));
        var last = mock(ListConsumerGroupOffsetsResult.class);
        var tail = new TopicPartition("orders", 50);
        when(last.partitionsToOffsetAndMetadata("g1")).thenReturn(KafkaFuture.completedFuture(Map.of(tail, new OffsetAndMetadata(42))));
        when(admin.listConsumerGroupOffsets(anyMap(), any())).thenAnswer(call -> {
            Map<String, ListConsumerGroupOffsetsSpec> specs = call.getArgument(0);
            if (specs.size() == 2) {
                assertEquals(50, specs.get("g0").topicPartitions().size());
                return first;
            }
            assertEquals(Set.of("g1"), specs.keySet());
            assertEquals(List.of(tail), List.copyOf(specs.get("g1").topicPartitions()));
            return last;
        });
        var data = service.query(all(null)).getData();
        assertEquals(List.of("consumed", "no_commit"), data.rows().stream().map(Row::status).toList());
        assertNull(data.warning());
        verify(admin, times(2)).listConsumerGroupOffsets(anyMap(), any());
    }

    @Test void enumerationFailureCannotBeReportedAsEmpty() {
        var listing = listed(0);
        var failed = new KafkaFutureImpl<Collection<GroupListing>>();
        failed.completeExceptionally(new org.apache.kafka.common.errors.TimeoutException("private"));
        when(listing.all()).thenReturn(failed);
        var result = service.query(all(null));
        assertNotEquals(0, result.getCode());
        assertTrue(result.getMsg().contains("超时"));
        verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
    }

    @Test void duplicateListingsCountOnceForConfirmation() {
        var listing = listed(1);
        var group = new GroupListing("g0", Optional.empty(), "consumer", Optional.empty());
        when(listing.all()).thenReturn(KafkaFuture.completedFuture(List.of(group, group)));
        config.setConsumerConfirmThreshold(2);
        offsets();
        var result = service.query(all(null)).getData();
        assertEquals(1, result.total());
        assertEquals(1, result.rows().size());
        assertNull(result.confirmationToken());
    }

    @Test void expiredListingDoesNotIssueConfirmationOrStartOffsets() {
        var listing = listed(50);
        when(admin.listGroups(any())).thenAnswer(call -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(11));
            return listing;
        });
        var response = service.query(all(null));
        assertNotEquals(0, response.getCode());
        assertTrue(response.getMsg().contains("超时"));
        assertNull(response.getData());
        verify(admin, never()).listConsumerGroupOffsets(anyMap(), any());
    }

    @Test void interruptedQueryStopsAndKeepsThreadFlag() {
        try {
            Thread.currentThread().interrupt();
            var response = service.query(all(null));
            assertNotEquals(0, response.getCode());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        verifyNoInteractions(admin);
    }

    @Test void timeBudgetIncludesListingButNotTimeWaitingForUser() {
        var listing = listed(50);
        var result = offsets();
        when(admin.listGroups(any())).thenAnswer(invocation -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(7));
            return listing;
        });
        var token = service.query(all(null)).getData().confirmationToken();
        now.addAndGet(TimeUnit.SECONDS.toNanos(25));
        when(result.partitionsToOffsetAndMetadata("g0")).thenAnswer(invocation -> {
            now.addAndGet(TimeUnit.SECONDS.toNanos(3));
            return KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(10)));
        });
        var data = service.query(all(token)).getData();
        assertEquals(20, data.rows().size());
        assertTrue(data.warning().contains("30 个组未查完"));
        verify(admin).listConsumerGroupOffsets(anyMap(), argThat(o -> o.timeoutMs() == 3000));
    }

    @Test void capsOverlappingCallsPerConnectionAndReleasesPermits() throws Exception {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var result = offsets();
        when(result.partitionsToOffsetAndMetadata("slow")).thenAnswer(invocation -> {
            entered.countDown();
            assertTrue(release.await(5, TimeUnit.SECONDS));
            return KafkaFuture.completedFuture(Map.of(TP, new OffsetAndMetadata(11)));
        });
        var pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> action = () -> {
                ContextConfigHolder.CONTEXT_CONFIG.set(context);
                try { return service.query(single("slow")).getCode(); }
                finally { ContextConfigHolder.CONTEXT_CONFIG.remove(); }
            };
            var first = pool.submit(action);
            var second = pool.submit(action);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(service.query(single("third")).getMsg().contains("繁忙"));
            release.countDown();
            assertEquals(0, first.get());
            assertEquals(0, second.get());
            assertEquals(0, service.query(single("third")).getCode());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }
}
