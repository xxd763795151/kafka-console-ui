<template>
  <div class="topology-status">
    <span v-if="loading" role="status">正在读取拓扑…</span>
    <span v-else-if="data?.status === 'AVAILABLE'">Broker 已保存客户端上报的拓扑</span>
    <a-button size="small" :loading="loading" @click="refresh">刷新拓扑</a-button>
  </div>
  <a-alert v-if="error" type="warning" :message="error" />
  <template v-else-if="data">
    <template v-if="data.status === 'AVAILABLE'">
      <a-empty v-if="!sections.length" description="此拓扑没有子拓扑或全局状态存储" />
      <section v-for="section in sections" :key="section.key" class="topology-section">
        <h4>{{ section.title }}</h4>
        <a-table
          :columns="columns"
          :data-source="section.nodes"
          row-key="name"
          size="small"
          :pagination="false"
          :scroll="{ x: 800 }"
          :locale="{ emptyText: '子拓扑没有节点' }"
        >
          <template #bodyCell="{ column, record }">
            <template v-if="column.key === 'resources'">
              <template v-if="record.type === 'Processor'">{{ record.stores.join('、') || '—' }}</template>
              <template v-else>{{ record.topics.join('、') || (record.type === 'Sink' ? '动态 Topic' : '未报告 Topic') }}</template>
            </template>
            <template v-else-if="column.key === 'predecessors' || column.key === 'successors'">
              {{ record[column.key].join('、') || '—' }}
            </template>
          </template>
        </a-table>
      </section>
    </template>
    <a-alert
      v-else
      :type="data.status === 'ERROR' ? 'warning' : 'info'"
      :message="statusText[data.status]"
      :description="data.status === 'NOT_STORED'
        ? '请核对 Broker 的 group.streams.topology.description.plugin.class，以及 Streams 客户端的 topology.description.push.enabled 和上报情况。'
        : undefined"
    />
  </template>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface TopologyNode {
  name: string;
  type: 'Source' | 'Processor' | 'Sink';
  topics: string[];
  stores: string[];
  predecessors: string[];
  successors: string[];
}

const statusText = {
  NOT_STORED: 'Broker 尚未存储此组的拓扑',
  ERROR: 'Broker 读取拓扑失败，请查看 Broker 日志',
  NOT_REQUESTED: 'Broker 返回了未请求拓扑的状态',
};
interface Topology {
  status: 'AVAILABLE' | keyof typeof statusText;
  subtopologies: { id: string; nodes: TopologyNode[] }[];
  globalStores: { source: TopologyNode; processor: TopologyNode }[];
}

const props = defineProps<{ group: string }>();
const { data, loading, error, refresh } = useDiagnostic<Topology>(DiagnosticsApi.streamsTopology, { groupId: props.group });
const sections = computed(() => {
  if (!data.value) {
    return [];
  }
  const { subtopologies, globalStores } = data.value;
  return [
    ...subtopologies.map(s => ({ key: 'sub-' + s.id, title: '子拓扑 ' + s.id, nodes: s.nodes })),
    ...globalStores.map(g => ({
      key: 'global-' + g.source.name,
      title: '全局状态存储 · ' + (g.processor.stores.join('、') || g.processor.name),
      nodes: [g.source, g.processor],
    })),
  ];
});
const columns = [
  { title: '节点名', dataIndex: 'name' },
  { title: '类型', dataIndex: 'type', width: 90 },
  { title: 'Topic / 状态存储', key: 'resources' },
  { title: '上游节点', key: 'predecessors' },
  { title: '下游节点', key: 'successors' },
];
</script>

<style scoped>
.topology-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.topology-section {
  margin-top: 16px;
  overflow-wrap: anywhere;
}
</style>
