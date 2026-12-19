<template>
  <a-modal :open="true" width="min(1080px, 96vw)" centered :footer="null" @cancel="$emit('close')">
    <template #title>
      <div class="heading">
        <span>Broker {{ brokerId }} · 磁盘与副本</span>
        <a-button size="small" :loading="loading" aria-label="刷新磁盘与副本" @click="refresh">
          <template #icon><ReloadOutlined /></template>刷新
        </a-button>
      </div>
    </template>
    <div class="storage">
      <a-alert v-if="error" type="warning" show-icon :message="error" />
      <div v-else-if="loading" class="loading"><a-spin /></div>
      <a-empty v-else-if="!directories.length" description="Broker 未报告日志目录" />
      <template v-else>
        <p class="note">容量按日志目录所在磁盘显示。多个目录可能共用同一块磁盘，副本大小仅统计本地日志。</p>
        <table class="directories" aria-label="日志目录与磁盘容量">
          <thead>
            <tr>
              <th scope="col">日志目录</th>
              <th scope="col">状态</th>
              <th scope="col">磁盘总容量</th>
              <th scope="col">磁盘可用空间</th>
              <th scope="col">本地副本大小</th>
              <th scope="col">副本数</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="dir in directories" :key="dir.path">
              <th scope="row"><code>{{ dir.path }}</code></th>
              <td v-if="dir.error" colspan="5" class="failed">{{ dir.error }}</td>
              <template v-else>
                <td v-if="dir.cordoned" class="cordoned">已停收新副本</td>
                <td v-else class="online">在线</td>
                <td :title="byteTitle(dir.totalBytes)">
                  <span class="mobile-label">磁盘总容量</span>{{ formatBytes(dir.totalBytes) }}
                </td>
                <td :title="byteTitle(dir.usableBytes)">
                  <span class="mobile-label">磁盘可用空间</span>
                  <div class="space">
                    {{ formatBytes(dir.usableBytes) }}
                    <span v-if="dir.availablePercent != null">{{ dir.availablePercent.toFixed(1) }}%</span>
                  </div>
                  <div v-if="dir.availablePercent != null" class="track">
                    <div :style="{ width: dir.availablePercent + '%' }"></div>
                  </div>
                </td>
                <td :title="byteTitle(dir.sizeBytes)">
                  <span class="mobile-label">本地副本大小</span>{{ formatBytes(dir.sizeBytes) }}
                </td>
                <td><span class="mobile-label">副本数</span>{{ dir.replicas.length }}</td>
              </template>
            </tr>
          </tbody>
        </table>

        <template v-if="replicas.length">
          <div class="toolbar">
            <h3>副本明细 <span>{{ filtered.length }}</span></h3>
            <a-select v-if="directories.length > 1" v-model:value="path" class="path-filter"
              :options="pathOptions" aria-label="筛选日志目录" :dropdown-match-select-width="false"
              :dropdown-style="{ maxWidth: '90vw' }" />
            <a-input v-model:value="query" allow-clear placeholder="搜索 Topic 或 Topic-分区号" aria-label="搜索副本">
              <template #prefix><SearchOutlined /></template>
            </a-input>
          </div>
          <a-table size="small" :row-key="replicaKey" :columns="replicaColumns" :data-source="filtered"
            :scroll="{ x: 760 }" :pagination="{ hideOnSinglePage: true, showSizeChanger: false, pageSize: 10 }"
            :locale="{ emptyText: '没有匹配的副本' }">
            <template #headerCell="{ column }">
              <template v-if="column.key === 'lag'">
                位点差
                <a-tooltip :trigger="['hover', 'focus', 'click']"
                  title="当前副本与分区高水位比较，迁移目标与当前副本的日志末端位点比较。">
                  <button type="button" class="hint" aria-label="位点差说明"><InfoCircleOutlined /></button>
                </a-tooltip>
              </template>
            </template>
            <template #bodyCell="{ column, record }">
              <code v-if="column.key === 'path'">{{ record.path }}</code>
              <span v-else-if="column.key === 'size'" :title="byteTitle(record.sizeBytes)">
                {{ formatBytes(record.sizeBytes) }}
              </span>
              <template v-else-if="column.key === 'lag'">{{ record.offsetLag ?? '未报告' }}</template>
              <template v-else-if="column.key === 'role'">{{ record.future ? '迁移目标' : '当前' }}</template>
            </template>
          </a-table>
        </template>
        <a-empty v-else-if="directories.some(dir => !dir.error)" description="可读取的目录中暂无副本" />
      </template>
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { InfoCircleOutlined, ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface LogReplica {
  topic: string;
  partition: number;
  sizeBytes: string;
  offsetLag: string | null;
  future: boolean;
}

interface LogDirectory {
  path: string;
  totalBytes: string | null;
  usableBytes: string | null;
  cordoned: boolean;
  error: string | null;
  replicas: LogReplica[];
}

const props = defineProps<{ brokerId: number }>();
defineEmits<{ close: [] }>();
const { data, loading, error, refresh } = useDiagnostic<LogDirectory[]>(DiagnosticsApi.brokerLogDirs, {
  brokerId: String(props.brokerId),
});
const query = ref('');
const path = ref('');
const directories = computed(() => (data.value ?? []).map(dir => ({
  ...dir,
  sizeBytes: dir.replicas.reduce((sum, replica) => sum + BigInt(replica.sizeBytes), 0n).toString(),
  availablePercent: dir.usableBytes != null && Number(dir.totalBytes) > 0
    ? Number(dir.usableBytes) / Number(dir.totalBytes) * 100 : null,
})));
const pathOptions = computed(() => [
  { value: '', label: '全部目录' },
  ...directories.value.filter(dir => !dir.error).map(dir => ({ value: dir.path, label: dir.path })),
]);
watch(data, dirs => {
  if (dirs && !dirs.some(dir => dir.path === path.value && !dir.error)) {
    path.value = '';
  }
});
const replicas = computed(() => directories.value.flatMap(dir =>
  dir.replicas.map(replica => ({ ...replica, path: dir.path }))));
const filtered = computed(() => {
  const search = query.value.trim().toLowerCase();
  return replicas.value.filter(row => {
    if (path.value && row.path !== path.value) {
      return false;
    }
    const topic = row.topic.toLowerCase();
    return topic.includes(search) || `${topic}-${row.partition}` === search;
  });
});

function replicaKey(row: LogReplica & { path: string }) {
  return `${row.path}/${row.topic}-${row.partition}`;
}

const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB', 'PiB', 'EiB'];
function formatBytes(bytes: string | null) {
  if (bytes == null) {
    return '未报告';
  }
  let value = Number(bytes);
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return `${Number(value.toFixed(2))} ${units[unit]}`;
}

function byteTitle(bytes: string | null) {
  return bytes == null ? undefined : `${bytes} B`;
}

const replicaColumns = [
  { title: 'Topic', dataIndex: 'topic', width: '24%' },
  { title: '分区', dataIndex: 'partition', width: 72 },
  { title: '日志目录', key: 'path' },
  { title: '本地大小', key: 'size', width: 125,
    sorter: (a: LogReplica, b: LogReplica) => Number(BigInt(a.sizeBytes) - BigInt(b.sizeBytes)) },
  { title: '位点差', key: 'lag', width: 105 },
  { title: '副本类型', key: 'role', width: 96 },
];
</script>

<style scoped>
.heading, .toolbar, .space {
  display: flex;
  align-items: center;
  gap: 8px 12px;
  flex-wrap: wrap;
}
.heading { padding-right: 28px; }
.storage {
  max-height: 75vh;
  overflow-y: auto;
  font-variant-numeric: tabular-nums;
}
.note, .space span, h3 span, .mobile-label {
  color: var(--console-text-secondary);
  font-size: 13px;
  font-weight: 400;
}
.note { margin: 0 0 14px; }
.directories { width: 100%; border-spacing: 0; text-align: left; }
.directories th, .directories td {
  padding: 9px 8px;
  border-bottom: 1px solid var(--console-border-divider);
}
.directories thead th { font-weight: 600; background: var(--console-bg-table-head-alt); white-space: nowrap; }
.directories tbody th { font-weight: 400; }
.directories td { white-space: nowrap; }
.directories .failed { white-space: normal; overflow-wrap: anywhere; }
.mobile-label { display: none; }
.space { justify-content: space-between; }
.track {
  margin-top: 5px;
  background: var(--console-track-bg);
}
.track, .track div { height: 5px; border-radius: 3px; }
.track div { background: var(--console-brand-strong); }
.storage code { overflow-wrap: anywhere; font-size: 13px; }
.online { color: var(--console-brand); }
.cordoned { color: var(--console-warning-alt); }
.failed { color: var(--console-danger-muted); }
.loading { padding: 42px; text-align: center; }
.toolbar { margin: 22px 0 12px; }
.hint { background: transparent; color: var(--console-text-secondary); border: 0; padding: 0 2px; cursor: help; }
h3 { margin: 0 auto 0 0; font-size: 16px; color: var(--console-text-primary); }
.path-filter, .toolbar .ant-input-affix-wrapper { width: min(100%, 240px); }
@media (max-width: 900px) {
  .directories, .directories tbody, .mobile-label { display: block; }
  .directories thead { display: none; }
  .directories tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) minmax(0, 1.25fr);
    gap: 8px 12px;
    padding: 12px 0;
    border-bottom: 1px solid var(--console-border);
  }
  .directories td, .directories th { padding: 0; border: 0; white-space: normal; }
  .directories .failed { grid-column: 1 / -1; }
  .directories .online, .directories .cordoned { text-align: right; }
}
@media (max-width: 630px) {
  .path-filter, .toolbar .ant-input-affix-wrapper { width: 100%; }
}
</style>
