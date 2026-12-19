<template>
  <a-modal :open="true" :width="700" centered :mask-closable="false" :closable="!busy" :keyboard="!busy"
    :title="done ? '特性级别升级结果' : '核对特性级别升级'" :footer="null" @cancel="close">
    <div class="cluster">{{ clusterName }}（连接 ID {{ connectionId }}）</div>
    <p>Kafka 集群 ID <code class="id">{{ clusterId }}</code></p>
    <template v-if="!done">
      <a-alert type="warning" show-icon message="确认后将重新预检，通过后立即升级整个集群。"
        description="请先确认所有 Broker 和 Controller 已完成版本升级并运行正常。特性升级可能无法回退，尤其是元数据格式或仲裁协议发生变化时。" />
      <a-alert v-if="targets.some(t => t.name === 'eligible.leader.replicas.version')" type="warning" show-icon
        message="启用 ELR 时，Kafka 会移除 Broker 级的 min.insync.replicas 动态配置，并在缺失时补充集群级配置。" />
    </template>
    <a-alert v-else-if="failure" type="error" show-icon :message="failure" />
    <a-alert v-else-if="!report?.submitted" type="error" show-icon message="重新预检未通过，未提交升级" />
    <a-alert v-else-if="hasErrors" type="warning" show-icon message="部分或全部请求未获成功确认，请核对实际级别，勿重复提交" />
    <a-alert v-else type="info" show-icon message="Kafka 已接受升级请求" />
    <div v-for="row in rows" :key="row.name" class="level">
      <code>{{ row.name }}</code>
      <span>原级别 {{ finalized(before, row.name) }} → 目标 {{ row.targetLevel }}</span>
      <a-tag v-if="done" :color="row.matches ? 'green' : 'orange'">回读 {{ finalized(readback, row.name) }}</a-tag>
      <div v-if="row.error" class="error">{{ row.error }}</div>
    </div>
    <template v-if="!done">
      <label for="upgrade-confirmation">输入上方完整的 Kafka 集群 ID 确认升级</label>
      <a-input id="upgrade-confirmation" v-model:value="confirmation" :disabled="busy" autocomplete="off" />
      <p class="note">本次预检结果最多保留 10 分钟，只能提交一次。</p>
    </template>
    <template v-else>
      <a-alert v-if="readbackError" type="warning" show-icon message="未能确认实际级别" :description="readbackError" />
      <a-alert v-else-if="readback && report?.submitted !== false" :type="matched ? 'success' : 'warning'" show-icon
        :message="matched ? '回读确认所有目标级别均已生效' : '回读级别与目标不完全一致，请等待元数据同步后再次核对'" />
      <a-alert v-if="otherChanges.length" type="warning" show-icon message="另有未选特性的生效级别发生变化"
        :description="otherChanges.join('、')" />
    </template>
    <footer>
      <a-button v-if="!done" :disabled="busy" @click="emit('back')">返回预检结果</a-button>
      <a-button v-if="done && !matched" :loading="busy" @click="verify">再次核对</a-button>
      <a-button :disabled="busy" @click="close">{{ done ? '关闭' : '取消' }}</a-button>
      <a-button v-if="!done" type="primary" danger :loading="busy" :disabled="confirmation !== clusterId"
        @click="upgrade">确认升级</a-button>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import { finalized, type FeatureReport, type Features } from './features';

const props = defineProps<{
  connectionId: string;
  clusterName?: string;
  clusterId: string;
  planId: string;
  before: Features;
  targets: FeatureReport['results'];
}>();
const emit = defineEmits<{ close: []; back: []; readback: [features: Features] }>();
const confirmation = ref('');
const busy = ref(false);
const done = ref(false);
const failure = ref('');
const report = shallowRef<FeatureReport>();
const readback = shallowRef<Features | null>(null);
const readbackError = ref('');
const rows = computed(() => (report.value?.results ?? props.targets).map(row => ({
  ...row, matches: readback.value?.features.find(f => f.name === row.name)?.finalizedMax === row.targetLevel,
})));
const matched = computed(() => rows.value.every(row => row.matches));
const hasErrors = computed(() => rows.value.some(row => row.error));
const otherChanges = computed(() => report.value?.changed?.filter(name => !props.targets.some(t => t.name === name)) ?? []);
const sameCluster = () => props.connectionId === String(getClusterInfo()?.id);
const switched = '集群连接已变化，请返回原集群核对';

function showReadback(data: Features) {
  if (data.epoch == null || props.before.epoch == null || BigInt(data.epoch) < BigInt(props.before.epoch)) {
    readbackError.value = '特性 Epoch 缺失或快照过旧，请等待元数据同步';
    return;
  }
  readback.value = data;
  emit('readback', data);
}

async function upgrade() {
  if (busy.value || done.value || confirmation.value !== props.clusterId) {
    return;
  }
  busy.value = true;
  try {
    if (!sameCluster()) {
      failure.value = switched;
      return;
    }
    const response = await request<unknown, { code: number; data: FeatureReport; msg: string }>({
      ...DiagnosticsApi.upgradeFeatures,
      data: { connectionId: props.connectionId, planId: props.planId, confirmation: confirmation.value },
    });
    if (!sameCluster()) {
      failure.value = switched;
    } else if (response.code === 0) {
      report.value = response.data;
      readbackError.value = response.data.readbackError ?? '';
      if (response.data.readback) {
        showReadback(response.data.readback);
      }
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '未收到升级结果，请先核对实际级别，勿重复提交';
  } finally {
    done.value = true;
    busy.value = false;
  }
}

async function verify() {
  if (busy.value || !done.value) {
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
    const response = await request<unknown, { code: number; data: Features; msg: string }>({
      ...DiagnosticsApi.verifyFeatureUpgrade,
      params: { connectionId: props.connectionId, clusterId: props.clusterId },
    });
    if (!sameCluster()) {
      readbackError.value = switched;
    } else if (response.code === 0) {
      showReadback(response.data);
    } else {
      readbackError.value = response.msg;
    }
  } catch {
    readbackError.value = '未能回读，请检查连接或访问权限';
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
.cluster { margin-top: 12px; font-weight: 600; }
.id { user-select: all; }
code, .cluster, .error { overflow-wrap: anywhere; }
.level, footer { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 16px; }
.level { padding: 12px 0; border-bottom: 1px solid var(--console-border-divider-alt); }
.level code { margin-right: auto; }
.error { width: 100%; color: var(--console-danger-soft); }
.ant-alert { margin-top: 10px; }
label { display: block; margin: 16px 0 6px; }
.note { font-size: 13px; color: var(--console-text-secondary); margin: 6px 0; }
footer { justify-content: flex-end; gap: 8px; margin-top: 18px; }
</style>
