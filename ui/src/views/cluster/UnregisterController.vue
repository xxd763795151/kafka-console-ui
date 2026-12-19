<template>
  <a-modal :open="true" :width="760" centered :mask-closable="false" :closable="!busy" :keyboard="!busy"
    :title="modalTitle" :footer="null" @cancel="close">
    <p class="context">{{ clusterName }}（连接 ID {{ connectionId }}）</p>

    <template v-if="!plan && !done">
      <a-spin :spinning="loadingSnapshot" tip="正在读取集群 metadata.version 与已注册 Controller...">
        <a-alert v-if="snapshotError" type="warning" show-icon message="未能预读取已注册 Controller 列表"
          :description="snapshotError" />

        <template v-if="snapshot">
          <a-alert v-if="!snapshot.metadataVersionSupported" type="error" show-icon
            :message="metadataVersionWarning"
            description="请先在“集群特性版本”面板预检并将 metadata.version 升级至 4.4-IV2（级别 33）及以上，再执行 Controller 注销。" />
          <p v-else class="meta-line">
            <span>metadata.version <strong>{{ snapshot.metadataVersion }}</strong>（级别 {{ snapshot.metadataVersionLevel }}）</span>
            <span>当前活跃 Controller：<strong>{{ snapshot.activeControllerId < 0 ? '无 Leader' : snapshot.activeControllerId }}</strong></span>
          </p>

          <p class="intro">
            注销 Controller 会调用 Kafka <code>unregisterController</code> 移除已退役 Controller 在 KRaft 中的注册记录（KIP-1312）。不允许注销当前活跃 Controller（Leader）；建议先停止目标 Controller 并将其移出仲裁 Voter 后再注销。
          </p>

          <div v-if="snapshot.controllerListAvailable" class="registered-section">
            <div class="section-header">
              <strong>已注册 Controller 列表（{{ snapshot.controllers.length }} 个）</strong>
              <a-button size="small" :loading="loadingSnapshot" :disabled="busy" @click="loadSnapshot">刷新列表</a-button>
            </div>
            <a-table size="small" row-key="id" :pagination="false" :data-source="snapshot.controllers"
              :columns="controllerColumns" :scroll="{ x: 520 }">
              <template #bodyCell="{ column, record }">
                <code v-if="column.key === 'address'" class="mono-cell">{{ record.address }}</code>
                <div v-else-if="column.key === 'tags'" class="tags">
                  <a-tag v-if="record.active" color="green">活跃 Leader</a-tag>
                  <a-tag v-if="record.inVoters" color="blue">仲裁 Voter</a-tag>
                  <a-tag v-else-if="record.inObservers" color="cyan">Observer</a-tag>
                  <a-tag v-else color="orange">已移出仲裁</a-tag>
                </div>
                <template v-else-if="column.key === 'action'">
                  <a-button type="link" size="small" :disabled="busy || record.active || !snapshot.metadataVersionSupported"
                    :title="record.active ? '不允许注销当前活跃 Controller' : undefined"
                    @click="selectController(record.id)">
                    {{ String(record.id) === controllerIdInput ? '已选择' : '选择' }}
                  </a-button>
                </template>
              </template>
            </a-table>
          </div>
          <a-alert v-else type="info" show-icon message="未获取到直连 Controller 注册列表"
            :description="(snapshot.controllerListNote ?? '无法直连 Controller 端点') + '。仍可手动输入目标 Controller ID，提交时将经由 Broker 转发至活跃 Controller 执行。'" />
        </template>

        <div class="field">
          <label for="unregister-controller-id">目标 Controller ID</label>
          <a-input id="unregister-controller-id" v-model:value="controllerIdInput" inputmode="numeric" autocomplete="off"
            placeholder="例如 2" :disabled="busy" :status="controllerIdInput && controllerIdMsg ? 'error' : undefined"
            @change="previewError = ''" @press-enter="loadPreview" />
          <p v-if="controllerIdInput && controllerIdMsg" class="invalid" role="alert">{{ controllerIdMsg }}</p>
        </div>

        <a-alert v-if="previewError" type="error" show-icon message="无法执行注销核对" :description="previewError" />
      </a-spin>
    </template>

    <template v-else-if="plan && !done">
      <p>Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <dl class="summary">
        <div>
          <dt>特性版本</dt>
          <dd>metadata.version {{ plan.metadataVersion }}（级别 {{ plan.metadataVersionLevel }}） · kraft.version {{ plan.kraftVersion }}</dd>
        </div>
        <div>
          <dt>目标 Controller ID</dt>
          <dd class="tag-line">
            <strong>{{ plan.controllerId }}</strong>
            <a-tag :color="plan.registrationConfirmed ? 'green' : 'default'">
              {{ plan.registrationConfirmed ? '已确认在注册列表中' : '未直连确认注册状态' }}
            </a-tag>
            <a-tag v-if="plan.inVoters" color="orange">仍在仲裁 Voter 中</a-tag>
            <a-tag v-else-if="plan.inObservers" color="cyan">在仲裁 Observer 中</a-tag>
            <a-tag v-else color="green">已不在仲裁中</a-tag>
            <a-tag v-if="plan.likelyRunning" color="red">近期有拉取活动</a-tag>
            <a-tag v-if="plan.brokerState" color="purple">
              同时为 Broker（{{ plan.brokerState === 'FENCED' ? '已隔离' : '在线' }}）
            </a-tag>
          </dd>
        </div>
        <div>
          <dt>节点监听地址</dt>
          <dd><code v-if="plan.address">{{ plan.address }}</code><template v-else>—</template></dd>
        </div>
        <div>
          <dt>当前活跃 Controller</dt>
          <dd>节点 {{ plan.activeControllerId }}</dd>
        </div>
        <div v-if="plan.lastFetchTimestamp">
          <dt>最近仲裁拉取</dt>
          <dd>{{ new Date(plan.lastFetchTimestamp).toLocaleString() }}</dd>
        </div>
      </dl>

      <a-alert type="warning" show-icon message="确认后将从 KRaft 元数据中注销该 Controller"
        description="unregisterController 仅清理该 Controller 的注册记录，不会修改仲裁 Voter 列表，也不会注销 Broker。若目标 Standby Controller 进程仍在运行，收到注销记录后会自动重新注册，请务必先停止目标进程。" />

      <a-alert v-if="plan.warnings.length" type="error" show-icon message="风险提示">
        <template #description>
          <ul class="warning-list">
            <li v-for="(item, idx) in plan.warnings" :key="idx">{{ item }}</li>
          </ul>
        </template>
      </a-alert>

      <div v-if="plan.riskConfirmationRequired" class="risk-ack">
        <a-checkbox v-model:checked="acknowledgeRisk" :disabled="busy">
          我已知晓上述仲裁成员、近期活跃或未直连确认注册状态的风险，仍确认注销 Controller {{ plan.controllerId }}
        </a-checkbox>
      </div>

      <label class="confirm-label" for="unregister-controller-confirmation">
        输入上方完整的 Kafka 集群 ID 确认注销 Controller {{ plan.controllerId }}
      </label>
      <a-input id="unregister-controller-confirmation" v-model:value="confirmation" :disabled="busy" autocomplete="off"
        @press-enter="submit" />
      <p class="note">本次核对结果最多保留 10 分钟，只能提交一次。</p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
    </template>

    <template v-else>
      <p v-if="plan">Kafka 集群 ID <code class="id">{{ plan.clusterId }}</code></p>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
      <a-alert v-else-if="report?.accepted" type="info" show-icon message="Kafka 已接受注销 Controller 请求" />
      <a-alert v-else type="error" show-icon message="Kafka 未确认注销 Controller 成功" :description="report?.error ?? undefined" />

      <div class="result-card">
        <div class="result-line">
          <span>
            目标 Controller <strong>{{ targetControllerId }}</strong>
            <template v-if="targetAddress"> · <code>{{ targetAddress }}</code></template>
          </span>
          <div v-if="readback" class="tags">
            <a-tag v-if="matchState.targetActive" color="red">当前为活跃 Leader</a-tag>
            <a-tag v-else-if="!matchState.verifiable" color="default">未直连 Controller 注册列表</a-tag>
            <a-tag v-else :color="matchState.unregistered ? 'green' : 'orange'">
              {{ matchState.unregistered ? '已从注册列表移除' : '仍在注册列表中' }}
            </a-tag>
          </div>
        </div>
      </div>

      <a-alert v-if="readbackError" type="warning" show-icon message="未能确认实际 Controller 注册状态" :description="readbackError" />
      <a-alert v-else-if="readback && matchState.targetActive" type="error" show-icon
        :message="'回读显示节点 ' + targetControllerId + ' 当前为活跃 Controller（Leader）'" />
      <a-alert v-else-if="readback && matchState.unregistered" type="success" show-icon
        :message="'回读确认 Controller ' + targetControllerId + ' 已从集群注册列表移除'" />
      <a-alert v-else-if="readback && !matchState.verifiable && report?.accepted" type="info" show-icon
        message="Kafka 已接受注销请求；未能直连 Controller 端点核对注册列表，请确认目标进程已停机"
        :description="readback.controllerListNote ?? undefined" />
      <a-alert v-else-if="readback && report?.accepted" type="warning" show-icon
        :message="'回读显示 Controller ' + targetControllerId + ' 仍在注册列表中（可能因元数据同步延迟，或该节点仍在运行并已自动重新注册），请核查后再次核对'" />
      <a-alert v-else-if="readback" type="info" show-icon
        :message="'已回读当前 Controller 注册列表，Controller ' + targetControllerId + ' 仍在注册列表中'" />

      <p v-if="readback" class="note">
        回读状态：活跃 Controller {{ readback.activeControllerId < 0 ? '无 Leader' : readback.activeControllerId }} ·
        已注册 Controller：{{ readbackControllerIds }}
      </p>
    </template>

    <footer>
      <a-button v-if="plan && !done" :disabled="busy" @click="backToSelect">返回修改</a-button>
      <a-button v-if="done && !matchState.unregistered && plan?.clusterId" :loading="busy" @click="verify">再次核对</a-button>
      <a-button :disabled="busy" @click="close">{{ done ? '关闭' : '取消' }}</a-button>
      <a-button v-if="!plan && !done" type="primary" :loading="busy" :disabled="!canPreview" @click="loadPreview">
        下一步：核对注销信息
      </a-button>
      <a-button v-if="plan && !done" type="primary" danger :loading="busy" :disabled="!canSubmit" @click="submit">
        确认注销 Controller
      </a-button>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import type { Quorum } from './quorum';
import {
  matchUnregisteredController,
  validateControllerId,
  type ControllerSnapshot,
  type UnregisterControllerPlan,
  type UnregisterControllerReport,
} from './controllers';

const props = defineProps<{
  connectionId: string;
  clusterName?: string;
}>();
const emit = defineEmits<{ close: []; readback: [quorum: Quorum] }>();

const loadingSnapshot = ref(false);
const snapshot = shallowRef<ControllerSnapshot | null>(null);
const snapshotError = ref('');
const busy = ref(false);
const done = ref(false);
const controllerIdInput = ref('');
const previewError = ref('');
const failure = ref('');
const confirmation = ref('');
const acknowledgeRisk = ref(false);
const plan = shallowRef<UnregisterControllerPlan | null>(null);
const report = shallowRef<UnregisterControllerReport | null>(null);
const readback = shallowRef<ControllerSnapshot | null>(null);
const readbackError = ref('');

const controllerColumns = [
  { title: 'Controller ID', dataIndex: 'id', width: 108 },
  { title: '监听地址', key: 'address', dataIndex: 'address', width: 180 },
  { title: '当前状态', key: 'tags' },
  { title: '操作', key: 'action', width: 72 },
];

const controllerIdMsg = computed(() => validateControllerId(controllerIdInput.value));
const metadataVersionWarning = computed(() => {
  if (!snapshot.value) {
    return '';
  }
  if (snapshot.value.metadataVersionLevel == null) {
    return '注销 Controller 需要 metadata.version ≥ 4.4-IV2（级别 33），集群未报告生效级别';
  }
  return `注销 Controller 需要 metadata.version ≥ 4.4-IV2（级别 33），当前生效版本为 ${snapshot.value.metadataVersion}（级别 ${snapshot.value.metadataVersionLevel}）`;
});

const canPreview = computed(() =>
  !busy.value
  && !loadingSnapshot.value
  && !controllerIdMsg.value
  && (snapshot.value == null || snapshot.value.metadataVersionSupported),
);

const canSubmit = computed(() =>
  !busy.value
  && !!plan.value
  && confirmation.value === plan.value.clusterId
  && (!plan.value.riskConfirmationRequired || acknowledgeRisk.value),
);

const modalTitle = computed(() => {
  if (done.value) {
    return '注销 Controller 结果';
  }
  if (plan.value) {
    return '核对并确认注销 Controller';
  }
  return '注销 Controller';
});

const targetControllerId = computed(() => plan.value?.controllerId ?? Number(controllerIdInput.value));
const targetAddress = computed(() => plan.value?.address ?? report.value?.address ?? '');
const matchState = computed(() => matchUnregisteredController(readback.value, targetControllerId.value));
const readbackControllerIds = computed(() => {
  if (!readback.value) {
    return '—';
  }
  if (!readback.value.controllerListAvailable) {
    return '未直连获取';
  }
  return readback.value.controllers.length ? readback.value.controllers.map(c => c.id).join('、') : '无';
});

const sameCluster = () => !!props.connectionId && props.connectionId === String(getClusterInfo()?.id);
const switched = '集群连接已变化，请刷新页面后重新核对';

function selectController(id: number) {
  controllerIdInput.value = String(id);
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

async function loadSnapshot() {
  if (loadingSnapshot.value) {
    return;
  }
  if (!sameCluster()) {
    snapshotError.value = switched;
    return;
  }
  loadingSnapshot.value = true;
  snapshotError.value = '';
  try {
    const response = await request<unknown, { code: number; data: ControllerSnapshot; msg: string }>({
      ...DiagnosticsApi.registeredControllers,
      params: { connectionId: props.connectionId },
    });
    if (!sameCluster()) {
      snapshotError.value = switched;
    } else if (response.code === 0) {
      snapshot.value = response.data;
      if (response.data.quorum) {
        emit('readback', response.data.quorum);
      }
    } else {
      snapshotError.value = response.msg;
    }
  } catch {
    snapshotError.value = '读取已注册 Controller 失败，请检查连接或访问权限';
  } finally {
    loadingSnapshot.value = false;
  }
}

async function loadPreview() {
  if (!canPreview.value) {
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
    const response = await request<unknown, { code: number; data: UnregisterControllerPlan; msg: string }>({
      ...DiagnosticsApi.previewUnregisterController,
      data: {
        connectionId: props.connectionId,
        controllerId: controllerIdInput.value,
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
    const response = await request<unknown, { code: number; data: UnregisterControllerReport; msg: string }>({
      ...DiagnosticsApi.unregisterController,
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
        if (response.data.readback.quorum) {
          emit('readback', response.data.readback.quorum);
        }
      }
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '未收到注销 Controller 结果，请先核对注册状态，勿重复提交';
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
    const response = await request<unknown, { code: number; data: ControllerSnapshot; msg: string }>({
      ...DiagnosticsApi.verifyControllers,
      params: { connectionId: props.connectionId, clusterId: plan.value.clusterId },
    });
    if (!sameCluster()) {
      readbackError.value = switched;
    } else if (response.code === 0) {
      readback.value = response.data;
      if (response.data.quorum) {
        emit('readback', response.data.quorum);
      }
    } else {
      readbackError.value = response.msg;
    }
  } catch {
    readbackError.value = '未能回读 Controller 注册状态，请检查连接或访问权限';
  } finally {
    busy.value = false;
  }
}

function close() {
  if (!busy.value) {
    emit('close');
  }
}

onMounted(loadSnapshot);
</script>

<style scoped>
.context, .intro, .note, .summary dt, .meta-line { color: var(--console-text-secondary); }
.context { margin: 0 0 10px; font-weight: 500; }
.meta-line { display: flex; flex-wrap: wrap; gap: 6px 20px; margin: 0 0 10px; font-size: 13px; }
.meta-line strong { color: var(--console-text-primary); }
.intro { margin: 0 0 12px; font-size: 13px; line-height: 1.6; }
.registered-section { margin: 12px 0; }
.section-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 8px;
  color: var(--console-text-primary);
  font-size: 13px;
}
.mono-cell { font: 12px ui-monospace, Consolas, monospace; overflow-wrap: anywhere; }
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
  grid-template-columns: 126px minmax(0, 1fr);
  gap: 8px;
  align-items: baseline;
}
.summary dd { margin: 0; color: var(--console-text-primary); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.tag-line { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; }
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
