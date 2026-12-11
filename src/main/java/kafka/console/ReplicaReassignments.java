package kafka.console;

import com.xuxd.kafka.console.beans.ReplicaAssignment;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AlterConfigOp;
import org.apache.kafka.clients.admin.AlterReplicaLogDirsOptions;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.NewPartitionReassignment;
import org.apache.kafka.common.DirectoryId;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.Node;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.TopicPartitionInfo;
import org.apache.kafka.common.TopicPartitionReplica;
import org.apache.kafka.common.Uuid;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.ReplicaNotAvailableException;
import org.apache.kafka.metadata.placement.ClusterDescriber;
import org.apache.kafka.metadata.placement.PlacementSpec;
import org.apache.kafka.metadata.placement.StripedReplicaPlacer;
import org.apache.kafka.metadata.placement.UsableBroker;
import org.apache.kafka.server.config.QuotaConfig;

import java.util.*;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;

/** Kafka operations behind the replica assignment and replication throttle pages. */
public final class ReplicaReassignments {
    private ReplicaReassignments() {}

    public static ReplicaAssignment current(Admin admin, String topic) throws Exception {
        List<ReplicaAssignment.Partition> rows = new ArrayList<>();
        for (TopicPartitionInfo info : admin.describeTopics(List.of(topic)).topicNameValues().get(topic).get().partitions()) {
            ReplicaAssignment.Partition row = new ReplicaAssignment.Partition();
            row.setTopic(topic);
            row.setPartition(info.partition());
            row.setReplicas(info.replicas().stream().map(Node::id).toList());
            rows.add(row);
        }
        rows.sort(Comparator.comparingInt(ReplicaAssignment.Partition::getPartition));
        ReplicaAssignment result = new ReplicaAssignment();
        result.setPartitions(rows);
        return result;
    }

    public static Map<TopicPartition, List<Integer>> propose(Admin admin, String topic, List<Integer> brokerIds) throws Exception {
        List<UsableBroker> brokers = admin.describeCluster().nodes().get().stream()
            .filter(n -> brokerIds.contains(n.id()))
            .map(n -> new UsableBroker(n.id(), Optional.ofNullable(n.rack()), false)).toList();
        if (brokers.isEmpty() || brokers.size() != brokerIds.size()) {
            throw new IllegalArgumentException("Select distinct, available brokers");
        }
        long withRack = brokers.stream().filter(b -> b.rack().isPresent()).count();
        if (withRack != 0 && withRack != brokers.size()) {
            throw new IllegalArgumentException("Rack information is missing on some selected brokers");
        }
        ClusterDescriber cluster = new ClusterDescriber() {
            public Iterator<UsableBroker> usableBrokers() { return brokers.iterator(); }
            public Uuid defaultDir(int brokerId) { return DirectoryId.MIGRATING; }
        };
        var partitions = current(admin, topic).getPartitions();
        // Preserve each partition's replication factor even during a partial factor change.
        var byFactor = partitions.stream().collect(Collectors.groupingBy(p -> p.getReplicas().size()));
        var placer = new StripedReplicaPlacer(new Random());
        Map<TopicPartition, List<Integer>> proposed = new LinkedHashMap<>();
        for (var group : byFactor.entrySet()) {
            var rows = group.getValue();
            var spec = new PlacementSpec(0, rows.size(), group.getKey().shortValue());
            var assignments = placer.place(spec, cluster).assignments();
            for (int i = 0; i < rows.size(); i++) {
                proposed.put(new TopicPartition(topic, rows.get(i).getPartition()), assignments.get(i).replicas());
            }
        }
        return proposed;
    }

    public static void execute(Admin admin, ReplicaAssignment plan, int timeoutMs) throws Exception {
        if (plan.getVersion() != 1 || plan.getPartitions() == null || plan.getPartitions().isEmpty()) {
            throw new IllegalArgumentException("Expected a version 1 assignment with partitions");
        }
        if (!admin.listPartitionReassignments().reassignments().get().isEmpty()) {
            throw new IllegalStateException("Cannot execute because there is an existing partition assignment");
        }
        var brokerIds = admin.describeCluster().nodes().get().stream().map(Node::id).collect(Collectors.toSet());
        Map<TopicPartition, Optional<NewPartitionReassignment>> changes = new LinkedHashMap<>();
        Map<TopicPartitionReplica, String> directories = new HashMap<>();
        for (var row : plan.getPartitions()) {
            TopicPartition tp = new TopicPartition(row.getTopic(), row.getPartition());
            var replicas = row.getReplicas();
            if (replicas == null || replicas.isEmpty() || !brokerIds.containsAll(replicas)
                    || new HashSet<>(replicas).size() != replicas.size() || changes.containsKey(tp)) {
                throw new IllegalArgumentException("Invalid replica assignment for " + tp);
            }
            changes.put(tp, Optional.of(new NewPartitionReassignment(replicas)));
            var dirs = row.getLogDirs();
            if (dirs != null) {
                if (dirs.size() != replicas.size()) {
                    throw new IllegalArgumentException("log_dirs must match replicas for " + tp);
                }
                for (int i = 0; i < dirs.size(); i++) {
                    String dir = dirs.get(i);
                    if (dir == null || dir.isBlank()) {
                        throw new IllegalArgumentException("Empty log directory for " + tp);
                    }
                    if (!dir.equals("any")) {
                        directories.put(new TopicPartitionReplica(tp.topic(), tp.partition(), replicas.get(i)), dir);
                    }
                }
            }
        }
        var topics = changes.keySet().stream().map(TopicPartition::topic).collect(Collectors.toSet());
        var descriptions = admin.describeTopics(topics).allTopicNames().get();
        Map<TopicPartition, List<Integer>> sources = new HashMap<>();
        descriptions.forEach((topic, description) -> description.partitions().forEach(p ->
            sources.put(new TopicPartition(topic, p.partition()), p.replicas().stream().map(Node::id).toList())));
        if (!sources.keySet().containsAll(changes.keySet())) {
            throw new IllegalArgumentException("Unknown partition in assignment");
        }
        if (plan.getInterBrokerThrottle() >= 0) {
            // The UI toggles topic participation here. The operations page owns broker throughput limits.
            Map<String, Set<String>> leaders = new HashMap<>();
            Map<String, Set<String>> followers = new HashMap<>();
            changes.forEach((tp, target) -> {
                var existing = sources.get(tp);
                var leader = leaders.computeIfAbsent(tp.topic(), k -> new TreeSet<>());
                var follower = followers.computeIfAbsent(tp.topic(), k -> new TreeSet<>());
                existing.forEach(id -> leader.add(tp.partition() + ":" + id));
                target.orElseThrow().targetReplicas().stream().filter(id -> !existing.contains(id))
                    .forEach(id -> follower.add(tp.partition() + ":" + id));
            });
            for (String topic : topics) {
                topicThrottle(admin, topic, String.join(",", leaders.get(topic)), String.join(",", followers.get(topic)));
            }
        }
        var failures = partitionErrors(admin.alterPartitionReassignments(changes).values());
        directories.keySet().removeIf(replica -> failures.containsKey(new TopicPartition(replica.topic(), replica.partition())));
        if (!directories.isEmpty()) {
            try {
                moveDirectories(admin, directories, timeoutMs);
            } catch (ExecutionException | TimeoutException e) {
                throw new IllegalStateException("Log directory moves pending: " + directories +
                    "; partition reassignment failures: " + failures + "; " + e.getMessage(), e);
            }
        }
        if (!failures.isEmpty()) {
            throw new IllegalStateException("Partition reassignment failed: " + failures);
        }
    }

    private static void moveDirectories(Admin admin, Map<TopicPartitionReplica, String> pending, int timeoutMs) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        while (!pending.isEmpty()) {
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining <= 0) {
                throw new TimeoutException("Log directory moves still pending: " + pending.keySet());
            }
            var result = admin.alterReplicaLogDirs(Map.copyOf(pending), new AlterReplicaLogDirsOptions().timeoutMs((int) remaining));
            for (var entry : result.values().entrySet()) {
                try {
                    entry.getValue().get();
                    pending.remove(entry.getKey());
                } catch (ExecutionException e) {
                    // A newly assigned replica may not exist on its destination broker yet.
                    if (!(e.getCause() instanceof ReplicaNotAvailableException)) {
                        throw e;
                    }
                }
            }
            if (!pending.isEmpty()) {
                Thread.sleep(Math.min(100, remaining));
            }
        }
    }

    public static Map<TopicPartition, Throwable> cancel(Admin admin, Set<TopicPartition> partitions) throws InterruptedException {
        Map<TopicPartition, Optional<NewPartitionReassignment>> changes = new HashMap<>();
        partitions.forEach(tp -> changes.put(tp, Optional.empty()));
        return partitionErrors(admin.alterPartitionReassignments(changes).values());
    }

    private static Map<TopicPartition, Throwable> partitionErrors(Map<TopicPartition, KafkaFuture<Void>> results) throws InterruptedException {
        Map<TopicPartition, Throwable> errors = new LinkedHashMap<>();
        for (var entry : results.entrySet()) {
            try {
                entry.getValue().get();
            } catch (ExecutionException e) {
                errors.put(entry.getKey(), e.getCause());
            }
        }
        return errors;
    }

    public static void brokerThrottle(Admin admin, Set<Integer> brokers, String rate) throws Exception {
        List<AlterConfigOp> ops = new ArrayList<>(List.of(
            configOp(QuotaConfig.LEADER_REPLICATION_THROTTLED_RATE_CONFIG, rate),
            configOp(QuotaConfig.FOLLOWER_REPLICATION_THROTTLED_RATE_CONFIG, rate)));
        if (rate == null) {
            ops.add(configOp(QuotaConfig.REPLICA_ALTER_LOG_DIRS_IO_MAX_BYTES_PER_SECOND_CONFIG, null));
        }
        Map<ConfigResource, Collection<AlterConfigOp>> updates = new HashMap<>();
        brokers.forEach(id -> updates.put(new ConfigResource(ConfigResource.Type.BROKER, id.toString()), ops));
        admin.incrementalAlterConfigs(updates).all().get();
    }

    public static void topicThrottle(Admin admin, String topic, String leaders, String followers) throws Exception {
        admin.incrementalAlterConfigs(Map.of(new ConfigResource(ConfigResource.Type.TOPIC, topic), List.of(
            configOp(QuotaConfig.LEADER_REPLICATION_THROTTLED_REPLICAS_CONFIG, leaders),
            configOp(QuotaConfig.FOLLOWER_REPLICATION_THROTTLED_REPLICAS_CONFIG, followers)))).all().get();
    }

    private static AlterConfigOp configOp(String key, String value) {
        return new AlterConfigOp(new ConfigEntry(key, value), value == null ? AlterConfigOp.OpType.DELETE : AlterConfigOp.OpType.SET);
    }
}
