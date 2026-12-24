package io.github.xxd763795151.kcu.service;

import java.util.List;

public interface BrokerAdminService {
    record RegisteredBroker(int id, String host, int port, String rack, boolean fenced, boolean controller) {}

    record BrokerSnapshot(String clusterId, boolean fencedBrokersSupported, List<RegisteredBroker> brokers) {}

    record UnregisterBrokerPreviewRequest(String connectionId, String brokerId) {}

    record AffectedPartition(String topic, int partition, boolean internal, boolean inIsr, boolean inElr,
                             boolean leader, boolean singleReplica, boolean soleCandidate,
                             boolean reassigning, List<Integer> replicas) {}

    record ReplicaCheck(String status, int visibleTopicCount, int inspectedTopicCount, int failedTopicCount,
                        int affectedTopicCount, int affectedPartitionCount, int isrPartitionCount,
                        int elrPartitionCount, int leaderPartitionCount, int singleReplicaPartitionCount,
                        int soleCandidatePartitionCount, int ongoingReassignmentCount,
                        List<AffectedPartition> samplePartitions, boolean truncated, String note) {}

    record UnregisterBrokerPlan(String planId, String clusterId, int brokerId, String host, Integer port, String rack,
                                boolean fencedBrokersSupported, boolean fencedConfirmed,
                                int onlineBrokerCount, int fencedBrokerCount,
                                boolean inQuorumVoters, ReplicaCheck replicaCheck,
                                boolean riskConfirmationRequired, List<String> warnings) {}

    record UnregisterBrokerRequest(String connectionId, String planId, String confirmation, boolean acknowledgeRisk) {}

    record UnregisterBrokerReport(int brokerId, String host, Integer port, String rack, boolean accepted,
                                  String error, BrokerSnapshot readback, boolean brokerUnregistered,
                                  boolean targetOnline, String readbackError) {}

    UnregisterBrokerPlan previewUnregisterBroker(UnregisterBrokerPreviewRequest request);

    UnregisterBrokerReport unregisterBroker(UnregisterBrokerRequest request);

    BrokerSnapshot verifyBrokers(String connectionId, String clusterId);
}
