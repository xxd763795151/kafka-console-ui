<template>
  <FeatureUpgrade v-if="reviewing && result?.upgrade?.id && result.readback"
    :plan-id="result.upgrade.id" :cluster-id="result.upgrade.clusterId" :connection-id="connectionId"
    :cluster-name="clusterName" :before="result.readback" :targets="result.results"
    @back="reviewing = false" @readback="emit('readback', $event)" @close="close" />
  <a-modal v-else :open="true" :width="740" centered :mask-closable="false" :closable="!loading" :keyboard="!loading"
    :title="result ? '特性级别预检结果' : '特性级别更新预检'" :footer="null" @cancel="close">
    <p class="context">{{ clusterName }}（连接 ID {{ connectionId }}） · 仅校验，不修改集群</p>
    <template v-if="!result">
      <a-alert v-if="snapshot.epoch == null" type="warning" show-icon message="Kafka 未报告生效级别，暂时无法预检。" />
      <p v-else>填写一项或多项目标级别，留空的特性保持原样。Kafka 会一起校验所选特性的依赖关系。降级仅检查无损方案。</p>
      <div class="edit-row headings" aria-hidden="true">
        <span>特性</span><span>生效级别</span><span>节点支持</span><span>目标级别</span><span>方向</span>
      </div>
      <div v-for="row in snapshot.features" :key="row.name" class="edit-row">
        <code>{{ row.name }}</code>
        <span><small>生效级别 </small>{{ range(row.finalizedMin, row.finalizedMax) }}</span>
        <span><small>节点支持 </small>{{ range(row.supportedMin, row.supportedMax) }}</span>
        <a-input v-model:value="levels[row.name]" inputmode="numeric" allow-clear size="small" placeholder="不变"
          :aria-label="row.name + ' 目标级别'" :status="invalid(row) ? 'error' : undefined"
          :disabled="loading || snapshot.epoch == null || row.supportedMin == null || row.supportedMax == null"
          @change="failure = ''" @press-enter="submit" />
        <span :class="{ invalid: invalid(row) }">{{ direction(row) }}</span>
      </div>
      <p v-if="invalidTarget" class="invalid" role="alert">{{ invalidTarget.name }} 请填写节点支持范围内的整数，且须与当前级别不同。</p>
      <p v-if="targets.some(t => Number(t.targetLevel) === 0)" class="note">目标级别 0 表示停用该特性，本次仅检查能否停用。</p>
      <p v-if="snapshot.epoch != null && snapshot.features.some(f => f.finalizedMax == null)" class="note">
        生效列表中未列出的特性按 0 判断升级方向。
      </p>
    </template>
    <template v-else>
      <a-alert v-if="commonError" type="error" show-icon message="整批预检未通过" :description="commonError" />
      <a-alert v-else :type="failed ? 'warning' : 'success'" show-icon
        :message="failed ? failed + ' 项未通过预检，请核对下方原因' : '所选 ' + result.results.length + ' 项均通过 Kafka 预检'" />
      <div v-for="item in result.results" :key="item.name" class="result-row">
        <code>{{ item.name }}</code>
        <span>原级别 {{ finalized(snapshot, item.name) }} → 目标 {{ item.targetLevel }}</span>
        <span>回读 {{ finalized(result.readback, item.name) }}</span>
        <a-tag :color="item.error ? 'red' : 'green'">{{ commonError ? '整批未通过' : item.error ? '未通过' : '通过' }}</a-tag>
        <div v-if="item.error && !commonError" class="invalid">{{ item.error }}</div>
      </div>
      <a-alert v-if="result.readbackError" type="warning" show-icon message="未能确认生效级别，请关闭后刷新"
        :description="result.readbackError" />
      <a-alert v-else-if="result.changed?.length" type="warning" show-icon message="预检期间生效级别发生变化，请按最新级别重新核对"
        :description="result.changed.join('、')" />
      <a-alert v-else type="success" show-icon message="已回读全部特性，生效级别未变" />
      <a-alert v-if="result.upgrade?.error" type="warning" show-icon :message="result.upgrade.error" />
      <p v-if="!failed && targets.some(t => Number(t.targetLevel) < (t.finalizedMax ?? 0))" class="note">
        此批包含降级或停用，仅可预检。若要升级其他特性，请返回修改并留空降级或停用项。
      </p>
    </template>
    <a-alert v-if="failure" type="error" show-icon :message="failure" />
    <footer>
      <a-button v-if="result && result.changed?.length === 0" @click="result = undefined">返回修改</a-button>
      <a-button :disabled="loading" @click="close">{{ result ? '关闭' : '取消' }}</a-button>
      <a-button v-if="!result" type="primary" :loading="loading" :disabled="!targets.length || !!invalidTarget"
        @click="submit">开始预检{{ targets.length ? '（' + targets.length + ' 项）' : '' }}</a-button>
      <a-button v-if="result?.upgrade?.id" v-action:cluster:features:upgrade type="primary"
        @click="reviewing = true">核对升级</a-button>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, reactive, ref, shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import FeatureUpgrade from './FeatureUpgrade.vue';
import { finalized, range, type Feature, type FeatureReport, type Features } from './features';

const props = defineProps<{ snapshot: Features; connectionId: string; clusterName?: string }>();
const emit = defineEmits<{ close: []; readback: [features: Features] }>();
// 父面板会在收到回读时刷新，弹窗保留打开时的级别供对照。
const snapshot = props.snapshot;
const levels = reactive<Record<string, string>>(Object.create(null));
const loading = ref(false);
const failure = ref('');
const result = shallowRef<FeatureReport>();
const reviewing = ref(false);
const targets = computed(() => snapshot.features.filter(f => levels[f.name])
  .map(({ name, finalizedMax }) => ({ name, finalizedMax, targetLevel: levels[name] })));
const invalidTarget = computed(() => snapshot.features.find(invalid));
const failed = computed(() => result.value?.results.filter(r => r.error).length ?? 0);
const commonError = computed(() => {
  const rows = result.value?.results;
  return rows && rows.length > 1 && rows.every(r => r.error === rows[0].error) ? rows[0].error : null;
});

function invalid(row: Feature) {
  const value = levels[row.name];
  return !!value && (!/^[0-9]{1,5}$/.test(value) || row.supportedMin == null || row.supportedMax == null
    || Number(value) < row.supportedMin || Number(value) > row.supportedMax || Number(value) === (row.finalizedMax ?? 0));
}

function direction(row: Feature) {
  const value = levels[row.name];
  if (!value || invalid(row)) {
    return '—';
  }
  if (Number(value) === 0) {
    return '停用';
  }
  return Number(value) > (row.finalizedMax ?? 0) ? '升级' : '安全降级';
}

async function submit() {
  if (loading.value || result.value || !targets.value.length || invalidTarget.value) {
    return;
  }
  const sameCluster = () => props.connectionId && props.connectionId === String(getClusterInfo()?.id);
  if (!sameCluster()) {
    failure.value = '集群连接已变化，请刷新页面后重新核对';
    return;
  }
  loading.value = true;
  failure.value = '';
  try {
    const response = await request<unknown, { code: number; data: FeatureReport; msg: string }>({
      ...DiagnosticsApi.validateFeatures, data: { connectionId: props.connectionId, targets: targets.value },
    });
    if (!sameCluster()) {
      failure.value = '集群连接已变化，请刷新页面后重新核对';
    } else if (response.code === 0) {
      result.value = response.data;
      if (response.data.readback) {
        emit('readback', response.data.readback);
      }
    } else {
      failure.value = response.msg;
    }
  } catch {
    failure.value = '未收到预检结果，请检查连接或访问权限';
  } finally {
    loading.value = false;
  }
}

function close() {
  if (!loading.value) {
    emit('close');
  }
}
</script>

<style scoped>
.context, .note, .headings, small { color: var(--console-text-secondary); }
.note, .invalid, .ant-alert { margin-top: 10px; overflow-wrap: anywhere; }
.invalid { color: var(--console-danger-soft); }
.edit-row, .result-row {
  display: grid;
  align-items: center;
  grid-template-columns: minmax(0, 1fr) 74px 78px 96px 62px;
  gap: 8px;
  padding: 9px 6px;
  border-bottom: 1px solid var(--console-border-divider-alt);
  font-variant-numeric: tabular-nums;
}
.headings { background: var(--console-bg-tint); font-size: 13px; }
.result-row { grid-template-columns: minmax(0, 1fr) auto auto auto; gap: 8px 16px; }
.result-row .invalid { grid-column: 1 / -1; margin: 0; }
code { overflow-wrap: anywhere; font-size: 13px; }
small { display: none; }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 8px; margin-top: 18px; }
@media (max-width: 640px) {
  .edit-row, .result-row { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .headings { display: none; }
  small { display: inline; }
  code, .result-row span:first-of-type { grid-column: 1 / -1; }
  .ant-tag { justify-self: start; }
}
</style>
