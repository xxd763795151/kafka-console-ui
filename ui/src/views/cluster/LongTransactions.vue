<template>
  <section>
    <div class="filters">
      <a-input v-model:value="search" allow-clear placeholder="搜索事务 ID 或生产者 ID" aria-label="搜索长事务">
        <template #prefix><SearchOutlined /></template>
      </a-input>
      <label>运行至少
        <a-input-number v-model:value="seconds" aria-label="最短运行秒数" :min="0" :precision="0"
          :disabled="onlyExpired" /> 秒
      </label>
      <a-checkbox v-model:checked="onlyExpired">仅看已达超时</a-checkbox>
      <a-button :loading="loading" aria-label="刷新长事务" @click="refresh">
        <template #icon><ReloadOutlined /></template>刷新
      </a-button>
    </div>
    <a-alert v-if="error" type="warning" :message="error" show-icon />
    <template v-else>
      <p v-if="data" class="summary">
        {{ dayjs(data.observedAtMs).format('HH:mm:ss') }} 查询到 {{ data.list.length }} 笔进行中的事务，
        其中 {{ expiredCount }} 笔已达超时。{{ onlyExpired ? '当前忽略时长筛选。' : '将时长设为 0 可查看全部。' }}
      </p>
      <a-alert v-if="data?.warnings.length" type="warning" show-icon message="部分信息未能读取"
        :description="data.warnings.join('；')" />
      <a-table :columns="columns" :data-source="rows" :row-key="rowKey" size="small" :loading="loading"
        :scroll="{ x: 780 }" :pagination="{ hideOnSinglePage: true }"
        :locale="{ emptyText: data?.list.length ? '没有符合筛选条件的事务' : '暂无可显示的进行中事务' }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'id'">
            <code>{{ record.target.transactionalId }}</code>
            <small>生产者 {{ record.target.producerId }}</small>
          </template>
          <template v-else-if="column.key === 'duration'">
            <strong :class="{ expired: expired(record) }">{{ duration(record.durationMs) }}</strong>
            <small v-if="expired(record)" class="expired">已达超时</small>
          </template>
          <template v-else-if="column.key === 'timeout'">{{ duration(record.timeoutMs) }}</template>
          <template v-else-if="column.key === 'start'">
            {{ dayjs(record.target.startTimeMs).format('YYYY-MM-DD HH:mm:ss') }}
          </template>
          <template v-else-if="column.key === 'actions'">
            <a-button size="small" type="link" @click="$emit('detail', record.target.transactionalId)">详情</a-button>
            <a-button v-action:cluster:transactions:terminate size="small" type="link" danger
              :title="record.partitionCount ? undefined : '没有可见分区，无法核对事务起始位点'"
              :disabled="!record.target.clusterId || !record.partitionCount" @click="selected = record.target">终止</a-button>
          </template>
        </template>
      </a-table>
      <p class="hint">时长按管理台与协调器的时间估算。达到超时后，Kafka 可能仍在处理事务，请先核对业务状态。</p>
    </template>
    <TerminateTransaction v-if="selected" :target="selected" @close="selected = undefined" @changed="onChanged" />
  </section>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import dayjs from 'dayjs';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import TerminateTransaction, { type TransactionTarget } from './TerminateTransaction.vue';

interface RunningTransaction {
  target: TransactionTarget;
  durationMs: number;
  timeoutMs: number;
  partitionCount: number;
}
interface RunningTransactions {
  list: RunningTransaction[];
  warnings: string[];
  observedAtMs: number;
}
const emit = defineEmits<{ detail: [id: string]; changed: [] }>();
const { data, loading, error, refresh } = useDiagnostic<RunningTransactions>(DiagnosticsApi.runningTransactions);
const search = ref('');
const seconds = ref(60);
const onlyExpired = ref(false);
const selected = ref<TransactionTarget>();
const expired = (row: RunningTransaction) => row.timeoutMs > 0 && row.durationMs >= row.timeoutMs;
const expiredCount = computed(() => data.value?.list.filter(expired).length ?? 0);
const rows = computed(() => {
  const term = search.value.trim().toLowerCase();
  return (data.value?.list ?? []).filter(row =>
    (onlyExpired.value ? expired(row) : row.durationMs >= (seconds.value ?? 0) * 1000) &&
    (row.target.transactionalId.toLowerCase().includes(term) || row.target.producerId.includes(term)));
});
function duration(ms: number) {
  if (ms < 1000) {
    return ms + ' ms';
  }
  if (ms < 60000) {
    return ms / 1000 + ' 秒';
  }
  const hours = Math.floor(ms / 3600000);
  const minutes = Math.floor(ms / 60000) % 60;
  return (hours ? hours + ' 小时 ' : '') + minutes + ' 分 ' + Math.floor(ms / 1000) % 60 + ' 秒';
}
function onChanged() {
  refresh();
  emit('changed');
}
const rowKey = (row: RunningTransaction) => row.target.transactionalId;
const columns = [
  { title: '事务 ID', key: 'id' },
  { title: '已运行', key: 'duration', width: 126 },
  { title: '事务超时', key: 'timeout', width: 120 },
  { title: '开始时间', key: 'start', width: 164 },
  { title: '可见分区', dataIndex: 'partitionCount', width: 85 },
  { title: '操作', key: 'actions', width: 112 },
];
</script>

<style scoped>
.filters { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; margin: 16px 0 10px; }
.filters .ant-input-affix-wrapper { flex: 1 1 210px; }
.filters label { white-space: nowrap; }
.summary, .hint, small { color: var(--console-text-secondary); font-size: 13px; }
.summary { margin: 0 0 12px; }
.hint { margin: 12px 0 0; }
.ant-alert { margin-bottom: 12px; }
.expired { color: var(--console-warning); }
small { display: block; margin-top: 3px; }
code { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
