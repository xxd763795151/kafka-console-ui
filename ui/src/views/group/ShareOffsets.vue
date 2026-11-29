<template>
  <a-modal :open="true" :title="group + ' · 分区起始位点'" :footer="null" @cancel="$emit('close')">
    <a-alert v-if="error" type="warning" :message="error" />
    <a-table v-else :data-source="data ?? []" :loading="loading" :columns="columns"
      :row-key="(row: Offset) => row.topic + ':' + row.partition" :locale="{ emptyText: '没有已记录的分区位点' }">
      <template #bodyCell="{ text }">{{ text ?? '未记录' }}</template>
    </a-table>
  </a-modal>
</template>
<script setup lang="ts">
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
const props = defineProps<{ group: string }>();
defineEmits<{ close: [] }>();
interface Offset { topic: string; partition: number; startOffset: string | null }
const { data, loading, error } = useDiagnostic<Offset[]>(DiagnosticsApi.shareOffsets, { groupId: props.group });
const columns = [{ title: 'Topic', dataIndex: 'topic' }, { title: '分区', dataIndex: 'partition' }, { title: '起始位点', dataIndex: 'startOffset' }];
</script>
