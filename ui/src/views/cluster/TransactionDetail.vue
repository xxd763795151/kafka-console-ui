<template>
  <div class="toolbar">
    <a-button type="link" size="small" @click="$emit('back')">
      <template #icon><LeftOutlined /></template>返回列表
    </a-button>
    <a-button size="small" aria-label="刷新事务详情" :loading="loading" @click="refresh">
      <template #icon><ReloadOutlined /></template>刷新
    </a-button>
  </div>
  <code>{{ transactionalId }}</code>
  <a-alert v-if="error" type="warning" show-icon :message="error" />
  <a-spin v-else-if="loading" />
  <template v-else-if="data">
    <dl>
      <div><dt>状态</dt><dd>{{ data.state }}</dd></div>
      <div><dt>生产者 ID</dt><dd>{{ data.producerId }}</dd></div>
      <div><dt>生产者 Epoch</dt><dd>{{ data.producerEpoch }}</dd></div>
      <div><dt>协调器 ID</dt><dd>{{ data.coordinatorId }}</dd></div>
      <div><dt>开始时间</dt><dd>{{ data.startTimeMs == null ? '—' : dayjs(data.startTimeMs).format('YYYY-MM-DD HH:mm:ss.SSS') }}</dd></div>
      <div><dt>事务超时</dt><dd>{{ data.timeoutMs }} ms</dd></div>
    </dl>
    <a-table :data-source="data.partitions" :columns="columns" :row-key="partitionKey" size="small"
      :pagination="{ hideOnSinglePage: true }" :locale="{ emptyText: '此事务当前没有可见分区' }">
      <template #bodyCell="{ column, record }">
        <a-button v-if="column.key === 'producers'" type="link" size="small"
          v-action:topic:producers @click="selected = record">活跃生产者</a-button>
      </template>
    </a-table>
  </template>
  <ActiveProducers v-if="selected" :topic="selected.topic" :partition="selected.partition" @close="selected = undefined" />
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { LeftOutlined, ReloadOutlined } from '@ant-design/icons-vue';
import dayjs from 'dayjs';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import ActiveProducers from '../topic/ActiveProducers.vue';

interface Partition { topic: string; partition: number }
interface TransactionDetail {
  producerId: string;
  producerEpoch: number;
  coordinatorId: number;
  state: string;
  startTimeMs: number | null;
  timeoutMs: number;
  partitions: Partition[];
}
const props = defineProps<{ transactionalId: string }>();
defineEmits<{ back: [] }>();
const { data, loading, error, refresh } = useDiagnostic<TransactionDetail>(
  DiagnosticsApi.transaction, { transactionalId: props.transactionalId });
const selected = ref<Partition>();
const partitionKey = (row: Partition) => `${row.topic}-${row.partition}`;
const columns = [
  { title: 'Topic', dataIndex: 'topic' },
  { title: '分区', dataIndex: 'partition', width: 72 },
  { title: '操作', key: 'producers', width: 110 },
];
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; margin: 12px 0; }
code { display: block; margin-bottom: 14px; overflow-wrap: anywhere; white-space: pre-wrap; }
dl {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 205px), 1fr));
  gap: 12px;
  padding: 14px;
  background: var(--console-bg-tint);
  border-radius: 8px;
}
dt { color: var(--console-text-secondary); font-size: 13px; }
dd { margin: 3px 0 0; font-variant-numeric: tabular-nums; }
</style>
