export interface QuorumReplica {
  id: number;
  role: string;
  directoryId: string | null;
  endpoints: string[];
  logEndOffset: string;
  lastFetch: number | null;
  lastCaughtUp: number | null;
}

export interface Quorum {
  leaderId: number;
  leaderEpoch: string;
  highWatermark: string;
  replicas: QuorumReplica[];
}

export interface EndpointInput {
  listener: string;
  host: string;
  port: string;
}

export interface ObserverMatch {
  status: 'MATCHED' | 'MISSING' | 'DIRECTORY_MISMATCH' | 'NODE_MISMATCH';
  logEndOffset: string | null;
  lag: string | null;
  lastFetch: number | null;
  lastCaughtUp: number | null;
}

export interface AddVoterPlan {
  planId: string;
  clusterId: string;
  kraftVersion: number;
  voterId: number;
  directoryId: string;
  endpoints: string[];
  currentVoterIds: number[];
  currentVoterCount: number;
  observer: ObserverMatch;
  warnings: string[];
}

export interface AddVoterReport {
  voterId: number;
  directoryId: string;
  endpoints: string[];
  accepted: boolean;
  error: string | null;
  readback: Quorum | null;
  voterPresent: boolean;
  directoryMatched: boolean;
  endpointsMatched: boolean;
  readbackError: string | null;
}

export interface RemoveVoterPlan {
  planId: string;
  clusterId: string;
  kraftVersion: number;
  voterId: number;
  directoryId: string;
  endpoints: string[];
  targetIsLeader: boolean;
  currentVoterIds: number[];
  remainingVoterIds: number[];
  currentVoterCount: number;
  remainingVoterCount: number;
  currentFaultTolerance: number;
  remainingFaultTolerance: number;
  warnings: string[];
}

export interface RemoveVoterReport {
  voterId: number;
  directoryId: string;
  accepted: boolean;
  error: string | null;
  readback: Quorum | null;
  voterRemoved: boolean;
  presentAsObserver: boolean;
  readbackError: string | null;
}

const LISTENER_RE = /^[A-Z0-9._-]+$/;
const VOTER_ID_RE = /^(?:0|[1-9][0-9]{0,9})$/;
const PORT_RE = /^[1-9][0-9]{0,4}$/;
const UUID_RE = /^[A-Za-z0-9_-]{22}$/;
const RESERVED_UUIDS = new Set(['AAAAAAAAAAAAAAAAAAAAAA', 'AAAAAAAAAAAAAAAAAAAAAQ']);
const MAX_INT = 2147483647;

export function defaultListenerName(quorum: Quorum | undefined): string {
  const voter = quorum?.replicas.find(r => r.role === 'Voter' && r.endpoints.length > 0);
  const first = voter?.endpoints[0];
  if (first) {
    const idx = first.indexOf('://');
    if (idx > 0) {
      return first.slice(0, idx);
    }
  }
  return 'CONTROLLER';
}

export function observerCandidates(quorum: Quorum | undefined): QuorumReplica[] {
  if (!quorum) {
    return [];
  }
  const voterIds = new Set(quorum.replicas.filter(r => r.role === 'Voter').map(r => r.id));
  return quorum.replicas.filter(r => r.role === 'Observer' && r.directoryId && !voterIds.has(r.id));
}

export function formatEndpoint(ep: EndpointInput): string {
  const host = ep.host.includes(':') ? `[${ep.host}]` : ep.host;
  return `${ep.listener}://${host}:${ep.port}`;
}

export function voterIdError(value: string, existingVoterIds: number[]): string {
  if (!value) {
    return '请填写节点 ID';
  }
  if (!VOTER_ID_RE.test(value) || Number(value) > MAX_INT) {
    return '节点 ID 须为 0 至 2147483647 之间的整数';
  }
  if (existingVoterIds.includes(Number(value))) {
    return `节点 ${value} 已在当前 Voter 列表中`;
  }
  return '';
}

export function directoryIdError(value: string, existingVoterDirs: string[]): string {
  if (!value) {
    return '请填写目录 ID';
  }
  if (value !== value.trim()) {
    return '目录 ID 不能包含首尾空格';
  }
  if (!UUID_RE.test(value)) {
    return '目录 ID 须为 22 位 Kafka Base64 UUID（取自 meta.properties）';
  }
  if (RESERVED_UUIDS.has(value)) {
    return '目录 ID 不能为保留值';
  }
  if (existingVoterDirs.includes(value)) {
    return '该目录 ID 已被现有 Voter 使用';
  }
  return '';
}

export function endpointError(ep: EndpointInput): string {
  if (!ep.listener) {
    return '请填写监听器名称';
  }
  if (ep.listener !== ep.listener.trim() || !LISTENER_RE.test(ep.listener)) {
    return '监听器名称须全部大写，仅含字母、数字、点、下划线或短横线';
  }
  if (!ep.host) {
    return '请填写监听主机';
  }
  if (ep.host !== ep.host.trim()) {
    return '监听主机不能包含首尾空格';
  }
  if (ep.host.includes('[') || ep.host.includes(']')) {
    return 'IPv6 主机无需包含方括号，例如 ::1';
  }
  if (/[\s/,@?#\\;]/.test(ep.host)) {
    return '监听主机包含非法字符';
  }
  if (ep.host === '0.0.0.0' || ep.host === '::' || /^0(?::0){7}$/.test(ep.host)) {
    return '监听主机不能为通配地址（如 0.0.0.0 或 ::）';
  }
  if (ep.host.includes(':') && ((ep.host.match(/:/g)?.length ?? 0) < 2 || !/^[0-9a-fA-F:.]+$/.test(ep.host))) {
    return '请勿在主机中附带端口，IPv6 地址无需方括号';
  }
  if (!ep.port || !PORT_RE.test(ep.port) || Number(ep.port) > 65535) {
    return '端口须为 1 至 65535 之间的整数';
  }
  return '';
}

export function matchVoterInQuorum(quorum: Quorum | null, voterId: number, directoryId: string, endpoints: string[]) {
  const voter = quorum?.replicas.find(r => r.role === 'Voter' && r.id === voterId) ?? null;
  const voterPresent = voter != null;
  const directoryMatched = voterPresent && voter.directoryId === directoryId;
  const expected = [...endpoints].sort();
  const actual = voter ? [...voter.endpoints].sort() : [];
  const endpointsMatched = voterPresent && expected.length === actual.length && expected.every((v, i) => v === actual[i]);
  return { voterPresent, directoryMatched, endpointsMatched };
}

export function matchRemovedVoter(quorum: Quorum | null, voterId: number, directoryId: string) {
  const voterRemoved = quorum != null && !quorum.replicas.some(r => r.role === 'Voter' && r.id === voterId);
  const presentAsObserver = quorum != null
    && quorum.replicas.some(r => r.role === 'Observer' && r.id === voterId && r.directoryId === directoryId);
  return { voterRemoved, presentAsObserver };
}
