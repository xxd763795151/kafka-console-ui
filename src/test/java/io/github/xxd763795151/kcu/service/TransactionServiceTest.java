package io.github.xxd763795151.kcu.service;

import io.github.xxd763795151.kcu.config.ContextConfig;
import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.impl.TransactionServiceImpl;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TransactionalIdAuthorizationException;
import org.apache.kafka.common.internals.KafkaFutureImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TransactionServiceTest {
    private final Admin admin = mock(Admin.class);
    private final TransactionService service = new TransactionServiceImpl(new KafkaConfig()) {
        @Override public <T> T withAdminClient(Function<Admin, T> query) {
            return query.apply(admin);
        }
    };

    @BeforeEach void selectCluster() {
        var context = new ContextConfig();
        context.setClusterInfoId(21L);
        ContextConfigHolder.CONTEXT_CONFIG.set(context);
    }

    @AfterEach void clearCluster() {
        ContextConfigHolder.CONTEXT_CONFIG.remove();
    }

    @Test void brokerTimeoutDoesNotHideTransactionsFromOtherCoordinators() {
        var result = mock(ListTransactionsResult.class);
        when(admin.listTransactions(any(ListTransactionsOptions.class))).thenReturn(result);
        var failed = new KafkaFutureImpl<Collection<TransactionListing>>();
        failed.completeExceptionally(new TimeoutException());
        Collection<TransactionListing> rows = List.of(new TransactionListing("txn", Long.MAX_VALUE, TransactionState.ONGOING));
        when(result.byBrokerId()).thenReturn(KafkaFuture.completedFuture(Map.of(1, failed, 2, KafkaFuture.completedFuture(rows))));

        var transactions = service.list();
        assertEquals(List.of(new TransactionService.TransactionRow("txn", Long.toString(Long.MAX_VALUE), "Ongoing", 2)),
                transactions.list());
        assertEquals(List.of("Broker 1：Kafka 请求超时"), transactions.warnings());
        verify(admin, never()).describeTransactions(anyCollection(), any());
    }

    @Test void describePreservesExactIdAndOrdersPartitionsNumerically() {
        var id = "a + b";
        var result = mock(DescribeTransactionsResult.class);
        when(admin.describeTransactions(eq(List.of(id)), any())).thenReturn(result);
        when(result.description(id)).thenReturn(KafkaFuture.completedFuture(new TransactionDescription(
                1, TransactionState.ONGOING, Long.MAX_VALUE, 2, 60000, OptionalLong.of(1000),
                Set.of(new TopicPartition("t", 12), new TopicPartition("t", 2)))));

        assertEquals(new TransactionService.TransactionDetail(id, Long.toString(Long.MAX_VALUE), 2, "Ongoing",
                1, 60000, 1000L, List.of(new TransactionService.Partition("t", 2),
                new TransactionService.Partition("t", 12))), service.describe(id));
    }

    @Test void noReachableCoordinatorFailsTheQueryInsteadOfReportingAnEmptyList() {
        var result = mock(ListTransactionsResult.class);
        when(admin.listTransactions(any(ListTransactionsOptions.class))).thenReturn(result);
        var failed = new KafkaFutureImpl<Collection<TransactionListing>>();
        failed.completeExceptionally(new TimeoutException());
        when(result.byBrokerId()).thenReturn(KafkaFuture.completedFuture(Map.of(1, failed)));

        assertThrows(TimeoutException.class, service::list);
    }

    @Test void producerStateKeepsLargeOffsetsAndDistinguishesMissingFieldsFromZero() {
        var tp = new TopicPartition("orders", 0);
        var result = mock(DescribeProducersResult.class);
        when(admin.describeProducers(eq(List.of(tp)), any())).thenReturn(result);
        when(result.partitionResult(tp)).thenReturn(KafkaFuture.completedFuture(
                new DescribeProducersResult.PartitionProducerState(List.of(
                        new ProducerState(Long.MAX_VALUE, 1, 5, 10, OptionalInt.of(0), OptionalLong.of(Long.MAX_VALUE)),
                        new ProducerState(0, 0, 0, -1, OptionalInt.empty(), OptionalLong.empty())))));

        var max = Long.toString(Long.MAX_VALUE);
        assertEquals(List.of(new TransactionService.Producer("0", 0, null, 0, null, null),
                new TransactionService.Producer(max, 1, 0, 5, 10L, max)), service.activeProducers("orders", 0));
    }

    private static final String ID = "invoice + tax&fee";
    private static final TopicPartition FIRST = new TopicPartition("orders", 0);
    private static final TopicPartition SECOND = new TopicPartition("orders", 1);
    private static final TransactionService.Target TARGET = new TransactionService.Target(
            "21", "cluster", ID, Long.toString(Long.MAX_VALUE), 3, 1000L, 1);

    private TransactionDescription ongoing() {
        return new TransactionDescription(1, TransactionState.ONGOING, Long.MAX_VALUE, 3,
                60000, OptionalLong.of(1000L), Set.of(SECOND, FIRST));
    }

    private DescribeTransactionsResult mockDescriptions() {
        var cluster = mock(DescribeClusterResult.class);
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenReturn(cluster);
        when(cluster.clusterId()).thenReturn(KafkaFuture.completedFuture("cluster"));
        var descriptions = mock(DescribeTransactionsResult.class);
        when(admin.describeTransactions(anyCollection(), any())).thenReturn(descriptions);
        when(descriptions.description(ID)).thenReturn(KafkaFuture.completedFuture(ongoing()));
        return descriptions;
    }

    private KafkaFuture<DescribeProducersResult.PartitionProducerState> producers(int epoch, long offset) {
        return KafkaFuture.completedFuture(new DescribeProducersResult.PartitionProducerState(List.of(
                new ProducerState(Long.MAX_VALUE, epoch, 0, 1, OptionalInt.empty(), OptionalLong.of(offset)))));
    }

    private DescribeProducersResult mockProducers() {
        var result = mock(DescribeProducersResult.class);
        when(admin.describeProducers(eq(Set.of(FIRST, SECOND)), any())).thenReturn(result);
        when(result.partitionResult(FIRST)).thenReturn(producers(3, 0));
        when(result.partitionResult(SECOND)).thenReturn(producers(3, Long.MAX_VALUE));
        return result;
    }

    private TerminateTransactionResult mockTermination() {
        var result = mock(TerminateTransactionResult.class);
        when(admin.forceTerminateTransaction(eq(ID), any())).thenReturn(result);
        when(result.result()).thenReturn(KafkaFuture.completedFuture(null));
        return result;
    }

    @Test void runningUsesOneBatchAndKeepsVisibleTransactionsWhenOneDetailFails() {
        var listing = mock(ListTransactionsResult.class);
        when(admin.listTransactions(any(ListTransactionsOptions.class))).thenReturn(listing);
        Collection<TransactionListing> rows = List.of(new TransactionListing(ID, Long.MAX_VALUE, TransactionState.ONGOING),
                new TransactionListing("failed", 2, TransactionState.ONGOING),
                new TransactionListing("ended", 3, TransactionState.ONGOING));
        when(listing.byBrokerId()).thenReturn(KafkaFuture.completedFuture(Map.of(1, KafkaFuture.completedFuture(rows))));
        var descriptions = mockDescriptions();
        when(descriptions.description("failed")).thenThrow(new TimeoutException());
        when(descriptions.description("ended")).thenReturn(KafkaFuture.completedFuture(new TransactionDescription(
                1, TransactionState.COMPLETE_COMMIT, 3, 0, 60000, OptionalLong.of(0), Set.of())));

        var running = service.running();
        assertEquals(List.of(new TransactionService.RunningTransaction(TARGET, running.observedAtMs() - 1000,
                60000, 2)), running.list());
        assertEquals(List.of("failed：Kafka 请求超时"), running.warnings());
        verify(admin).listTransactions(argThat(options -> options.filteredStates().equals(Set.of(TransactionState.ONGOING))));
        verify(admin).describeTransactions(anyCollection(), any());
        verify(admin, never()).describeProducers(anyCollection(), any());
    }

    @Test void terminationChecksAllPartitionsAndReadsBackWithoutWritingPartitionMarkers() {
        var descriptions = mockDescriptions();
        mockProducers();
        var preview = service.preview(TARGET);
        assertEquals(List.of(new TransactionService.PartitionStart("orders", 0, "0"),
                new TransactionService.PartitionStart("orders", 1, Long.toString(Long.MAX_VALUE))), preview.partitions());
        verify(admin, never()).forceTerminateTransaction(anyString(), any());
        mockTermination();
        when(descriptions.description(ID)).thenReturn(KafkaFuture.completedFuture(ongoing()))
                .thenReturn(KafkaFuture.completedFuture(ongoing()))
                .thenReturn(KafkaFuture.completedFuture(new TransactionDescription(
                        1, TransactionState.EMPTY, Long.MAX_VALUE, 5, 5000, OptionalLong.empty(), Set.of())));
        var result = service.terminate(new TransactionService.TerminationRequest(preview, ID));
        assertEquals(new TransactionService.TerminationResult("Empty", null), result);
        verify(admin).forceTerminateTransaction(eq(ID), argThat(opts -> opts.timeoutMs() == 5000));
        verify(admin, never()).abortTransaction(any(), any());
        assertThrows(IllegalArgumentException.class, () -> service.terminate(new TransactionService.TerminationRequest(preview, ID)));
        verify(admin, times(1)).forceTerminateTransaction(anyString(), any());
    }

    @Test void refusesWrongConfirmationOrConnectionBeforeWriting() {
        var preview = new TransactionService.TerminationPreview(TARGET, "test", List.of());
        assertThrows(IllegalArgumentException.class, () -> service.terminate(
                new TransactionService.TerminationRequest(preview, ID + " ")));
        ContextConfigHolder.CONTEXT_CONFIG.get().setClusterInfoId(22L);
        assertThrows(IllegalArgumentException.class, () -> service.terminate(
                new TransactionService.TerminationRequest(preview, ID)));
        verifyNoInteractions(admin);
    }

    @Test void changedOffsetOrEpochOnOnePartitionBlocksTheEntireOperation() {
        mockDescriptions();
        var result = mockProducers();
        var request = new TransactionService.TerminationRequest(service.preview(TARGET), ID);
        when(result.partitionResult(FIRST)).thenReturn(producers(3, 1)).thenReturn(producers(4, 0));
        assertThrows(IllegalArgumentException.class, () -> service.terminate(request));
        assertThrows(IllegalArgumentException.class, () -> service.terminate(request));
        verify(admin, never()).forceTerminateTransaction(anyString(), any());
    }

    @Test void newTransactionWithSameIdAndEpochDuringInspectionIsRejected() {
        var descriptions = mockDescriptions();
        mockProducers();
        var request = new TransactionService.TerminationRequest(service.preview(TARGET), ID);
        when(descriptions.description(ID)).thenReturn(KafkaFuture.completedFuture(ongoing()))
                .thenReturn(KafkaFuture.completedFuture(new TransactionDescription(1, TransactionState.ONGOING,
                        Long.MAX_VALUE, 3, 60000, OptionalLong.of(1001), Set.of(FIRST, SECOND))));
        assertThrows(IllegalArgumentException.class, () -> service.terminate(request));
        verify(admin, never()).forceTerminateTransaction(anyString(), any());
    }

    @Test void missingWritePermissionAndReadbackTimeoutAreDistinct() {
        var descriptions = mockDescriptions();
        mockProducers();
        var request = new TransactionService.TerminationRequest(service.preview(TARGET), ID);
        var result = mockTermination();
        when(result.result()).thenThrow(new TransactionalIdAuthorizationException("denied"))
                .thenReturn(KafkaFuture.completedFuture(null));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.terminate(request)).getMessage().contains("WRITE"));
        when(descriptions.description(ID)).thenReturn(KafkaFuture.completedFuture(ongoing()))
                .thenReturn(KafkaFuture.completedFuture(ongoing())).thenThrow(new TimeoutException());
        var outcome = service.terminate(request);
        assertNull(outcome.state());
        assertTrue(outcome.warning().contains("回读状态失败"));
        verify(admin, times(2)).forceTerminateTransaction(eq(ID), any());
    }

    @Test void unavailableClusterIdAllowsDiagnosisOnly() {
        var listing = mock(ListTransactionsResult.class);
        when(admin.listTransactions(any(ListTransactionsOptions.class))).thenReturn(listing);
        Collection<TransactionListing> rows = List.of(new TransactionListing(ID, Long.MAX_VALUE, TransactionState.ONGOING));
        when(listing.byBrokerId()).thenReturn(KafkaFuture.completedFuture(Map.of(1, KafkaFuture.completedFuture(rows))));
        mockDescriptions();
        when(admin.describeCluster(any(DescribeClusterOptions.class))).thenThrow(new TimeoutException());
        var running = service.running();
        var target = running.list().get(0).target();
        assertNull(target.clusterId());
        assertTrue(running.warnings().get(0).contains("仅可排查"));
        assertThrows(IllegalArgumentException.class, () -> service.preview(target));
        verify(admin, never()).forceTerminateTransaction(anyString(), any());
    }

    @Test void invisiblePartitionsOrChangedMembershipPreventTermination() {
        var descriptions = mockDescriptions();
        mockProducers();
        var request = new TransactionService.TerminationRequest(service.preview(TARGET), ID);
        when(descriptions.description(ID)).thenReturn(KafkaFuture.completedFuture(ongoing()))
                .thenReturn(KafkaFuture.completedFuture(new TransactionDescription(1, TransactionState.ONGOING,
                        Long.MAX_VALUE, 3, 60000, OptionalLong.of(1000), Set.of(FIRST, new TopicPartition("orders", 2)))))
                .thenReturn(KafkaFuture.completedFuture(new TransactionDescription(1, TransactionState.ONGOING,
                        Long.MAX_VALUE, 3, 60000, OptionalLong.of(1000), Set.of())));
        assertThrows(IllegalArgumentException.class, () -> service.terminate(request));
        assertThrows(IllegalArgumentException.class, () -> service.preview(TARGET));
        verify(admin, never()).forceTerminateTransaction(anyString(), any());
    }
}
