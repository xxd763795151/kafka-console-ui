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
          <a-space wrap>
            <a-button v-action:cluster:quorum:add-voter size="small" :disabled="!quorum"
              @click="addingVoter = true">增加 Voter</a-button>
            <a-button v-action:cluster:controller:unregister size="small" :disabled="!quorum"
              @click="unregisteringController = true">注销 Controller</a-button>
            <a-button size="small" aria-label="刷新元数据仲裁" :loading="loadingQuorum" @click="reloadQuorum">刷新</a-button>
          </a-space>
        </header>
        <a-alert v-if="quorumError" type="warning" :message="quorumError" />
        <a-spin v-else :spinning="loadingQuorum">
          <dl v-if="quorum" class="metrics">
            <div><dt>Leader ID</dt><dd>{{ quorum.leaderId < 0 ? '无 Leader' : quorum.leaderId }}</dd></div>
            <div><dt>Leader Epoch</dt><dd>{{ quorum.leaderEpoch }}</dd></div>
            <div><dt>高水位</dt><dd>{{ quorum.highWatermark }}</dd></div>
          </dl>
          <a-table size="small" :row-key="replicaRowKey" :pagination="false" :scroll="{ x: canRemoveVoter ? 1136 : 1060 }"
            :data-source="quorum?.replicas ?? []" :columns="replicaColumns">
            <template #bodyCell="{ column, text, record }">
              <code v-if="column.key === 'directoryId' && text" class="mono-cell">{{ text }}</code>
              <template v-else-if="column.key === 'directoryId'">—</template>
              <div v-else-if="column.key === 'endpoints' && record.endpoints?.length" class="endpoint-cells">
                <code v-for="ep in record.endpoints" :key="ep" class="mono-cell">{{ ep }}</code>
              </div>
              <template v-else-if="column.key === 'endpoints'">—</template>
              <template v-else-if="column.key === 'lastFetch' || column.key === 'lastCaughtUp'">{{ text == null ? '—' : new Date(text).toLocaleString() }}</template>
              <template v-else-if="column.key === 'action'">
                <a-button v-if="record.role === 'Voter'" v-action:cluster:quorum:remove-voter type="link" size="small" danger
                  :disabled="voterCount <= 1" :title="voterCount <= 1 ? '仅剩 1 个 Voter 时不可移除' : undefined"
                  @click="removingVoter = record">移除</a-button>
                <template v-else>—</template>
              </template>
            </template>
          </a-table>
        </a-spin>
        <AddRaftVoter v-if="addingVoter && quorum" :quorum="quorum" :features="features" :connection-id="connectionId"
          :cluster-name="clusterName" @close="addingVoter = false" @readback="quorum = $event" />
        <RemoveRaftVoter v-if="removingVoter && quorum" :target="removingVoter" :quorum="quorum"
          :connection-id="connectionId" :cluster-name="clusterName" @close="removingVoter = null" @readback="quorum = $event" />
        <UnregisterController v-if="unregisteringController && quorum" :connection-id="connectionId"
          :cluster-name="clusterName" @close="unregisteringController = false" @readback="quorum = $event" />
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
import { computed, ref, shallowRef } from 'vue';
import Store from '@/store';
import { DiagnosticsApi } from '@/utils/api';
import { ApartmentOutlined, ApiOutlined, SlidersOutlined } from '@ant-design/icons-vue';
import { useDiagnostic } from '@/utils/use-diagnostic';
import { getClusterInfo } from '@/utils/local-cache';
import AddRaftVoter from './AddRaftVoter.vue';
import ControllerApiVersions from './ControllerApiVersions.vue';
import FeatureValidation from './FeatureValidation.vue';
import RemoveRaftVoter from './RemoveRaftVoter.vue';
import UnregisterController from './UnregisterController.vue';
import { range, type Features } from './features';
import type { Quorum, QuorumReplica } from './quorum';

const { id, clusterName } = getClusterInfo() ?? {};
const connectionId = String(id ?? '');
const validating = ref(false);
const addingVoter = ref(false);
const unregisteringController = ref(false);
const removingVoter = shallowRef<QuorumReplica | null>(null);
const { data: features, loading: loadingFeatures, error: featureError, refresh: reloadFeatures } =
  useDiagnostic<Features>(DiagnosticsApi.features);
const { data: quorum, loading: loadingQuorum, error: quorumError, refresh: reloadQuorum } = useDiagnostic<Quorum>(DiagnosticsApi.quorum);
const voterCount = computed(() => quorum.value?.replicas.filter(r => r.role === 'Voter').length ?? 0);
const canRemoveVoter = computed(() => {
  if (!Store.state.auth.enable) {
    return true;
  }
  const perms = Store.state.auth.permissions;
  if (Array.isArray(perms)) {
    return perms.includes('cluster:quorum:remove-voter');
  }
  return typeof perms === 'string' && perms.split(',').includes('cluster:quorum:remove-voter');
});
const replicaRowKey = (record: QuorumReplica) => `${record.role}-${record.id}-${record.directoryId ?? ''}`;
const featureColumns = [
  { title: '特性', dataIndex: 'name', width: '51%' },
  { title: '集群生效级别', key: 'finalized', width: '21%' },
  { title: '响应节点支持级别', key: 'supported' },
];
const baseReplicaColumns = [
  { title: '节点 ID', dataIndex: 'id', width: 74 },
  { title: '角色', dataIndex: 'role', width: 84 },
  { title: '目录 ID', key: 'directoryId', dataIndex: 'directoryId', width: 216 },
  { title: '监听地址', key: 'endpoints', dataIndex: 'endpoints', width: 256 },
  { title: '日志末端位点', dataIndex: 'logEndOffset', width: 112 },
  { title: '最近拉取', key: 'lastFetch', dataIndex: 'lastFetch', width: 160 },
  { title: '最近追平', key: 'lastCaughtUp', dataIndex: 'lastCaughtUp', width: 160 },
];
const replicaColumns = computed(() => canRemoveVoter.value
  ? [...baseReplicaColumns, { title: '操作', key: 'action', width: 76 }]
  : baseReplicaColumns);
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
.mono-cell {
  font: 13px ui-monospace, Consolas, monospace;
  white-space: nowrap;
}
.endpoint-cells {
  display: flex;
  flex-direction: column;
  gap: 2px;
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
  color: var(--console-text-secondary);
  font-size: 13px;
}
.metrics dd {
  margin: 0;
  color: var(--console-text-strong);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  overflow-wrap: anywhere;
}
.api-panel {
  border-color: var(--console-border);
  border-radius: 10px;
  background: var(--console-bg-tint);
}
.api-panel :deep(.ant-collapse-header) {
  align-items: center;
  padding: 14px var(--panel-padding);
}
.api-heading {
  display: flex;
  align-items: center;
  gap: 9px;
  color: var(--console-text-primary);
  font-size: 16px;
  font-weight: 600;
}
.api-heading .anticon { color: var(--console-brand); }
.api-purpose { display: block; margin: 4px 0 0 25px; }
@media (max-width: 1050px) {
  .diagnostics { grid-template-columns: minmax(0, 1fr); }
}
</style>
