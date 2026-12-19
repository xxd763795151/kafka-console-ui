export interface RegisteredBroker {
  id: number;
  host: string;
  port: number;
  rack?: string | null;
  fenced: boolean;
  controller: boolean;
}

export interface BrokerSnapshot {
  clusterId: string;
  fencedBrokersSupported: boolean;
  brokers: RegisteredBroker[];
}

export interface AffectedPartition {
  topic: string;
  partition: number;
  internal: boolean;
  inIsr: boolean;
  inElr: boolean;
  leader: boolean;
  singleReplica: boolean;
  soleCandidate: boolean;
  reassigning: boolean;
  replicas: number[];
}

export interface ReplicaCheck {
  status: 'CLEAR' | 'HAS_REPLICAS' | 'PARTIAL' | 'FAILED';
  visibleTopicCount: number;
  inspectedTopicCount: number;
  failedTopicCount: number;
  affectedTopicCount: number;
  affectedPartitionCount: number;
  isrPartitionCount: number;
  elrPartitionCount: number;
  leaderPartitionCount: number;
  singleReplicaPartitionCount: number;
  soleCandidatePartitionCount: number;
  ongoingReassignmentCount: number;
  samplePartitions: AffectedPartition[];
  truncated: boolean;
  note: string | null;
}

export interface UnregisterBrokerPlan {
  planId: string;
  clusterId: string;
  brokerId: number;
  host: string | null;
  port: number | null;
  rack: string | null;
  fencedBrokersSupported: boolean;
  fencedConfirmed: boolean;
  onlineBrokerCount: number;
  fencedBrokerCount: number;
  inQuorumVoters: boolean;
  replicaCheck: ReplicaCheck;
  riskConfirmationRequired: boolean;
  warnings: string[];
}

export interface UnregisterBrokerReport {
  brokerId: number;
  host: string | null;
  port: number | null;
  rack: string | null;
  accepted: boolean;
  error: string | null;
  readback: BrokerSnapshot | null;
  brokerUnregistered: boolean;
  targetOnline: boolean;
  readbackError: string | null;
}

const INT_ID = /^(0|[1-9][0-9]{0,9})$/;
const MAX_INT = 2147483647;

export function validateBrokerId(value: string): string | null {
  if (!value) {
    return '请填写 Broker ID';
  }
  if (!INT_ID.test(value) || Number(value) > MAX_INT) {
    return 'Broker ID 须为非负整数';
  }
  return null;
}

export function matchUnregisteredBroker(
  readback: BrokerSnapshot | null,
  brokerId: number,
): { unregistered: boolean; targetOnline: boolean; verifiable: boolean } {
  if (!readback) {
    return { unregistered: false, targetOnline: false, verifiable: false };
  }
  const match = readback.brokers.find(b => b.id === brokerId);
  if (!readback.fencedBrokersSupported) {
    return { unregistered: false, targetOnline: !!match && !match.fenced, verifiable: false };
  }
  return {
    unregistered: !match,
    targetOnline: !!match && !match.fenced,
    verifiable: true,
  };
}
