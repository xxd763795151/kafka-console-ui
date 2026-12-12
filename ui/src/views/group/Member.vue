<template>
  <a-modal
    :open="true"
    width="min(1280px, 94vw)"
    :footer="null"
    @cancel="$emit('closeConsumerMemberDialog')"
  >
    <template #title>
      <div class="member-title">{{ group }} · {{ type }} {{ type === 'Streams' ? '成员与拓扑' : '成员' }}</div>
    </template>
    <a-alert v-if="error" type="warning" :message="error" />
    <a-table
      v-else
      :columns="columns"
      :data-source="data ?? []"
      :loading="loading"
      row-key="memberId"
      size="middle"
      table-layout="fixed"
      :locale="{ emptyText: '组内没有成员' }"
      :pagination="{ hideOnSinglePage: true }"
      :scroll="{ x: tableWidth }"
    >
      <template #bodyCell="{ column, text }">
        <template v-if="column.dataIndex === 'tasks' || column.dataIndex === 'targetTasks'">
          <div v-for="task in taskKinds" :key="task.key" class="task">
            {{ task.label }}：
            <MemberAssignment :items="text?.[task.key]" tasks />
          </div>
        </template>
        <MemberAssignment v-else-if="Array.isArray(text)" :items="text" />
        <a-typography-text
          v-else-if="typeof text === 'string' && text"
          class="identifier"
          :copyable="{ text }"
        >
          <a-tooltip :title="text" :overlay-style="{ maxWidth: 'min(540px, 90vw)' }">
            <span class="identifier-value">
              <span class="identifier-prefix">{{ text.slice(0, -8) }}</span>
              <span>{{ text.slice(-8) }}</span>
            </span>
          </a-tooltip>
          <template #copyableTooltip="{ copied }">{{ copied ? '已复制' : '复制' }}</template>
        </a-typography-text>
        <template v-else>{{ text ?? '—' }}</template>
      </template>
    </a-table>
    <a-collapse v-if="type === 'Streams'" class="topology-panel">
      <a-collapse-panel key="topology" header="可读拓扑">
        <StreamsTopology :group="group" />
      </a-collapse-panel>
    </a-collapse>
  </a-modal>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import MemberAssignment from './MemberAssignment.vue';
import StreamsTopology from './StreamsTopology.vue';

const props = defineProps<{ group: string; type: string }>();
defineEmits<{ closeConsumerMemberDialog: [] }>();
const { data, loading, error } = useDiagnostic<Record<string, unknown>[]>(DiagnosticsApi.members, {
  groupId: props.group,
  type: props.type,
});
const taskKinds = [
  { key: 'active', label: '活跃' },
  { key: 'standby', label: '备用' },
  { key: 'warmup', label: '预热' },
];
const columns = computed(() => {
  const result = [
    { title: '成员 ID', dataIndex: 'memberId', width: 182 },
    { title: '客户端 ID', dataIndex: 'clientId', width: 166 },
    { title: '主机', dataIndex: 'host', width: 142 },
  ];
  if (props.type !== 'Share' && data.value?.some((m) => m.instanceId != null)) {
    result.push({ title: '实例 ID', dataIndex: 'instanceId', width: 136 });
  }
  if (props.type !== 'Classic' && data.value?.some((m) => m.epoch != null)) {
    result.push({ title: '成员 Epoch', dataIndex: 'epoch', width: 104 });
  }
  if (props.type === 'Streams') {
    result.push(
      { title: '当前任务', dataIndex: 'tasks', width: 175 },
      { title: '目标任务', dataIndex: 'targetTasks', width: 175 },
    );
  } else {
    result.push({ title: '当前分区', dataIndex: 'partitions', width: 175 });
    if (props.type === 'Consumer') {
      result.push({ title: '目标分区', dataIndex: 'targetPartitions', width: 175 });
    }
  }
  return result;
});
const tableWidth = computed(() => columns.value.reduce((sum, column) => sum + column.width, 0));
</script>

<style scoped>
.topology-panel {
  margin-top: 16px;
}

.member-title {
  padding-right: 28px;
  overflow-wrap: anywhere;
}

.identifier,
.identifier-value,
.task {
  display: flex;
  align-items: center;
  white-space: nowrap;
}

.identifier-value {
  min-width: 0;
}

.identifier-prefix {
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
