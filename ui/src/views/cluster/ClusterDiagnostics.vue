<template>
  <div class="diagnostics">
    <section class="cluster-panel" aria-labelledby="features-heading">
      <header class="panel-heading">
        <h2 id="features-heading"><SlidersOutlined aria-hidden="true" />集群特性版本</h2>
        <a-space>
          <a-button v-action:cluster:features:validate size="small" :disabled="!features?.features.length"
            @click="validating = true">更新预检</a-button>
          <a-button size="small" aria-label="刷新集群特性版本" :loading="loadingFeatures" @click="reloadFeatures">刷新</a-button>
        </a-space>
      </header>
      <a-alert v-if="featureError" type="warning" :message="featureError" />
      <a-spin v-else :spinning="loadingFeatures">
        <dl v-if="features" class="metrics">
          <div><dt>特性 Epoch</dt><dd>{{ features.epoch ?? '未知' }}</dd></div>
        </dl>
        <a-table size="small" row-key="name" table-layout="fixed" :pagination="false"
          :data-source="features?.features ?? []" :columns="featureColumns">
          <template #bodyCell="{ column, record }">
            <code v-if="column.dataIndex === 'name'" class="feature-name">
              <template v-for="(part, index) in record.name.split('.')" :key="index">
                <template v-if="index">.<wbr></template>{{ part }}
              </template>
            </code>
            <template v-else-if="column.key === 'finalized'">{{ range(record.finalizedMin, record.finalizedMax) }}</template>
            <template v-else-if="column.key === 'supported'">{{ range(record.supportedMin, record.supportedMax) }}</template>
          </template>
        </a-table>
      </a-spin>
      <FeatureValidation v-if="validating && features" :snapshot="features" :connection-id="connectionId"
        :cluster-name="clusterName" @close="validating = false" @readback="features = $event" />
    </section>

    <div class="controller-panels">
      <section class="cluster-panel" aria-labelledby="quorum-heading">
        <header class="panel-heading">
          <h2 id="quorum-heading"><ApartmentOutlined aria-hidden="true" />KRaft 元数据仲裁</h2>
          <a-button size="small" aria-label="刷新元数据仲裁" :loading="loadingQuorum" @click="reloadQuorum">刷新</a-button>
        </header>
        <a-alert v-if="quorumError" type="warning" :message="quorumError" />
        <a-spin v-else :spinning="loadingQuorum">
          <dl v-if="quorum" class="metrics">
            <div><dt>Leader ID</dt><dd>{{ quorum.leaderId < 0 ? '无 Leader' : quorum.leaderId }}</dd></div>
            <div><dt>Leader Epoch</dt><dd>{{ quorum.leaderEpoch }}</dd></div>
            <div><dt>高水位</dt><dd>{{ quorum.highWatermark }}</dd></div>
          </dl>
          <a-table size="small" row-key="id" :pagination="false" :scroll="{ x: 550 }"
            :data-source="quorum?.replicas ?? []" :columns="replicaColumns">
            <template #bodyCell="{ column, text }">
              <template v-if="column.key === 'lastFetch' || column.key === 'lastCaughtUp'">{{ text == null ? '—' : new Date(text).toLocaleString() }}</template>
            </template>
          </a-table>
        </a-spin>
      </section>

      <a-collapse class="api-panel" expand-icon-position="end">
        <a-collapse-panel key="controller-apis">
          <template #header>
            <span class="api-heading"><ApiOutlined aria-hidden="true" />Controller API 版本明细</span>
            <span class="api-purpose">查看各节点支持的协议版本，排查与管理台客户端的兼容性问题。</span>
          </template>
          <ControllerApiVersions />
        </a-collapse-panel>
      </a-collapse>
    </div>
  </div>
</template>
<script setup lang="ts">
import { ref } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { ApartmentOutlined, ApiOutlined, SlidersOutlined } from '@ant-design/icons-vue';
import { useDiagnostic } from '@/utils/use-diagnostic';
import { getClusterInfo } from '@/utils/local-cache';
import ControllerApiVersions from './ControllerApiVersions.vue';
import FeatureValidation from './FeatureValidation.vue';
import { range, type Features } from './features';

interface Quorum { leaderId: number; leaderEpoch: string; highWatermark: string; replicas: { id: number; role: string; logEndOffset: string; lastFetch: number | null; lastCaughtUp: number | null }[] }
const { id, clusterName } = getClusterInfo() ?? {};
const connectionId = String(id ?? '');
const validating = ref(false);
const { data: features, loading: loadingFeatures, error: featureError, refresh: reloadFeatures } =
  useDiagnostic<Features>(DiagnosticsApi.features);
const { data: quorum, loading: loadingQuorum, error: quorumError, refresh: reloadQuorum } = useDiagnostic<Quorum>(DiagnosticsApi.quorum);
const featureColumns = [
  { title: '特性', dataIndex: 'name', width: '51%' },
  { title: '集群生效级别', key: 'finalized', width: '21%' },
  { title: '响应节点支持级别', key: 'supported' },
];
const replicaColumns = [
  { title: '节点 ID', dataIndex: 'id' }, { title: '角色', dataIndex: 'role' }, { title: '日志末端位点', dataIndex: 'logEndOffset' },
  { title: '最近拉取', key: 'lastFetch', dataIndex: 'lastFetch' }, { title: '最近追平', key: 'lastCaughtUp', dataIndex: 'lastCaughtUp' },
];
</script>
<style scoped>
.diagnostics {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 3fr);
  align-items: start;
  gap: var(--panel-gap);
}
.controller-panels {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  min-width: 0;
  gap: var(--panel-gap);
}
.feature-name {
  font: 13px ui-monospace, Consolas, monospace;
  overflow-wrap: anywhere;
}
.metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 6px 24px;
  margin: 0 0 14px;
}
.metrics div {
  display: flex;
  align-items: baseline;
  gap: 8px;
}
.metrics dt, .api-purpose {
  color: #526373;
  font-size: 13px;
}
.metrics dd {
  margin: 0;
  color: #263947;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.api-panel {
  border-color: #dce3e7;
  border-radius: 10px;
  background: #f5f9f8;
}
.api-panel :deep(.ant-collapse-header) {
  align-items: center;
  padding: 14px var(--panel-padding);
}
.api-heading {
  display: flex;
  align-items: center;
  gap: 9px;
  color: #182a38;
  font-size: 16px;
  font-weight: 600;
}
.api-heading .anticon { color: #0f766e; }
.api-purpose { display: block; margin: 4px 0 0 25px; }
@media (max-width: 1050px) {
  .diagnostics { grid-template-columns: minmax(0, 1fr); }
}
</style>
