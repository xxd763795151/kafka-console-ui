<template>
  <a-modal :open="true" :title="group + ' · ' + type + ' 成员'" width="90%" :footer="null" @cancel="$emit('closeConsumerMemberDialog')">
    <a-alert v-if="error" type="warning" :message="error" />
    <a-table v-else :columns="columns" :data-source="data ?? []" :loading="loading" row-key="memberId"
      :locale="{ emptyText: '组内没有成员' }" :scroll="{ x: 'max-content' }">
      <template #bodyCell="{ column, record, text }">
        <template v-if="column.dataIndex === 'tasks' || column.dataIndex === 'targetTasks'">
          <div v-for="task in taskKinds" :key="task.key">{{ task.label }}：{{ record[column.dataIndex]?.[task.key]?.join(', ') || '—' }}</div>
        </template>
        <template v-else-if="Array.isArray(text)">{{ text.join(', ') || '无' }}</template>
        <template v-else>{{ text ?? '—' }}</template>
      </template>
    </a-table>
  </a-modal>
</template>

<script setup lang="ts">
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
const props = defineProps<{ group: string; type: string }>();
defineEmits<{ closeConsumerMemberDialog: [] }>();
const { data, loading, error } = useDiagnostic<Record<string, unknown>[]>(DiagnosticsApi.members, { groupId: props.group, type: props.type });
const taskKinds = [{ key: 'active', label: '活跃' }, { key: 'standby', label: '备用' }, { key: 'warmup', label: '预热' }];
const columns = [
  { title: '成员 ID', dataIndex: 'memberId' }, { title: '客户端 ID', dataIndex: 'clientId' },
  { title: '主机', dataIndex: 'host' },
  ...(props.type === 'Share' ? [] : [{ title: '实例 ID', dataIndex: 'instanceId' }]),
  ...(props.type === 'Classic' ? [] : [{ title: '成员 Epoch', dataIndex: 'epoch' }]),
  ...(props.type === 'Streams' ? [{ title: '当前任务', dataIndex: 'tasks' }, { title: '目标任务', dataIndex: 'targetTasks' }]
    : [{ title: '当前分区', dataIndex: 'partitions' }]),
  ...(props.type === 'Consumer' ? [{ title: '目标分区', dataIndex: 'targetPartitions' }] : []),
];
</script>
