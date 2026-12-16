<template>
  <a-modal :open="true" title="活跃生产者" width="min(1050px, 96vw)" centered :footer="null" @cancel="$emit('close')">
    <div class="toolbar">
      <code>{{ topic }} · 分区 {{ partition }}</code>
      <a-button size="small" :loading="loading" aria-label="刷新活跃生产者" @click="refresh">
        <template #icon><ReloadOutlined /></template>刷新
      </a-button>
    </div>
    <a-alert v-if="error" type="warning" show-icon :message="error" />
    <template v-else>
      <p>分区 Leader 保留的生产者状态可能包含已断开连接的客户端。</p>
      <a-input v-model:value="query" allow-clear placeholder="搜索生产者 ID" aria-label="搜索生产者 ID">
        <template #prefix><SearchOutlined /></template>
      </a-input>
      <a-table size="small" :loading="loading" :data-source="producers" :columns="columns"
        row-key="producerId" :pagination="{ hideOnSinglePage: true }" :scroll="{ x: 910, y: '45vh' }"
        :locale="{ emptyText: data?.length ? '没有匹配的生产者' : '此分区暂无活跃生产者' }">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'timestamp'">
            {{ record.lastTimestamp == null ? '—' : dayjs(record.lastTimestamp).format('YYYY-MM-DD HH:mm:ss.SSS') }}
          </template>
          <template v-else-if="column.key === 'offset'">{{ record.currentTransactionStartOffset ?? '—' }}</template>
          <template v-else-if="column.key === 'coordinator'">{{ record.coordinatorEpoch ?? '—' }}</template>
        </template>
      </a-table>
    </template>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import dayjs from 'dayjs';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface Producer {
  producerId: string;
  producerEpoch: number;
  coordinatorEpoch: number | null;
  lastSequence: number;
  lastTimestamp: number | null;
  currentTransactionStartOffset: string | null;
}
const props = defineProps<{ topic: string; partition: number }>();
defineEmits<{ close: [] }>();
const { data, loading, error, refresh } = useDiagnostic<Producer[]>(DiagnosticsApi.producers, {
  topic: props.topic,
  partition: String(props.partition),
});
const query = ref('');
const producers = computed(() => (data.value ?? []).filter(p => p.producerId.includes(query.value.trim())));
const columns = [
  { title: '生产者 ID', dataIndex: 'producerId' },
  { title: '生产者 Epoch', dataIndex: 'producerEpoch', width: 120 },
  { title: '协调器 Epoch', key: 'coordinator', width: 120 },
  { title: '最后序列号', dataIndex: 'lastSequence', width: 105 },
  { title: '最后时间戳', key: 'timestamp', width: 202 },
  { title: '当前事务起始位点', key: 'offset', width: 185 },
];
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin: 12px 0; }
code { overflow-wrap: anywhere; }
p { color: var(--console-text-secondary); font-size: 13px; }
.ant-input-affix-wrapper { max-width: 300px; margin-bottom: 12px; }
</style>
