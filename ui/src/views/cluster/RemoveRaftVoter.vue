<template>
  <a-modal :open="true" :width="720" centered :mask-closable="false" :closable="!busy" :keyboard="!busy"
    :title="done ? '移除 Voter 结果' : '动态仲裁移除 Voter'" :footer="null" @cancel="close">
    <p class="context">{{ clusterName }}（连接 ID {{ connectionId }}）</p>

    <template v-if="!done && !plan">
      <a-spin :spinning="busy" tip="正在核对目标 Voter 与仲裁状态...">
        <div v-if="busy" class="loading-box" />
        <a-alert v-else-if="previewError" type="error" show-icon message="无法执行移除核对" :description="previewError" />
      </a-spin>
    </template>

    <template v-else-if="plan && !done">
      <p>Kafka 集群 ID <code>{{ plan.clusterId }}</code></p>
      <dl class="summary">
        <div><dt>kraft.version</dt><dd>{{ plan.kraftVersion }}</dd></div>
        <div>
          <dt>目标节点 ID</dt>
          <dd class="node-id-cell">
            <strong>{{ plan.voterId }}</strong>
            <a-tag v-if="plan.targetIsLeader" color="orange">当前 Leader</a-tag>
          </dd>
        </div>
        <div><dt>目标目录 ID</dt><dd><code class="id">{{ plan.directoryId }}</code></dd></div>
        <div>
          <dt>目标监听地址</dt>
          <dd class="endpoint-list">
            <code v-for="ep in plan.endpoints" :key="ep">{{ ep }}</code>
            <template v-if="!plan.endpoints.length">—</template>
          </dd>
        </div>
        <div>
          <dt>Voter 数量</dt>
          <dd>{{ plan.currentVoterCount }} → {{ plan.remainingVoterCount }}（保留：{{ plan.remainingVoterIds.join('、') }}）</dd>
        </div>
        <div>
          <dt>容错能力</dt>
          <dd>可容忍 {{ plan.currentFaultTolerance }} 台故障 → {{ plan.remainingFaultTolerance }} 台故障</dd>
        </div>
      </dl>

      <a-alert type="warning" show-icon message="确认后将把该节点移出 KRaft 仲裁投票成员"
        description="移除后运行中的节点会降级为 Observer，不会自动注销 Controller。若目标节点配置了 controller.quorum.auto.join.enable=true，必须先停止该节点再移除，否则会自动重新加入。移除完成后请更新各节点的 controller.quorum.bootstrap.servers。" />

      <a-alert v-if="plan.warnings.length" type="warning" show-icon message="风险提示">
        <template #description>
          <ul class="warning-list">
            <li v-for="(item, idx) in plan.warnings" :key="idx">{{ item }}</li>
          </ul>
        </template>
      </a-alert>

      <label class="confirm-label" for="remove-voter-confirmation">输入上方完整的目标目录 ID 确认移除 Voter</label>
      <a-input id="remove-voter-confirmation" v-model:value="confirmation" :disabled="busy" autocomplete="off"
        @press-enter="submit" />
      <p class="note">本次核对结果最多保留 10 分钟，只能提交一次。</p>
    </template>

    <template v-else>
      <p v-if="plan">Kafka 集群 ID <code>{{ plan.clusterId }}</code></p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
      <a-alert v-else-if="report?.accepted" type="info" show-icon message="Kafka 已接受移除 Voter 请求" />
      <a-alert v-else type="error" show-icon message="Kafka 未确认移除 Voter 成功" :description="report?.error ?? undefined" />

      <div class="result-card">
        <div class="result-line">
          <span>目标节点 <strong>{{ target.id }}</strong> · <code>{{ target.directoryId }}</code></span>
          <div v-if="readback" class="tags">
            <a-tag :color="matchState.voterRemoved ? 'green' : 'orange'">
              Voter {{ matchState.voterRemoved ? '已移除' : '仍在列表中' }}
            </a-tag>
            <a-tag v-if="matchState.presentAsObserver" color="blue">已降级为 Observer</a-tag>
          </div>
        </div>
      </div>

      <a-alert v-if="readbackError" type="warning" show-icon message="未能确认实际仲裁成员" :description="readbackError" />
      <a-alert v-else-if="readback && matchState.voterRemoved" type="success" show-icon
        :message="matchState.presentAsObserver ? '回读确认目标节点已移出 Voter 列表，当前以 Observer 运行' : '回读确认目标节点已移出 Voter 列表'" />
      <a-alert v-else-if="readback && report?.accepted" type="warning" show-icon
        message="回读显示目标节点仍在 Voter 列表中，请等待元数据同步后再次核对" />
      <a-alert v-else-if="readback" type="info" show-icon message="已回读当前仲裁成员，目标节点仍在 Voter 列表中" />

      <p v-if="readback" class="note">
        回读状态：Leader ID {{ readback.leaderId < 0 ? '无 Leader' : readback.leaderId }} ·
        Leader Epoch {{ readback.leaderEpoch }} ·
        当前 Voter：{{ readbackVoterIds }}
      </p>
    </template>

    <footer>
      <a-button v-if="!done && !plan && previewError && target.directoryId" :loading="busy" @click="loadPreview">重试核对</a-button>
      <a-button v-if="done && !matchState.voterRemoved && plan?.clusterId" :loading="busy" @click="verify">再次核对</a-button>
      <a-button :disabled="busy" @click="close">{{ done || (!plan && previewError) ? '关闭' : '取消' }}</a-button>
      <a-button v-if="plan && !done" type="primary" danger :loading="busy"
        :disabled="confirmation !== plan.directoryId" @click="submit">
        确认移除 Voter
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
  matchRemovedVoter,
  type Quorum,
  type QuorumReplica,
  type RemoveVoterPlan,
  type RemoveVoterReport,
} from './quorum';

const props = defineProps<{
  target: QuorumReplica;
  quorum: Quorum;
  connectionId: string;
  clusterName?: string;
}>();
const emit = defineEmits<{ close: []; readback: [quorum: Quorum] }>();

const snapshot = props.quorum;
const busy = ref(false);
const done = ref(false);
const previewError = ref('');
const failure = ref('');
const confirmation = ref('');
const plan = shallowRef<RemoveVoterPlan | null>(null);
const report = shallowRef<RemoveVoterReport | null>(null);
const readback = shallowRef<Quorum | null>(null);
const readbackError = ref('');

const matchState = computed(() =>
  props.target.directoryId
    ? matchRemovedVoter(readback.value, props.target.id, props.target.directoryId)
    : { voterRemoved: false, presentAsObserver: false },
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

async function loadPreview() {
  if (!props.target.directoryId) {
    previewError.value = '目标 Voter 未报告目录 ID（常见于静态仲裁 kraft.version = 0），无法在线移除';
    return;
  }
  if (!sameCluster()) {
    previewError.value = switched;
    return;
  }
  busy.value = true;
  previewError.value = '';
  try {
    const response = await request<unknown, { code: number; data: RemoveVoterPlan; msg: string }>({
      ...DiagnosticsApi.previewRemoveVoter,
      data: {
        connectionId: props.connectionId,
        voterId: String(props.target.id),
        directoryId: props.target.directoryId,
      },
    });
    if (!sameCluster()) {
      previewError.value = switched;
    } else if (response.code === 0) {
      plan.value = response.data;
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
  if (busy.value || done.value || !plan.value || confirmation.value !== plan.value.directoryId) {
    return;
  }
  busy.value = true;
  failure.value = '';
  try {
    if (!sameCluster()) {
      failure.value = switched;
      return;
    }
    const response = await request<unknown, { code: number; data: RemoveVoterReport; msg: string }>({
      ...DiagnosticsApi.removeVoter,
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
    failure.value = '未收到移除 Voter 结果，请先核对仲裁成员，勿重复提交';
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

onMounted(loadPreview);
</script>

<style scoped>
.context, .note, .summary dt { color: var(--console-text-secondary); }
.context { margin: 0 0 10px; font-weight: 500; }
.loading-box { height: 96px; }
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
  grid-template-columns: 112px minmax(0, 1fr);
  gap: 8px;
  align-items: baseline;
}
.summary dd { margin: 0; color: var(--console-text-primary); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.node-id-cell { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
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
}
.tags { display: flex; flex-wrap: wrap; gap: 4px; }
.ant-alert { margin-top: 10px; overflow-wrap: anywhere; }
code { overflow-wrap: anywhere; font-size: 13px; }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 18px; }
@media (max-width: 640px) {
  .summary div { grid-template-columns: minmax(0, 1fr); }
}
</style>
