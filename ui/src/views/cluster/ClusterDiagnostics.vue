<template>
  <section>
    <header><h3>集群特性版本</h3><a-button size="small" :loading="loadingFeatures" @click="reloadFeatures">刷新</a-button></header>
    <a-alert v-if="featureError" type="warning" :message="featureError" />
    <a-spin v-else :spinning="loadingFeatures">
      <p v-if="features">特性 Epoch：{{ features.epoch ?? '未知' }}</p>
      <a-table size="small" row-key="name" :pagination="false" :data-source="features?.features ?? []" :columns="featureColumns">
        <template #bodyCell="{ column, record }">
          <template v-if="column.key === 'finalized'">{{ range(record.finalizedMin, record.finalizedMax) }}</template>
          <template v-if="column.key === 'supported'">{{ range(record.supportedMin, record.supportedMax) }}</template>
        </template>
      </a-table>
    </a-spin>
  </section>
  <section>
    <header><h3>KRaft 元数据仲裁</h3><a-button size="small" :loading="loadingQuorum" @click="reloadQuorum">刷新</a-button></header>
    <a-alert v-if="quorumError" type="warning" :message="quorumError" />
    <a-spin v-else :spinning="loadingQuorum">
      <p v-if="quorum">Leader ID：{{ quorum.leaderId < 0 ? '无 Leader' : quorum.leaderId }}　 Leader Epoch：{{ quorum.leaderEpoch }}　 高水位：{{ quorum.highWatermark }}</p>
      <a-table size="small" row-key="id" :pagination="false" :data-source="quorum?.replicas ?? []" :columns="replicaColumns">
        <template #bodyCell="{ column, text }">
          <template v-if="column.key === 'lastFetch' || column.key === 'lastCaughtUp'">{{ text == null ? '—' : new Date(text).toLocaleString() }}</template>
        </template>
      </a-table>
    </a-spin>
  </section>
</template>
<script setup lang="ts">
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface Feature { name: string; finalizedMin: number | null; finalizedMax: number | null; supportedMin: number | null; supportedMax: number | null }
interface Quorum { leaderId: number; leaderEpoch: string; highWatermark: string; replicas: { id: number; role: string; logEndOffset: string; lastFetch: number | null; lastCaughtUp: number | null }[] }
const { data: features, loading: loadingFeatures, error: featureError, refresh: reloadFeatures } =
  useDiagnostic<{ epoch: string | null; features: Feature[] }>(DiagnosticsApi.features);
const { data: quorum, loading: loadingQuorum, error: quorumError, refresh: reloadQuorum } = useDiagnostic<Quorum>(DiagnosticsApi.quorum);
function range(min: number | null, max: number | null) {
  return min == null || max == null ? '未报告' : min === max ? String(max) : `${min} – ${max}`;
}
const featureColumns = [{ title: '特性', dataIndex: 'name' }, { title: '集群生效级别', key: 'finalized' }, { title: '响应节点支持级别', key: 'supported' }];
const replicaColumns = [
  { title: '节点 ID', dataIndex: 'id' }, { title: '角色', dataIndex: 'role' }, { title: '日志末端位点', dataIndex: 'logEndOffset' },
  { title: '最近拉取', key: 'lastFetch', dataIndex: 'lastFetch' }, { title: '最近追平', key: 'lastCaughtUp', dataIndex: 'lastCaughtUp' },
];
</script>
<style scoped>
section { margin-top: 24px; text-align: left; }
header { display: flex; align-items: baseline; gap: 12px; }
</style>
