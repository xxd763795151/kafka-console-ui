<template>
  <a-modal
    :title="`${nodeRole} ${nodeId} · API 版本兼容性`"
    :open="true"
    width="min(880px, 96vw)"
    centered
    :footer="null"
    @cancel="$emit('close')"
  >
    <template v-if="apiDetails">
      <div class="toolbar">
        <a-input v-model:value="query" allow-clear placeholder="搜索 API 名称或编号" aria-label="搜索 API 名称或编号">
          <template #prefix><SearchOutlined /></template>
        </a-input>
        <div class="filters" role="group" aria-label="兼容性筛选">
          <button type="button" :aria-pressed="!onlyUnavailable" @click="onlyUnavailable = false">
            全部 ({{ apiDetails.length }})
          </button>
          <button type="button" :aria-pressed="onlyUnavailable" @click="onlyUnavailable = true">
            仅看不可用 ({{ unavailableCount }})
          </button>
        </div>
      </div>

      <div ref="scrollArea" class="results" tabindex="0" role="region" aria-label="API 版本明细">
        <table v-if="rows.length" :aria-label="`${nodeRole} API 兼容性`">
          <thead>
            <tr>
              <th scope="col">API 名称</th>
              <th scope="col">API Key</th>
              <th scope="col">{{ nodeRole }} 支持范围</th>
              <th scope="col">
                客户端可用版本
                <a-tooltip :trigger="['hover', 'focus', 'click']" :title="`当前客户端与该 ${nodeRole} 共同支持的最高 API 版本。`">
                  <button type="button" class="version-hint" aria-label="客户端可用版本说明">
                    <InfoCircleOutlined />
                  </button>
                </a-tooltip>
              </th>
              <th scope="col">状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="api in rows" :key="api.apiKey">
              <th scope="row" class="api-name">{{ api.name }} <small>#{{ api.apiKey }}</small></th>
              <td class="api-key">{{ api.apiKey }}</td>
              <td class="broker-range"><span class="mobile-label">{{ nodeRole }} </span>{{ formatRange(api) }}</td>
              <td class="client-version"><span class="mobile-label">客户端可用 </span>{{ api.usableVersion ?? '—' }}</td>
              <td class="status">
                <span :class="{ unavailable: api.status !== 'USABLE' }">{{ statusLabels[api.status] }}</span>
              </td>
            </tr>
          </tbody>
        </table>
        <a-empty v-else :image="Empty.PRESENTED_IMAGE_SIMPLE" :description="emptyMessage" />
      </div>
    </template>
    <div v-else class="results legacy" tabindex="0" aria-label="API 版本明细">
      <ul v-if="versionInfo?.length">
        <li v-for="line in versionInfo" :key="line">{{ line.trim() }}</li>
      </ul>
      <a-empty v-else :image="Empty.PRESENTED_IMAGE_SIMPLE" description="暂无 API 版本信息" />
    </div>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { Empty } from 'ant-design-vue';
import { InfoCircleOutlined, SearchOutlined } from '@ant-design/icons-vue';
import type { ApiDetail } from './broker-api';

const props = defineProps<{ nodeRole: 'Broker' | 'Controller'; nodeId: number; apiDetails?: ApiDetail[]; versionInfo?: string[] }>();
defineEmits<{ close: [] }>();
const query = ref('');
const onlyUnavailable = ref(false);
const scrollArea = ref<HTMLElement>();
const statusLabels: Record<ApiDetail['status'], string> = {
  USABLE: '可用',
  NOT_ADVERTISED: '节点未报告',
  NODE_TOO_OLD: '节点版本范围偏低',
  NODE_TOO_NEW: '节点版本范围偏高',
  UNKNOWN_API: '客户端未知',
};

const unavailableCount = computed(() => props.apiDetails?.filter(api => api.status !== 'USABLE').length ?? 0);
const rows = computed(() => {
  const term = query.value.trim().toLowerCase();
  const key = /^#?\d+$/.test(term) ? Number(term.replace('#', '')) : undefined;
  return (props.apiDetails ?? []).filter(api =>
    (!onlyUnavailable.value || api.status !== 'USABLE') &&
    (key === undefined ? api.name.toLowerCase().includes(term) : api.apiKey === key)
  );
});
const emptyMessage = computed(() => {
  if (query.value.trim()) {
    return '没有匹配的 API';
  }
  return onlyUnavailable.value ? '没有不可用的 API' : '暂无 API 版本信息';
});

watch([query, onlyUnavailable], () => {
  if (scrollArea.value) {
    scrollArea.value.scrollTop = 0;
  }
});

function formatRange({ minVersion, maxVersion }: ApiDetail) {
  if (minVersion == null || maxVersion == null) {
    return '—';
  }
  return minVersion === maxVersion ? String(minVersion) : `${minVersion}–${maxVersion}`;
}
</script>

<style scoped>
.toolbar,
.filters {
  display: flex;
  align-items: center;
  gap: 8px;
}
.toolbar {
  flex-wrap: wrap;
  justify-content: space-between;
  margin: 16px 0 12px;
}
.toolbar .ant-input-affix-wrapper {
  flex: 1 1 210px;
  max-width: 340px;
}
.filters {
  gap: 2px;
  padding: 3px;
  background: var(--console-bg-subtle);
  border-radius: 7px;
}
.filters button,
.version-hint {
  border: 0;
  background: transparent;
  color: var(--console-text-secondary);
  cursor: pointer;
}
.filters button {
  padding: 3px 9px;
  border-radius: 5px;
}
.filters button[aria-pressed='true'] {
  color: var(--console-brand-deep);
  background: var(--console-bg-surface);
  font-weight: 600;
}
.version-hint { padding: 0 2px; }
.results {
  height: min(52vh, 480px);
  overflow: auto;
  overscroll-behavior: contain;
  border: 1px solid var(--console-border);
  border-radius: 8px;
}
table { width: 100%; border-spacing: 0; }
th, td {
  padding: 7px 10px;
  border-bottom: 1px solid var(--console-border-divider);
  text-align: left;
}
thead th {
  position: sticky;
  top: 0;
  z-index: 1;
  background: var(--console-bg-table-head);
  color: var(--console-text-nav);
  font-weight: 600;
  white-space: nowrap;
}
.api-name, .api-key, .broker-range, .client-version, .legacy {
  font-family: ui-monospace, Consolas, monospace;
  font-variant-numeric: tabular-nums;
}
.api-name { font-weight: 500; overflow-wrap: anywhere; }
.status { color: var(--console-text-secondary); }
.unavailable {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--console-warning-bg);
  color: var(--console-warning-text);
}
.mobile-label, .api-name small { display: none; }
.legacy { padding: 10px; overflow-wrap: anywhere; }
.legacy ul { margin: 0; padding-left: 20px; }

@media (max-width: 720px) {
  .toolbar .ant-input-affix-wrapper { max-width: none; }
  table, tbody { display: block; }
  thead, .api-key { display: none; }
  tbody tr {
    display: grid;
    grid-template-columns: minmax(0, 1fr) auto;
    gap: 3px 8px;
    padding: 8px 10px;
    border-bottom: 1px solid var(--console-border-divider);
  }
  th, td { padding: 0; border: 0; }
  .api-name { grid-area: 1 / 1; }
  .status { grid-area: 1 / 2; text-align: right; }
  .broker-range { grid-area: 2 / 1; }
  .client-version { grid-area: 2 / 2; text-align: right; }
  .mobile-label, .api-name small { display: inline; color: var(--console-text-secondary); }
  .status, .broker-range, .client-version { font-size: 12px; }
}
</style>
