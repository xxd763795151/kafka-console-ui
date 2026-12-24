package io.github.xxd763795151.kcu.service.impl;

import io.github.xxd763795151.kcu.config.ContextConfigHolder;
import io.github.xxd763795151.kcu.config.KafkaConfig;
import io.github.xxd763795151.kcu.service.TransactionService;
import io.github.xxd763795151.kcu.client.KafkaConsole;
import org.apache.kafka.clients.admin.*;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.ClusterAuthorizationException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.apache.kafka.common.errors.TransactionalIdAuthorizationException;
import org.apache.kafka.common.errors.TransactionalIdNotFoundException;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.await;
import static io.github.xxd763795151.kcu.utils.KafkaAdminResults.reason;

@Service
public class TransactionServiceImpl extends KafkaConsole implements TransactionService {
    private record TransactionKey(String clusterId, String transactionalId) {}
    private final Set<TransactionKey> terminating = ConcurrentHashMap.newKeySet();

    public TransactionServiceImpl(KafkaConfig config) {
        super(config);
    }

    @Override
    public Transactions list() {
        return withAdminClient(admin -> list(admin, new ListTransactionsOptions()));
    }

    private Transactions list(Admin admin, ListTransactionsOptions options) {
        var result = admin.listTransactions(withTimeoutMs(options));
        var rows = new ArrayList<TransactionRow>();
        var warnings = new ArrayList<String>();
        var brokers = new TreeMap<>(await(result.byBrokerId()));
        for (var broker : brokers.entrySet()) {
            try {
                for (var txn : await(broker.getValue())) {
                    rows.add(new TransactionRow(txn.transactionalId(), Long.toString(txn.producerId()),
                            txn.state().toString(), broker.getKey()));
                }
            } catch (KafkaException ex) {
                if (Thread.currentThread().isInterrupted()) {
                    throw ex;
                }
                warnings.add("Broker " + broker.getKey() + "：" + reason(ex));
                if (warnings.size() == brokers.size()) {
                    throw ex;
                }
            }
        }
        rows.sort(Comparator.comparing(TransactionRow::transactionalId));
        return new Transactions(rows, warnings);
    }

    private TransactionDescription description(Admin admin, String id) {
        return await(admin.describeTransactions(List.of(id), withTimeoutMs(new DescribeTransactionsOptions()))
                .description(id));
    }

    @Override
    public TransactionDetail describe(String transactionalId) {
        return withAdminClient(admin -> {
            var txn = description(admin, transactionalId);
            var partitions = txn.topicPartitions().stream()
                    .map(tp -> new Partition(tp.topic(), tp.partition()))
                    .sorted(Comparator.comparing(Partition::topic).thenComparingInt(Partition::partition))
                    .toList();
            var start = txn.transactionStartTimeMs();
            return new TransactionDetail(transactionalId, Long.toString(txn.producerId()), txn.producerEpoch(),
                    txn.state().toString(), txn.coordinatorId(), txn.transactionTimeoutMs(),
                    start.isPresent() ? start.getAsLong() : null, partitions);
        });
    }

    @Override
    public RunningTransactions running() {
        return withAdminClient(admin -> {
            var current = list(admin, new ListTransactionsOptions().filterStates(Set.of(TransactionState.ONGOING)));
            var ids = current.list().stream().map(TransactionRow::transactionalId).distinct().toList();
            var warnings = new ArrayList<>(current.warnings());
            if (ids.isEmpty()) {
                return new RunningTransactions(List.of(), warnings, System.currentTimeMillis());
            }

            // Fetch details in one Admin call. Completed IDs may disappear between the two reads.
            var descriptions = admin.describeTransactions(ids, withTimeoutMs(new DescribeTransactionsOptions()));
            String clusterId = clusterIdForQuery(admin, warnings);
            var active = new TreeMap<String, TransactionDescription>();
            for (var id : ids) {
                try {
                    var txn = await(descriptions.description(id));
                    if (txn.state() != TransactionState.ONGOING) {
                        continue;
                    }
                    if (txn.transactionStartTimeMs().isEmpty()) {
                        warnings.add(id + " 未报告事务开始时间，无法计算时长");
                    } else {
                        active.put(id, txn);
                    }
                } catch (TransactionalIdNotFoundException ignored) {
                    // Expired or deleted.
                } catch (KafkaException ex) {
                    if (Thread.currentThread().isInterrupted()) {
                        throw ex;
                    }
                    warnings.add(id + "：" + reason(ex));
                }
            }
            long now = System.currentTimeMillis();
            var rows = new ArrayList<RunningTransaction>();
            for (var entry : active.entrySet()) {
                var txn = entry.getValue();
                var target = target(clusterId, entry.getKey(), txn);
                rows.add(new RunningTransaction(target, Math.max(0, now - target.startTimeMs()),
                        txn.transactionTimeoutMs(), txn.topicPartitions().size()));
            }
            rows.sort(Comparator.comparingLong(RunningTransaction::durationMs).reversed());
            return new RunningTransactions(rows, warnings, now);
        });
    }

    private String clusterId(Admin admin) {
        return await(admin.describeCluster(withTimeoutMs(new DescribeClusterOptions())).clusterId());
    }

    private String clusterIdForQuery(Admin admin, List<String> warnings) {
        try {
            var id = clusterId(admin);
            if (id != null && !id.isBlank()) {
                return id;
            }
            warnings.add("Kafka 未返回集群 ID，仅可排查");
        } catch (ClusterAuthorizationException ex) {
            warnings.add("无法读取集群 ID，仅可排查。终止前需要 Kafka 集群级 DESCRIBE 权限");
        } catch (KafkaException ex) {
            if (Thread.currentThread().isInterrupted()) {
                throw ex;
            }
            warnings.add("读取集群 ID 失败，仅可排查（" + reason(ex) + "）");
        }
        return null;
    }

    private static Target target(String clusterId, String id, TransactionDescription txn) {
        var connection = ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId();
        return new Target(connection.toString(), clusterId, id, Long.toString(txn.producerId()),
                txn.producerEpoch(), txn.transactionStartTimeMs().orElseThrow(), txn.coordinatorId());
    }

    @Override
    public TerminationPreview preview(Target target) {
        return withAdminClient(admin -> inspect(admin, target));
    }

    private TransactionDescription checkTransaction(Admin admin, Target expected) {
        var txn = description(admin, expected.transactionalId());
        if (txn.state() != TransactionState.ONGOING || txn.transactionStartTimeMs().isEmpty()
                || !expected.equals(target(expected.clusterId(), expected.transactionalId(), txn))) {
            throw new IllegalArgumentException("事务已结束或生产者、协调器、开始时间已变化，请刷新后重新排查");
        }
        return txn;
    }

    private TerminationPreview inspect(Admin admin, Target expected) {
        if (expected == null || expected.transactionalId() == null || expected.transactionalId().isEmpty()
                || expected.clusterId() == null || expected.clusterId().isBlank()) {
            throw new IllegalArgumentException("缺少集群或事务标识，请重新排查");
        }
        try {
            if (!ContextConfigHolder.CONTEXT_CONFIG.get().getClusterInfoId().toString().equals(expected.connectionId())
                    || !expected.clusterId().equals(clusterId(admin))) {
                throw new IllegalArgumentException("当前集群或连接已变化，请重新排查");
            }
        } catch (ClusterAuthorizationException ex) {
            throw new IllegalArgumentException("核对集群 ID 需要 Kafka 集群级 DESCRIBE 权限");
        }
        var txn = checkTransaction(admin, expected);
        if (txn.topicPartitions().isEmpty()) {
            throw new IllegalArgumentException("没有可见分区，无法核对起始位点，已阻止终止");
        }
        var producers = admin.describeProducers(txn.topicPartitions(), withTimeoutMs(new DescribeProducersOptions()));
        var starts = new ArrayList<PartitionStart>();
        for (var tp : txn.topicPartitions()) {
            try {
                var offset = await(producers.partitionResult(tp)).activeProducers().stream()
                        .filter(p -> p.producerId() == txn.producerId() && p.producerEpoch() == txn.producerEpoch())
                        .flatMapToLong(p -> p.currentTransactionStartOffset().stream())
                        .filter(value -> value >= 0)
                        .findFirst().orElseThrow(() -> new IllegalArgumentException(
                                tp + " 的生产者或事务起始位点无法核实，请刷新后重新排查"));
                starts.add(new PartitionStart(tp.topic(), tp.partition(), Long.toString(offset)));
            } catch (TopicAuthorizationException ex) {
                throw new IllegalArgumentException("核对事务起始位点需要 " + tp.topic() + " 的 READ 权限");
            }
        }
        starts.sort(Comparator.comparing(PartitionStart::topic).thenComparingInt(PartitionStart::partition));
        return new TerminationPreview(expected, ContextConfigHolder.CONTEXT_CONFIG.get().getClusterName(), starts);
    }

    @Override
    public TerminationResult terminate(TerminationRequest request) {
        if (request == null || request.preview() == null || request.preview().target() == null
                || request.confirmation() == null || !request.confirmation().equals(request.preview().target().transactionalId())) {
            throw new IllegalArgumentException("请输入完整且一致的事务 ID");
        }
        var expected = request.preview().target();
        var key = new TransactionKey(expected.clusterId(), expected.transactionalId());
        if (!terminating.add(key)) {
            throw new IllegalArgumentException("此事务正在终止，请勿重复提交");
        }
        try {
            return withAdminClient(admin -> {
                var current = inspect(admin, expected);
                if (!current.equals(request.preview())) {
                    throw new IllegalArgumentException("集群名称、事务分区或起始位点已变化，请重新排查");
                }
                // Kafka fences by transactional ID only. Recheck the coordinator after reading the partition leaders.
                var latest = checkTransaction(admin, expected);
                if (latest.topicPartitions().size() != current.partitions().size() || current.partitions().stream()
                        .anyMatch(p -> !latest.topicPartitions().contains(new TopicPartition(p.topic(), p.partition())))) {
                    throw new IllegalArgumentException("事务分区已变化，请重新排查");
                }
                return terminateAndReadBack(admin, expected.transactionalId());
            });
        } finally {
            terminating.remove(key);
        }
    }

    private TerminationResult terminateAndReadBack(Admin admin, String id) {
        try {
            await(admin.forceTerminateTransaction(id, withTimeoutMs(new TerminateTransactionOptions())).result());
        } catch (TransactionalIdAuthorizationException ex) {
            throw new IllegalArgumentException("终止事务需要该事务 ID 的 WRITE 权限");
        } catch (KafkaException ex) {
            throw new IllegalArgumentException(reason(ex) + "，终止结果未确认，请先刷新事务状态，勿重复提交");
        }
        try {
            var state = description(admin, id).state();
            String warning = state == TransactionState.EMPTY || state == TransactionState.COMPLETE_ABORT
                    ? null : "Kafka 已接受请求，此 ID 的当前状态仍需核实，请刷新后检查";
            return new TerminationResult(state.toString(), warning);
        } catch (KafkaException ex) {
            return new TerminationResult(null, "Kafka 已接受请求，回读状态失败（" + reason(ex) + "），请刷新后检查");
        }
    }

    @Override
    public List<Producer> activeProducers(String topic, int partition) {
        var tp = new TopicPartition(topic, partition);
        return withAdminClient(admin -> {
            var result = admin.describeProducers(List.of(tp), withTimeoutMs(new DescribeProducersOptions()));
            return await(result.partitionResult(tp)).activeProducers().stream()
                    .sorted(Comparator.comparingLong(ProducerState::producerId))
                    .map(TransactionServiceImpl::producer).toList();
        });
    }

    private static Producer producer(ProducerState state) {
        var epoch = state.coordinatorEpoch();
        var offset = state.currentTransactionStartOffset();
        return new Producer(Long.toString(state.producerId()), state.producerEpoch(),
                epoch.isPresent() ? epoch.getAsInt() : null, state.lastSequence(),
                state.lastTimestamp() < 0 ? null : state.lastTimestamp(),
                offset.isPresent() ? Long.toString(offset.getAsLong()) : null);
    }
}
