<template>
  <a-modal :open="true" title="分层存储位点" width="min(740px, 96vw)" centered :footer="null" @cancel="$emit('close')">
    <div class="toolbar">
      <code>{{ topic }}</code>
      <a-button size="small" :loading="loading" aria-label="刷新分层存储位点" @click="refresh">
        <template #icon><ReloadOutlined /></template>刷新
      </a-button>
    </div>
    <a-alert v-if="error" type="warning" show-icon :message="error" />
    <template v-else>
      <p>两列位点分别由 Kafka 查询。未启用分层存储、尚无上传记录或 Leader 暂时缺少信息时，位点可能为“未知”。</p>
      <div class="toolbar">
        <a-input v-model:value="query" allow-clear inputmode="numeric" placeholder="按分区号查找" aria-label="按分区号查找">
          <template #prefix><SearchOutlined /></template>
        </a-input>
        <a-checkbox v-if="failed.length || failedOnly" v-model:checked="failedOnly">
          仅看查询失败的分区（{{ failed.length }}）
        </a-checkbox>
      </div>
      <a-table size="small" table-layout="fixed" row-key="partition" :columns="columns" :data-source="rows"
        :loading="loading" :pagination="{ hideOnSinglePage: true, showSizeChanger: false, pageSize: 10 }"
        :locale="{ emptyText: data?.length ? '没有匹配的分区' : '未获取到分区信息' }">
        <template #bodyCell="{ column, text }">
          <template v-if="column.dataIndex !== 'partition'">
            <span v-if="text.error" class="failed">{{ text.error }}</span>
            <span v-else-if="text.offset == null" class="unknown">未知</span>
            <code v-else>{{ text.offset }}</code>
          </template>
        </template>
      </a-table>
    </template>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface TieredOffset {
  offset: string | null;
  error: string | null;
}
interface TieredPartition {
  partition: number;
  latestTiered: TieredOffset;
  earliestPendingUpload: TieredOffset;
}

const props = defineProps<{ topic: string }>();
defineEmits<{ close: [] }>();
const { data, loading, error, refresh } = useDiagnostic<TieredPartition[]>(DiagnosticsApi.tieredOffsets, {
  topic: props.topic,
});
const query = ref('');
const failedOnly = ref(false);
const failed = computed(() => (data.value ?? []).filter(p => p.latestTiered.error || p.earliestPendingUpload.error));
const rows = computed(() => {
  const partitions = failedOnly.value ? failed.value : data.value ?? [];
  const id = query.value.trim();
  return id ? partitions.filter(p => String(p.partition) === id) : partitions;
});
const columns = [
  { title: '分区', dataIndex: 'partition', width: 64 },
  { title: '最高已上传位点', dataIndex: 'latestTiered' },
  { title: '最早待上传位点', dataIndex: 'earliestPendingUpload' },
];
</script>

<style scoped>
.toolbar { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 8px; margin: 12px 0; }
.ant-input-affix-wrapper { max-width: 200px; }
code, :deep(.ant-table-cell) { overflow-wrap: anywhere; }
p, .unknown { color: var(--console-text-secondary); }
p { font-size: 13px; }
.failed { color: var(--console-warning); }
</style>
