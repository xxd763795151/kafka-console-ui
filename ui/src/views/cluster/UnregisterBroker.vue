<template>
  <a-modal :open="true" :width="760" centered :mask-closable="false" :closable="!busy" :keyboard="!busy"
    :title="modalTitle" :footer="null" @cancel="close">
    <p class="context">{{ clusterName }}（连接 ID {{ connectionId }}）</p>

    <template v-if="initialBrokerId != null && !plan && !done">
      <a-spin :spinning="busy" tip="正在核对目标 Broker 状态与分区副本分布...">
        <div v-if="busy" class="loading-box" />
        <a-alert v-else-if="previewError" type="error" show-icon message="无法执行注销核对" :description="previewError" />
      </a-spin>
    </template>

    <template v-else-if="!plan && !done">
      <p class="intro">
        注销退役 Broker 会调用 Kafka <code>unregisterBroker</code> 移除该节点在 KRaft 中的注册记录。仅允许注销已停止并进入<strong>已隔离（离线）</strong>状态的 Broker。
      </p>

      <a-alert v-if="!fencedBrokersSupported" type="info" show-icon
        message="当前集群不支持查询已隔离 Broker 列表（需要 DescribeCluster v2）"
        description="请手动输入已离线退役 Broker 的 ID 进行核对；提交前仍会校验该 ID 未处于在线状态。" />

      <div v-if="fencedCandidates.length" class="field">
        <label for="fenced-broker-select">从当前已隔离（离线）Broker 中选择</label>
        <a-select id="fenced-broker-select" v-model:value="selectedFenced" allow-clear style="width: 100%"
          placeholder="选择已隔离 Broker 以填入 Broker ID" :disabled="busy" @change="applyFenced">
          <a-select-option v-for="b in fencedCandidates" :key="b.id" :value="String(b.id)">
            Broker {{ b.id }} · {{ b.host }}:{{ b.port }}{{ b.rack ? '（机架 ' + b.rack + '）' : '' }}
          </a-select-option>
        </a-select>
      </div>
      <a-alert v-else-if="fencedBrokersSupported" type="info" show-icon
        message="当前集群未发现已隔离（离线）的 Broker"
        description="如需退役某个 Broker，请先使用副本重分配迁出该节点承载的全部分区副本并停止 Broker 进程，待其变为已隔离状态后刷新再执行注销。" />

      <div class="field">
        <label for="unregister-broker-id">目标 Broker ID</label>
        <a-input id="unregister-broker-id" v-model:value="brokerIdInput" inputmode="numeric" autocomplete="off"
          placeholder="例如 3" :disabled="busy" :status="brokerIdInput && brokerIdMsg ? 'error' : undefined"
          @change="previewError = ''" @press-enter="loadPreview" />
        <p v-if="brokerIdInput && brokerIdMsg" class="invalid" role="alert">{{ brokerIdMsg }}</p>
      </div>

      <a-alert v-if="previewError" type="error" show-icon message="无法执行注销核对" :description="previewError" />
    </template>

    <template v-else-if="plan && !done">
      <p>Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <dl class="summary">
        <div>
          <dt>目标 Broker ID</dt>
          <dd class="tag-line">
            <strong>{{ plan.brokerId }}</strong>
            <a-tag :color="plan.fencedConfirmed ? 'orange' : 'default'">
              {{ plan.fencedConfirmed ? '已隔离（离线）' : '离线状态未确认（旧版协议）' }}
            </a-tag>
            <a-tag v-if="plan.inQuorumVoters" color="purple">同时在 KRaft Voter 中</a-tag>
          </dd>
        </div>
        <div>
          <dt>节点地址 / 机架</dt>
          <dd>
            <code v-if="plan.host != null && plan.port != null">{{ plan.host }}:{{ plan.port }}</code>
            <template v-else>—</template>
            <span class="rack-meta"> · 机架：{{ plan.rack || '—' }}</span>
          </dd>
        </div>
        <div>
          <dt>当前注册 Broker</dt>
          <dd>在线 {{ plan.onlineBrokerCount }} 台 · 已隔离 {{ plan.fencedBrokerCount }} 台</dd>
        </div>
        <div>
          <dt>副本与重分配核查</dt>
          <dd class="tag-line">
            <a-tag :color="replicaStatusColor(plan.replicaCheck.status)">
              {{ replicaStatusLabel(plan.replicaCheck) }}
            </a-tag>
            <span class="check-meta">{{ replicaSummaryText(plan.replicaCheck) }}</span>
          </dd>
        </div>
      </dl>

      <div v-if="plan.replicaCheck.samplePartitions.length" class="affected-section">
        <div class="affected-header">
          <strong>受影响分区明细（共 {{ plan.replicaCheck.affectedPartitionCount }} 个分区，涉及 {{ plan.replicaCheck.affectedTopicCount }} 个 Topic）</strong>
          <span v-if="plan.replicaCheck.truncated" class="note">仅展示前 {{ plan.replicaCheck.samplePartitions.length }} 条</span>
        </div>
        <a-table size="small" :row-key="partitionRowKey" :pagination="false"
          :data-source="plan.replicaCheck.samplePartitions" :columns="partitionColumns"
          :scroll="{ x: 540, y: 210 }">
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'topic'">
              <code class="mono-cell">{{ record.topic }}</code>
              <a-tag v-if="record.internal" color="blue" class="inline-tag">内部</a-tag>
            </template>
            <div v-else-if="column.key === 'roles'" class="tags">
              <a-tag v-if="record.leader" color="red">Leader</a-tag>
              <a-tag v-if="record.inIsr" color="volcano">ISR</a-tag>
              <a-tag v-if="record.inElr" color="orange">ELR</a-tag>
              <a-tag v-if="record.singleReplica" color="red">单副本</a-tag>
              <a-tag v-if="record.soleCandidate" color="magenta">仅存候选</a-tag>
              <a-tag v-if="record.reassigning" color="gold">重分配中</a-tag>
              <a-tag v-if="!record.leader && !record.inIsr && !record.inElr && !record.singleReplica && !record.soleCandidate && !record.reassigning" color="default">副本</a-tag>
            </div>
            <code v-else-if="column.key === 'replicas'" class="mono-cell">
              {{ record.replicas.length ? record.replicas.join(', ') : '—' }}
            </code>
          </template>
        </a-table>
      </div>

      <a-alert type="warning" show-icon message="确认后将从 KRaft 元数据中注销该 Broker"
        description="unregisterBroker 仅移除 Broker 注册记录，不会修改分区副本分配，也不会自动清理 ELR 中的记录（若仍在 ISR 中会将其移出）。副本核查仅覆盖当前 Kafka 连接具有 DESCRIBE 权限的可见 Topic；如该 Broker 进程再次启动，会以新纪元重新注册。" />

      <a-alert v-if="plan.warnings.length" type="error" show-icon message="风险提示">
        <template #description>
          <ul class="warning-list">
            <li v-for="(item, idx) in plan.warnings" :key="idx">{{ item }}</li>
          </ul>
        </template>
      </a-alert>

      <div v-if="plan.riskConfirmationRequired" class="risk-ack">
        <a-checkbox v-model:checked="acknowledgeRisk" :disabled="busy">
          我已知晓上述未迁出副本、ELR、重分配或未完整核查的风险，仍确认注销 Broker {{ plan.brokerId }}
        </a-checkbox>
      </div>

      <label class="confirm-label" for="unregister-broker-confirmation">
        输入上方完整的 Kafka 集群 ID 确认注销 Broker {{ plan.brokerId }}
      </label>
      <a-input id="unregister-broker-confirmation" v-model:value="confirmation" :disabled="busy" autocomplete="off"
        @press-enter="submit" />
      <p class="note">本次核对结果最多保留 10 分钟，只能提交一次。</p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
    </template>

    <template v-else>
      <p v-if="plan">Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
      <a-alert v-else-if="report?.accepted" type="info" show-icon message="Kafka 已接受注销 Broker 请求" />
      <a-alert v-else type="error" show-icon message="Kafka 未确认注销 Broker 成功" :description="report?.error ?? undefined" />

      <div class="result-card">
        <div class="result-line">
          <span>
            目标 Broker <strong>{{ targetBrokerId }}</strong>
            <template v-if="targetAddress"> · <code>{{ targetAddress }}</code></template>
          </span>
          <div v-if="readback" class="tags">
            <a-tag v-if="matchState.targetOnline" color="red">已恢复在线</a-tag>
            <a-tag v-else-if="!matchState.verifiable" color="default">旧版协议无法核实已隔离列表</a-tag>
            <a-tag v-else :color="matchState.unregistered ? 'green' : 'orange'">
              {{ matchState.unregistered ? '已从注册列表移除' : '仍在注册列表中' }}
            </a-tag>
          </div>
        </div>
      </div>

      <a-alert v-if="readbackError" type="warning" show-icon message="未能确认实际集群 Broker 列表" :description="readbackError" />
      <a-alert v-else-if="readback && matchState.targetOnline" type="error" show-icon
        :message="'回读显示 Broker ' + targetBrokerId + ' 当前处于在线状态，可能已被重新启动并重新注册'" />
      <a-alert v-else-if="readback && matchState.unregistered" type="success" show-icon
        :message="'回读确认 Broker ' + targetBrokerId + ' 已从集群注册列表移除'" />
      <a-alert v-else-if="readback && !matchState.verifiable && report?.accepted" type="info" show-icon
        message="Kafka 已接受注销请求；当前集群不支持查询已隔离 Broker 列表，请确认离线节点已下线" />
      <a-alert v-else-if="readback && report?.accepted" type="warning" show-icon
        :message="'回读显示 Broker ' + targetBrokerId + ' 仍在注册列表中，请等待元数据同步后再次核对'" />
      <a-alert v-else-if="readback" type="info" show-icon
        :message="'已回读当前集群 Broker 列表，Broker ' + targetBrokerId + ' 仍在注册列表中'" />

      <p v-if="readback" class="note">
        回读状态：在线 Broker（{{ readbackOnlineIds }}） · 已隔离 Broker（{{ readbackFencedIds }}）
      </p>
    </template>

    <footer>
      <a-button v-if="initialBrokerId != null && !done && !plan && previewError" :loading="busy" @click="loadPreview">重试核对</a-button>
      <a-button v-if="initialBrokerId == null && plan && !done" :disabled="busy" @click="backToSelect">返回修改</a-button>
      <a-button v-if="done && !matchState.unregistered && plan?.clusterId && readback?.fencedBrokersSupported !== false"
        :loading="busy" @click="verify">再次核对</a-button>
      <a-button :disabled="busy" @click="close">{{ done || (initialBrokerId != null && !plan && previewError) ? '关闭' : '取消' }}</a-button>
      <a-button v-if="initialBrokerId == null && !plan && !done" type="primary" :loading="busy"
        :disabled="!canPreview" @click="loadPreview">
        下一步：核对注销信息
      </a-button>
      <a-button v-if="plan && !done" type="primary" danger :loading="busy"
        :disabled="!canSubmit" @click="submit">
        确认注销 Broker
      </a-button>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import {
  matchUnregisteredBroker,
  validateBrokerId,
  type AffectedPartition,
  type BrokerSnapshot,
  type RegisteredBroker,
  type ReplicaCheck,
  type UnregisterBrokerPlan,
  type UnregisterBrokerReport,
} from './brokers';

const props = defineProps<{
  initialBrokerId?: number | null;
  brokers: RegisteredBroker[];
  fencedBrokersSupported: boolean;
  connectionId: string;
  clusterName?: string;
}>();
const emit = defineEmits<{ close: []; readback: [snapshot: BrokerSnapshot] }>();

const busy = ref(false);
const done = ref(false);
const selectedFenced = ref<string | undefined>(undefined);
const brokerIdInput = ref(props.initialBrokerId != null ? String(props.initialBrokerId) : '');
const previewError = ref('');
const failure = ref('');
const confirmation = ref('');
const acknowledgeRisk = ref(false);
const plan = shallowRef<UnregisterBrokerPlan | null>(null);
const report = shallowRef<UnregisterBrokerReport | null>(null);
const readback = shallowRef<BrokerSnapshot | null>(null);
const readbackError = ref('');

const fencedCandidates = computed(() => props.brokers.filter(b => b.fenced));
const brokerIdMsg = computed(() => validateBrokerId(brokerIdInput.value));
const canPreview = computed(() => !busy.value && !brokerIdMsg.value);
const canSubmit = computed(() =>
  !busy.value
  && !!plan.value
  && confirmation.value === plan.value.clusterId
  && (!plan.value.riskConfirmationRequired || acknowledgeRisk.value),
);

const modalTitle = computed(() => {
  if (done.value) {
    return '注销退役 Broker 结果';
  }
  if (plan.value) {
    return '核对并确认注销退役 Broker';
  }
  return '注销退役 Broker';
});

const targetBrokerId = computed(() => plan.value?.brokerId ?? Number(brokerIdInput.value));
const targetAddress = computed(() => {
  const host = plan.value?.host ?? report.value?.host;
  const port = plan.value?.port ?? report.value?.port;
  return host != null && port != null ? `${host}:${port}` : '';
});

const matchState = computed(() => matchUnregisteredBroker(readback.value, targetBrokerId.value));

const readbackOnlineIds = computed(() => {
  if (!readback.value) {
    return '—';
  }
  const ids = readback.value.brokers.filter(b => !b.fenced).map(b => b.id);
  return ids.length ? ids.join('、') : '无';
});

const readbackFencedIds = computed(() => {
  if (!readback.value) {
    return '—';
  }
  if (!readback.value.fencedBrokersSupported) {
    return '集群未报告';
  }
  const ids = readback.value.brokers.filter(b => b.fenced).map(b => b.id);
  return ids.length ? ids.join('、') : '无';
});

const partitionColumns = [
  { title: 'Topic', key: 'topic', dataIndex: 'topic', width: 210 },
  { title: '分区', dataIndex: 'partition', width: 64 },
  { title: '状态 / 风险', key: 'roles', width: 170 },
  { title: '副本分布', key: 'replicas', width: 104 },
];

const partitionRowKey = (record: AffectedPartition) => `${record.topic}#${record.partition}`;

function replicaStatusColor(status: ReplicaCheck['status']): string {
  if (status === 'CLEAR') {
    return 'green';
  }
  if (status === 'HAS_REPLICAS' || status === 'FAILED') {
    return 'red';
  }
  return 'orange';
}

function replicaStatusLabel(check: ReplicaCheck): string {
  if (check.status === 'CLEAR') {
    return '未发现可见副本';
  }
  if (check.status === 'HAS_REPLICAS') {
    return `仍承载 ${check.affectedPartitionCount} 个分区副本`;
  }
  if (check.status === 'PARTIAL') {
    return '副本核查不完整';
  }
  return '副本核查失败';
}

function replicaSummaryText(check: ReplicaCheck): string {
  if (check.status === 'CLEAR') {
    return `已核对 ${check.inspectedTopicCount} 个可见 Topic，无进行中重分配`;
  }
  if (check.status === 'HAS_REPLICAS') {
    const parts = [
      `Topic ${check.affectedTopicCount}`,
      `ISR ${check.isrPartitionCount}`,
      `ELR ${check.elrPartitionCount}`,
    ];
    if (check.singleReplicaPartitionCount > 0) {
      parts.push(`单副本 ${check.singleReplicaPartitionCount}`);
    }
    if (check.soleCandidatePartitionCount > 0) {
      parts.push(`仅存候选 ${check.soleCandidatePartitionCount}`);
    }
    if (check.ongoingReassignmentCount > 0) {
      parts.push(`重分配中 ${check.ongoingReassignmentCount}`);
    }
    return parts.join(' · ');
  }
  return check.note ?? `已核对 ${check.inspectedTopicCount}/${check.visibleTopicCount} 个可见 Topic`;
}

function applyFenced(value: string | undefined) {
  brokerIdInput.value = value ?? '';
  previewError.value = '';
}

function backToSelect() {
  if (busy.value) {
    return;
  }
  plan.value = null;
  confirmation.value = '';
  acknowledgeRisk.value = false;
  failure.value = '';
  previewError.value = '';
}

const sameCluster = () => !!props.connectionId && props.connectionId === String(getClusterInfo()?.id);
const switched = '集群连接已变化，请刷新页面后重新核对';

async function loadPreview() {
  if (busy.value || brokerIdMsg.value) {
    return;
  }
  if (!sameCluster()) {
    previewError.value = switched;
    return;
  }
  busy.value = true;
  previewError.value = '';
  failure.value = '';
  try {
    const response = await request<unknown, { code: number; data: UnregisterBrokerPlan; msg: string }>({
      ...DiagnosticsApi.previewUnregisterBroker,
      data: {
        connectionId: props.connectionId,
        brokerId: brokerIdInput.value,
      },
    });
    if (!sameCluster()) {
      previewError.value = switched;
    } else if (response.code === 0) {
      plan.value = response.data;
      confirmation.value = '';
      acknowledgeRisk.value = false;
    } else {
      previewError.value = response.msg;
    }
  } catch {
    previewError.value = '核对失败，请检查连接或访问权限';
  } finally {
    busy.value = false;
  }
}

async function submit() {
  if (!canSubmit.value || done.value || !plan.value) {
    return;
  }
  busy.value = true;
  failure.value = '';
  try {
    if (!sameCluster()) {
      failure.value = switched;
      return;
    }
    const response = await request<unknown, { code: number; data: UnregisterBrokerReport; msg: string }>({
      ...DiagnosticsApi.unregisterBroker,
      data: {
        connectionId: props.connectionId,
        planId: plan.value.planId,
        confirmation: confirmation.value,
        acknowledgeRisk: acknowledgeRisk.value,
      },
    });
    if (!sameCluster()) {
      failure.value = switched;
    } else if (response.code === 0) {
      report.value = response.data;
      readbackError.value = response.data.readbackError ?? '';
      if (response.data.readback) {
        readback.value = response.data.readback;
        emit('readback', response.data.readback);
      }
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '未收到注销 Broker 结果，请先核对集群 Broker 列表，勿重复提交';
  } finally {
    done.value = true;
    busy.value = false;
  }
}

async function verify() {
  if (busy.value || !done.value || !plan.value?.clusterId) {
    return;
  }
  busy.value = true;
  readbackError.value = '';
  readback.value = null;
  try {
    if (!sameCluster()) {
      readbackError.value = switched;
      return;
    }
    const response = await request<unknown, { code: number; data: BrokerSnapshot; msg: string }>({
      ...DiagnosticsApi.verifyBrokers,
      params: { connectionId: props.connectionId, clusterId: plan.value.clusterId },
    });
    if (!sameCluster()) {
      readbackError.value = switched;
    } else if (response.code === 0) {
      readback.value = response.data;
      emit('readback', response.data);
    } else {
      readbackError.value = response.msg;
    }
  } catch {
    readbackError.value = '未能回读集群 Broker 列表，请检查连接或访问权限';
  } finally {
    busy.value = false;
  }
}

function close() {
  if (!busy.value) {
    emit('close');
  }
}

onMounted(() => {
  if (props.initialBrokerId != null) {
    loadPreview();
  }
});
</script>

<style scoped>
.context, .intro, .note, .summary dt, .rack-meta, .check-meta { color: var(--console-text-secondary); }
.context { margin: 0 0 10px; font-weight: 500; }
.intro { margin: 0 0 12px; font-size: 13px; line-height: 1.6; }
.loading-box { height: 96px; }
.field { margin-top: 12px; }
.field label { display: block; margin-bottom: 6px; font-weight: 500; color: var(--console-text-primary); }
.invalid { margin: 4px 0 0; color: var(--console-danger); font-size: 13px; }
.confirm-label { display: block; margin: 14px 0 6px; font-weight: 500; color: var(--console-text-primary); }
.note { margin: 6px 0 0; font-size: 13px; }
.id { user-select: all; }
.summary {
  display: grid;
  gap: 8px;
  margin: 12px 0;
  padding: 12px 14px;
  border: 1px solid var(--console-border-subtle);
  border-radius: 8px;
  background: var(--console-bg-soft);
}
.summary div {
  display: grid;
  grid-template-columns: 120px minmax(0, 1fr);
  gap: 8px;
  align-items: baseline;
}
.summary dd { margin: 0; color: var(--console-text-primary); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.tag-line { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; }
.affected-section { margin: 12px 0; }
.affected-header {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: baseline;
  gap: 6px;
  margin-bottom: 8px;
  color: var(--console-text-primary);
  font-size: 13px;
}
.mono-cell { font: 12px ui-monospace, Consolas, monospace; overflow-wrap: anywhere; }
.inline-tag { margin-left: 6px; }
.warning-list { margin: 0; padding-left: 18px; }
.warning-list li + li { margin-top: 4px; }
.risk-ack {
  margin-top: 12px;
  padding: 10px 12px;
  border: 1px solid var(--console-danger-border);
  border-radius: 6px;
  background: var(--console-danger-bg);
}
.result-card {
  margin-top: 12px;
  padding: 12px 14px;
  border: 1px solid var(--console-border-subtle);
  border-radius: 8px;
  background: var(--console-bg-muted);
}
.result-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.tags { display: flex; flex-wrap: wrap; gap: 4px; }
.ant-alert { margin-top: 10px; overflow-wrap: anywhere; }
code { overflow-wrap: anywhere; font-size: 13px; }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 18px; }
@media (max-width: 640px) {
  .summary div { grid-template-columns: minmax(0, 1fr); }
}
</style>
