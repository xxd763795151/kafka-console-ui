<template>
  <a-modal :open="true" :width="740" centered :mask-closable="false" :closable="!busy" :keyboard="!busy"
    :title="done ? '增加 Voter 结果' : plan ? '核对并确认增加 Voter' : '动态仲裁增加 Voter'" :footer="null" @cancel="close">
    <p class="context">{{ clusterName }}（连接 ID {{ connectionId }}）</p>

    <template v-if="!plan && !done">
      <a-alert v-if="knownKraftLevel != null && knownKraftLevel < 1" type="warning" show-icon
        :message="'当前面板显示 kraft.version 为 ' + knownKraftLevel + '（静态仲裁），动态仲裁需要 kraft.version ≥ 1。'"
        description="若刚完成特性升级，可继续核对以读取最新生效级别。" />
      <a-alert v-if="snapshot.leaderId < 0" type="warning" show-icon message="当前仲裁无 Leader，暂时无法增加 Voter。" />
      <p class="intro">
        先以 <code>--no-initial-controllers</code> 格式化并启动新 Controller，使其连接到现有仲裁并追平 Leader，再填写该节点的 ID、目录 ID（取自 <code>meta.properties</code> 的 <code>directory.id</code>）及 Controller 监听地址。
      </p>

      <div v-if="candidates.length" class="field">
        <label for="observer-quick-fill">从当前 Observer 快速填入（可选）</label>
        <a-select id="observer-quick-fill" v-model:value="selectedObserver" allow-clear style="width: 100%"
          placeholder="选择 Observer 以填入节点 ID 和目录 ID" :disabled="busy" @change="applyObserver">
          <a-select-option v-for="obs in candidates" :key="obs.id + ':' + obs.directoryId"
            :value="obs.id + ':' + obs.directoryId">
            节点 {{ obs.id }} · {{ obs.directoryId }}（LEO {{ obs.logEndOffset }}）
          </a-select-option>
        </a-select>
        <p class="note">Broker 和尚未加入仲裁的新 Controller 均显示为 Observer，请确认所选节点为 Controller 并手动填写其监听地址。</p>
      </div>

      <div class="identity-grid">
        <div class="field">
          <label for="voter-id-input">节点 ID</label>
          <a-input id="voter-id-input" v-model:value="voterId" inputmode="numeric" autocomplete="off"
            placeholder="例如 2" :disabled="busy" :status="voterId && voterIdMsg ? 'error' : undefined"
            @change="failure = ''" />
          <p v-if="voterId && voterIdMsg" class="invalid" role="alert">{{ voterIdMsg }}</p>
        </div>
        <div class="field">
          <label for="directory-id-input">目录 ID</label>
          <a-input id="directory-id-input" v-model:value="directoryId" autocomplete="off"
            placeholder="22 位 Kafka UUID，例如 3Db5QLSqSZieL3rJBUUegA" :disabled="busy"
            :status="directoryId && directoryIdMsg ? 'error' : undefined" @change="failure = ''" />
          <p v-if="directoryId && directoryIdMsg" class="invalid" role="alert">{{ directoryIdMsg }}</p>
        </div>
      </div>

      <div class="field">
        <div class="endpoints-header">
          <span>Controller 监听地址</span>
          <a-button size="small" :disabled="busy || endpoints.length >= 32" @click="addEndpoint">添加监听器</a-button>
        </div>
        <div v-for="(ep, idx) in endpoints" :key="idx" class="endpoint-item">
          <div class="endpoint-row">
            <a-input v-model:value="ep.listener" autocomplete="off" placeholder="监听器名称（如 CONTROLLER）"
              :aria-label="'监听器名称 ' + (idx + 1)" :disabled="busy" @change="failure = ''" />
            <a-input v-model:value="ep.host" autocomplete="off" placeholder="主机（如 127.0.0.1 或 ::1）"
              :aria-label="'监听主机 ' + (idx + 1)" :disabled="busy" @change="failure = ''" />
            <a-input v-model:value="ep.port" inputmode="numeric" autocomplete="off" placeholder="端口"
              :aria-label="'监听端口 ' + (idx + 1)" :disabled="busy" @change="failure = ''" />
            <a-button v-if="endpoints.length > 1" size="small" :disabled="busy" @click="removeEndpoint(idx)">移除</a-button>
          </div>
          <p v-if="rowError(ep)" class="invalid" role="alert">{{ rowError(ep) }}</p>
          <p v-else-if="ep.listener && ep.host && ep.port" class="preview">
            目标端点：<code>{{ formatEndpoint(ep) }}</code>
          </p>
        </div>
        <p v-if="duplicateEndpointMsg" class="invalid" role="alert">{{ duplicateEndpointMsg }}</p>
        <p class="note">监听器名称须全部大写，且须包含当前仲裁 Leader 使用的 Controller 监听器；IPv6 主机无需方括号。</p>
      </div>
    </template>

    <template v-else-if="plan && !done">
      <p>Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <dl class="summary">
        <div><dt>kraft.version</dt><dd>{{ plan.kraftVersion }}</dd></div>
        <div><dt>Voter 数量</dt><dd>{{ plan.currentVoterCount }} → {{ plan.currentVoterCount + 1 }}（当前：{{ plan.currentVoterIds.join('、') }}）</dd></div>
        <div><dt>目标节点 ID</dt><dd>{{ plan.voterId }}</dd></div>
        <div><dt>目标目录 ID</dt><dd><code>{{ plan.directoryId }}</code></dd></div>
        <div>
          <dt>目标监听地址</dt>
          <dd class="endpoint-list">
            <code v-for="ep in plan.endpoints" :key="ep">{{ ep }}</code>
          </dd>
        </div>
        <div><dt>Observer 状态</dt><dd>{{ observerSummary(plan) }}</dd></div>
      </dl>
      <a-alert type="warning" show-icon message="确认后将把该 Controller 正式加入 KRaft 仲裁投票成员"
        description="仲裁成员变更会影响多数派容错计算。加入成功后，请记得同步更新各 Broker 与 Controller 的 controller.quorum.bootstrap.servers 配置。" />
      <a-alert v-if="plan.warnings.length" type="warning" show-icon message="核对提示">
        <template #description>
          <ul class="warning-list">
            <li v-for="(item, idx) in plan.warnings" :key="idx">{{ item }}</li>
          </ul>
        </template>
      </a-alert>
      <label class="confirm-label" for="add-voter-confirmation">输入上方完整的 Kafka 集群 ID 确认增加 Voter</label>
      <a-input id="add-voter-confirmation" v-model:value="confirmation" :disabled="busy" autocomplete="off"
        @press-enter="submit" />
      <p class="note">本次核对结果最多保留 10 分钟，只能提交一次。</p>
    </template>

    <template v-else>
      <p v-if="plan">Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
      <a-alert v-else-if="report?.accepted" type="info" show-icon message="Kafka 已接受增加 Voter 请求" />
      <a-alert v-else type="error" show-icon message="Kafka 未确认增加 Voter 成功" :description="report?.error ?? undefined" />

      <div v-if="targetSummary" class="result-card">
        <div class="result-line">
          <span>目标节点 <strong>{{ targetSummary.voterId }}</strong> · <code>{{ targetSummary.directoryId }}</code></span>
          <div v-if="readback" class="tags">
            <a-tag :color="matchState.voterPresent ? 'green' : 'orange'">
              Voter {{ matchState.voterPresent ? '已加入' : '未加入' }}
            </a-tag>
            <a-tag :color="matchState.directoryMatched ? 'green' : 'orange'">
              目录 ID {{ matchState.directoryMatched ? '一致' : '不一致' }}
            </a-tag>
            <a-tag :color="matchState.endpointsMatched ? 'green' : 'orange'">
              监听地址 {{ matchState.endpointsMatched ? '一致' : '不一致' }}
            </a-tag>
          </div>
        </div>
        <div class="endpoint-list">
          <code v-for="ep in targetSummary.endpoints" :key="ep">{{ ep }}</code>
        </div>
      </div>

      <a-alert v-if="readbackError" type="warning" show-icon message="未能确认实际仲裁成员" :description="readbackError" />
      <a-alert v-else-if="readback && verified" type="success" show-icon
        message="回读确认目标节点已加入 Voter，目录 ID 与监听地址一致" />
      <a-alert v-else-if="readback && report?.accepted" type="warning" show-icon
        message="回读的仲裁成员尚未完全匹配，请等待元数据同步后再次核对" />
      <a-alert v-else-if="readback" type="info" show-icon message="已回读当前仲裁成员，目标节点未加入 Voter" />

      <p v-if="readback" class="note">
        回读状态：Leader ID {{ readback.leaderId < 0 ? '无 Leader' : readback.leaderId }} ·
        Leader Epoch {{ readback.leaderEpoch }} ·
        当前 Voter：{{ readbackVoterIds }}
      </p>
    </template>

    <a-alert v-if="failure && !done" type="error" show-icon :message="failure" />

    <footer>
      <a-button v-if="plan && !done" :disabled="busy" @click="backToForm">返回修改</a-button>
      <a-button v-if="done && !verified && plan?.clusterId" :loading="busy" @click="verify">再次核对</a-button>
      <a-button :disabled="busy" @click="close">{{ done ? '关闭' : '取消' }}</a-button>
      <a-button v-if="!plan && !done" type="primary" :loading="busy" :disabled="!canPreview" @click="preview">
        下一步：核对参数
      </a-button>
      <a-button v-if="plan && !done" type="primary" danger :loading="busy"
        :disabled="confirmation !== plan.clusterId" @click="submit">
        确认增加 Voter
      </a-button>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, reactive, ref, shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import type { Features } from './features';
import {
  defaultListenerName,
  directoryIdError,
  endpointError,
  formatEndpoint,
  matchVoterInQuorum,
  observerCandidates,
  voterIdError,
  type AddVoterPlan,
  type AddVoterReport,
  type EndpointInput,
  type Quorum,
} from './quorum';

const props = defineProps<{
  quorum: Quorum;
  features?: Features;
  connectionId: string;
  clusterName?: string;
}>();
const emit = defineEmits<{ close: []; readback: [quorum: Quorum] }>();

const snapshot = props.quorum;
const existingVoterIds = snapshot.replicas.filter(r => r.role === 'Voter').map(r => r.id);
const existingVoterDirs = snapshot.replicas
  .filter(r => r.role === 'Voter' && r.directoryId)
  .map(r => r.directoryId as string);
const candidates = observerCandidates(snapshot);

const knownKraftLevel = computed(() => {
  if (!props.features || props.features.epoch == null) {
    return null;
  }
  const feature = props.features.features.find(f => f.name === 'kraft.version');
  return feature?.finalizedMax ?? 0;
});

const selectedObserver = ref<string | undefined>(undefined);
const voterId = ref('');
const directoryId = ref('');
const endpoints = reactive<EndpointInput[]>([
  { listener: defaultListenerName(snapshot), host: '', port: '' },
]);
const confirmation = ref('');
const busy = ref(false);
const done = ref(false);
const failure = ref('');
const plan = shallowRef<AddVoterPlan | null>(null);
const report = shallowRef<AddVoterReport | null>(null);
const readback = shallowRef<Quorum | null>(null);
const readbackError = ref('');

const voterIdMsg = computed(() => voterIdError(voterId.value, existingVoterIds));
const directoryIdMsg = computed(() => directoryIdError(directoryId.value, existingVoterDirs));

function rowError(ep: EndpointInput) {
  if (!ep.listener && !ep.host && !ep.port) {
    return '';
  }
  if (!ep.host && !ep.port && ep.listener === defaultListenerName(snapshot)) {
    return '';
  }
  return endpointError(ep);
}

const duplicateEndpointMsg = computed(() => {
  const listeners = new Set<string>();
  const hostPorts = new Set<string>();
  for (const ep of endpoints) {
    if (endpointError(ep)) {
      continue;
    }
    if (listeners.has(ep.listener)) {
      return `监听器名称 ${ep.listener} 不能重复`;
    }
    listeners.add(ep.listener);
    const key = `${ep.host.toLowerCase()}\0${ep.port}`;
    if (hostPorts.has(key)) {
      return `监听地址 ${ep.host.includes(':') ? `[${ep.host}]` : ep.host}:${ep.port} 不能重复`;
    }
    hostPorts.add(key);
  }
  return '';
});

const canPreview = computed(() =>
  !busy.value
  && !voterIdMsg.value
  && !directoryIdMsg.value
  && endpoints.length > 0
  && endpoints.every(ep => !endpointError(ep))
  && !duplicateEndpointMsg.value,
);

const targetSummary = computed(() => {
  if (report.value) {
    return { voterId: report.value.voterId, directoryId: report.value.directoryId, endpoints: report.value.endpoints };
  }
  if (plan.value) {
    return { voterId: plan.value.voterId, directoryId: plan.value.directoryId, endpoints: plan.value.endpoints };
  }
  return null;
});

const matchState = computed(() => {
  if (!targetSummary.value) {
    return { voterPresent: false, directoryMatched: false, endpointsMatched: false };
  }
  return matchVoterInQuorum(readback.value, targetSummary.value.voterId, targetSummary.value.directoryId, targetSummary.value.endpoints);
});

const verified = computed(() =>
  matchState.value.voterPresent && matchState.value.directoryMatched && matchState.value.endpointsMatched,
);

const readbackVoterIds = computed(() => {
  if (!readback.value) {
    return '—';
  }
  const ids = readback.value.replicas.filter(r => r.role === 'Voter').map(r => r.id);
  return ids.length ? ids.join('、') : '无';
});

const sameCluster = () => !!props.connectionId && props.connectionId === String(getClusterInfo()?.id);
const switched = '集群连接已变化，请刷新页面后重新核对';

function applyObserver(value: string | undefined) {
  failure.value = '';
  if (!value) {
    return;
  }
  const idx = value.indexOf(':');
  if (idx <= 0) {
    return;
  }
  voterId.value = value.slice(0, idx);
  directoryId.value = value.slice(idx + 1);
}

function addEndpoint() {
  if (endpoints.length < 32) {
    endpoints.push({ listener: '', host: '', port: '' });
  }
}

function removeEndpoint(index: number) {
  if (endpoints.length > 1) {
    endpoints.splice(index, 1);
  }
}

function backToForm() {
  plan.value = null;
  confirmation.value = '';
  failure.value = '';
}

function observerSummary(p: AddVoterPlan): string {
  switch (p.observer.status) {
    case 'MATCHED':
      return `已在 Observer 中发现（LEO ${p.observer.logEndOffset ?? '—'}，位点差 ${p.observer.lag ?? '未知'}）`;
    case 'DIRECTORY_MISMATCH':
      return '同节点 ID 的 Observer 目录 ID 不一致';
    case 'NODE_MISMATCH':
      return '该目录 ID 属于其他 Observer 节点';
    default:
      return '未在当前 Observer 中发现';
  }
}

function applyReadback(data: Quorum) {
  try {
    if (BigInt(data.leaderEpoch) < BigInt(snapshot.leaderEpoch)) {
      readbackError.value = '回读的仲裁 Leader Epoch 早于操作前，请等待元数据同步后再次核对';
      return;
    }
  } catch {
    // Non-numeric epoch fallback
  }
  readback.value = data;
  emit('readback', data);
}

async function preview() {
  if (!canPreview.value) {
    return;
  }
  if (!sameCluster()) {
    failure.value = switched;
    return;
  }
  busy.value = true;
  failure.value = '';
  try {
    const response = await request<unknown, { code: number; data: AddVoterPlan; msg: string }>({
      ...DiagnosticsApi.previewAddVoter,
      data: {
        connectionId: props.connectionId,
        voterId: voterId.value,
        directoryId: directoryId.value,
        endpoints: endpoints.map(({ listener, host, port }) => ({ listener, host, port })),
      },
    });
    if (!sameCluster()) {
      failure.value = switched;
    } else if (response.code === 0) {
      plan.value = response.data;
      confirmation.value = '';
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '核对失败，请检查连接或访问权限';
  } finally {
    busy.value = false;
  }
}

async function submit() {
  if (busy.value || done.value || !plan.value || confirmation.value !== plan.value.clusterId) {
    return;
  }
  busy.value = true;
  failure.value = '';
  try {
    if (!sameCluster()) {
      failure.value = switched;
      return;
    }
    const response = await request<unknown, { code: number; data: AddVoterReport; msg: string }>({
      ...DiagnosticsApi.addVoter,
      data: {
        connectionId: props.connectionId,
        planId: plan.value.planId,
        confirmation: confirmation.value,
      },
    });
    if (!sameCluster()) {
      failure.value = switched;
    } else if (response.code === 0) {
      report.value = response.data;
      readbackError.value = response.data.readbackError ?? '';
      if (response.data.readback) {
        applyReadback(response.data.readback);
      }
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '未收到增加 Voter 结果，请先核对仲裁成员，勿重复提交';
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
    const response = await request<unknown, { code: number; data: Quorum; msg: string }>({
      ...DiagnosticsApi.verifyQuorum,
      params: { connectionId: props.connectionId, clusterId: plan.value.clusterId },
    });
    if (!sameCluster()) {
      readbackError.value = switched;
    } else if (response.code === 0) {
      applyReadback(response.data);
    } else {
      readbackError.value = response.msg;
    }
  } catch {
    readbackError.value = '未能回读仲裁信息，请检查连接或访问权限';
  } finally {
    busy.value = false;
  }
}

function close() {
  if (!busy.value) {
    emit('close');
  }
}
</script>

<style scoped>
.context, .note, .preview, .summary dt { color: var(--console-text-secondary); }
.context { margin: 0 0 10px; font-weight: 500; }
.intro { margin: 10px 0 14px; color: var(--console-text-strong); line-height: 1.6; }
.field { margin-top: 12px; }
.field label, .confirm-label, .endpoints-header span {
  display: block;
  margin-bottom: 6px;
  font-weight: 500;
  color: var(--console-text-primary);
}
.confirm-label { margin-top: 14px; }
.identity-grid {
  display: grid;
  grid-template-columns: 160px minmax(0, 1fr);
  gap: 12px;
}
.endpoints-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}
.endpoints-header span { margin-bottom: 0; }
.endpoint-item {
  padding: 8px;
  margin-bottom: 8px;
  border: 1px solid var(--console-border-divider-alt);
  border-radius: 6px;
  background: var(--console-bg-muted);
}
.endpoint-row {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 1.5fr) 100px auto;
  gap: 8px;
  align-items: center;
}
.preview { margin: 6px 0 0; font-size: 12px; }
.note { margin: 6px 0 0; font-size: 13px; }
.invalid { margin: 6px 0 0; color: var(--console-danger-soft); font-size: 13px; overflow-wrap: anywhere; }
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
  grid-template-columns: 112px minmax(0, 1fr);
  gap: 8px;
  align-items: baseline;
}
.summary dd { margin: 0; color: var(--console-text-primary); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.endpoint-list { display: flex; flex-wrap: wrap; gap: 6px; }
.warning-list { margin: 0; padding-left: 18px; }
.warning-list li + li { margin-top: 4px; }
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
  margin-bottom: 8px;
}
.tags { display: flex; flex-wrap: wrap; gap: 4px; }
.ant-alert { margin-top: 10px; overflow-wrap: anywhere; }
code { overflow-wrap: anywhere; font-size: 13px; }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 18px; }
@media (max-width: 640px) {
  .identity-grid, .endpoint-row, .summary div { grid-template-columns: minmax(0, 1fr); }
}
</style>
