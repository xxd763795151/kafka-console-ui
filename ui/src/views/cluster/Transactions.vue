<template>
  <a-modal :open="true" title="事务查询" width="min(920px, 96vw)" centered :footer="null" @cancel="$emit('close')">
    <div class="transactions">
      <a-radio-group v-show="selectedId == null" v-model:value="tab" button-style="solid" aria-label="事务视图">
        <a-radio-button value="all">全部事务</a-radio-button>
        <a-radio-button value="running">长事务排查</a-radio-button>
      </a-radio-group>
      <LongTransactions v-if="tab === 'running'" v-show="selectedId == null"
        @detail="selectedId = $event" @changed="refresh" />
      <div v-show="selectedId == null && tab === 'all'">
        <div class="toolbar">
          <a-input v-model:value="search" allow-clear placeholder="搜索事务 ID 或生产者 ID" aria-label="搜索事务">
            <template #prefix><SearchOutlined /></template>
          </a-input>
          <a-select v-model:value="state" :options="states" aria-label="筛选事务状态" />
          <a-button :loading="loading" aria-label="刷新事务列表" @click="refresh">
            <template #icon><ReloadOutlined /></template>刷新
          </a-button>
        </div>
        <a-alert v-if="error" type="warning" show-icon :message="error" />
        <template v-else>
          <a-alert v-if="data?.warnings.length" type="warning" show-icon message="部分事务协调器查询失败"
            :description="data.warnings.join('；')" />
          <a-table :loading="loading" :columns="columns" :data-source="rows" :row-key="rowKey" size="small"
            :scroll="{ x: 640 }" :pagination="{ hideOnSinglePage: true }" :locale="{ emptyText }">
            <template #bodyCell="{ column, record }">
              <code v-if="column.dataIndex === 'transactionalId'">{{ record.transactionalId }}</code>
              <span v-else-if="column.dataIndex === 'state'" :class="{ ongoing: record.state === 'Ongoing' }">
                {{ record.state }}
              </span>
              <a-button v-else-if="column.key === 'details'" type="link" size="small"
                @click="selectedId = record.transactionalId">详情</a-button>
            </template>
          </a-table>
        </template>
      </div>
      <TransactionDetail v-if="selectedId != null" :transactional-id="selectedId" @back="selectedId = null" />
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import TransactionDetail from './TransactionDetail.vue';
import LongTransactions from './LongTransactions.vue';

interface TransactionRow {
  transactionalId: string;
  producerId: string;
  state: string;
  coordinatorId: number;
}

defineEmits<{ close: [] }>();
const { data, loading, error, refresh } =
  useDiagnostic<{ list: TransactionRow[]; warnings: string[] }>(DiagnosticsApi.transactions);
const selectedId = ref<string | null>(null);
const tab = ref('all');
const search = ref('');
const state = ref('');
const states = computed(() => {
  const values = new Set(data.value?.list.map(row => row.state));
  if (state.value) {
    values.add(state.value);
  }
  return [{ value: '', label: '全部状态' }, ...Array.from(values).sort().map(value => ({ value, label: value }))];
});
const rows = computed(() => {
  const term = search.value.trim().toLowerCase();
  return (data.value?.list ?? []).filter(row =>
    (!state.value || row.state === state.value) &&
    (row.transactionalId.toLowerCase().includes(term) || row.producerId.includes(term)));
});
const emptyText = computed(() => {
  if (data.value?.list.length) {
    return '没有匹配的事务';
  }
  return data.value?.warnings.length ? '已返回的结果中没有可见事务' : '当前账号暂无可见事务';
});
const rowKey = (row: TransactionRow) => `${row.coordinatorId}:${row.transactionalId}`;
const columns = [
  { title: '事务 ID', dataIndex: 'transactionalId' },
  { title: '状态', dataIndex: 'state', width: 160 },
  { title: '生产者 ID', dataIndex: 'producerId', width: 180 },
  { title: '协调器 ID', dataIndex: 'coordinatorId', width: 100 },
  { title: '操作', key: 'details', width: 76 },
];
</script>

<style scoped>
.transactions { max-height: 75vh; overflow-y: auto; }
.ant-radio-group { margin-top: 8px; }
.toolbar { display: flex; align-items: center; gap: 10px; margin: 12px 0 16px; }
.toolbar .ant-select { width: 190px; flex-shrink: 0; }
.ant-alert { margin-bottom: 12px; }
.ongoing { color: var(--console-brand); font-weight: 600; }
code { overflow-wrap: anywhere; white-space: pre-wrap; }
@media (max-width: 600px) {
  .toolbar { flex-wrap: wrap; }
  .toolbar .ant-select { flex: 1; min-width: 0; }
}
</style>
