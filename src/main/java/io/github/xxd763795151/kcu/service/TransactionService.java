package io.github.xxd763795151.kcu.service;

import java.util.List;

public interface TransactionService {
    record TransactionRow(String transactionalId, String producerId, String state, int coordinatorId) {}
    record Transactions(List<TransactionRow> list, List<String> warnings) {}
    record Partition(String topic, int partition) {}
    record TransactionDetail(String transactionalId, String producerId, int producerEpoch, String state,
                             int coordinatorId, long timeoutMs, Long startTimeMs, List<Partition> partitions) {}
    record Producer(String producerId, int producerEpoch, Integer coordinatorEpoch, int lastSequence,
                    Long lastTimestamp, String currentTransactionStartOffset) {}
    record Target(String connectionId, String clusterId, String transactionalId, String producerId,
                  Integer producerEpoch, Long startTimeMs, Integer coordinatorId) {}
    record RunningTransaction(Target target, long durationMs, long timeoutMs, int partitionCount) {}
    record RunningTransactions(List<RunningTransaction> list, List<String> warnings, long observedAtMs) {}
    record PartitionStart(String topic, Integer partition, String startOffset) {}
    record TerminationPreview(Target target, String clusterName, List<PartitionStart> partitions) {}
    record TerminationRequest(TerminationPreview preview, String confirmation) {}
    record TerminationResult(String state, String warning) {}

    Transactions list();

    TransactionDetail describe(String transactionalId);

    List<Producer> activeProducers(String topic, int partition);

    RunningTransactions running();

    TerminationPreview preview(Target target);

    TerminationResult terminate(TerminationRequest request);
}
