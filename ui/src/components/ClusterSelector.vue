<template>
  <div class="current-cluster">
    当前集群
    <a-popover
      v-if="canSwitch"
      trigger="click"
      placement="bottomRight"
      :open="open"
      :arrow="false"
      :destroy-tooltip-on-hide="true"
      :overlay-inner-style="{ padding: '6px', width: '224px' }"
      @open-change="setOpen"
    >
      <button
        ref="trigger"
        type="button"
        class="cluster-tag"
        :title="current.clusterName"
        :aria-label="'切换集群，' + label"
        :aria-expanded="open"
        aria-haspopup="dialog"
      >
        <span class="cluster-name">{{ label }}</span>
        <DownOutlined class="chevron" aria-hidden="true" />
      </button>
      <template #content>
        <div role="dialog" aria-label="切换集群" @keydown="onKeydown" @focusout="onFocusOut">
          <a-input
            ref="searchInput"
            v-model:value="query"
            placeholder="搜索集群"
            aria-label="搜索集群"
          >
            <template #prefix><SearchOutlined class="search-icon" /></template>
          </a-input>
          <div class="cluster-list">
            <button
              v-for="cluster in matches"
              :key="cluster.id"
              type="button"
              class="cluster-option"
              :aria-pressed="cluster.id === current.id"
              @click="selectCluster(cluster)"
            >
              <span>{{ cluster.clusterName }}</span>
              <CheckOutlined v-if="cluster.id === current.id" aria-hidden="true" />
            </button>
            <div v-if="!matches.length" class="empty" role="status">{{ emptyText }}</div>
          </div>
        </div>
      </template>
    </a-popover>
    <span v-else class="cluster-tag" :title="current.clusterName">
      <span class="cluster-name">{{ current.clusterName || '—' }}</span>
    </span>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watchPostEffect } from 'vue';
import { CheckOutlined, DownOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { isAxiosError } from 'axios';
import store from '@/store';
import { CLUSTER } from '@/store/mutation-types';
import { KafkaClusterApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import { getClusterInfo, type ClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';

type ClusterResult = { code: number; data: ClusterInfo[] | ClusterInfo; msg: string };

const emit = defineEmits<{ loaded: [hint: string] }>();
const canSwitch = ref(isAuthorized('op:cluster-switch:switch'));
const current = computed(() => store.state.clusterInfo);
const trigger = ref<HTMLButtonElement>();
const searchInput = ref<{ focus: (options: FocusOptions) => void }>();
const open = ref(false);
const query = ref('');
const options = ref<ClusterInfo[]>([]);
const loading = ref(false);
const error = ref('');
const label = computed(() => current.value.clusterName || (loading.value ? '加载中…' : '选择集群'));
const matches = computed(() => {
  const term = query.value.trim().toLowerCase();
  return options.value.filter((cluster) => cluster.clusterName?.toLowerCase().includes(term));
});
const emptyText = computed(() => {
  if (loading.value) {
    return '加载中…';
  }
  return error.value || (options.value.length ? '未找到匹配的集群' : '暂无可用集群');
});
let disposed = false;

watchPostEffect((onCleanup) => {
  const input = searchInput.value;
  if (!open.value || !input) {
    return;
  }
  // Popover 挂载内容后的下一个任务才会显示输入框。
  const timer = window.setTimeout(() => input.focus({ preventScroll: true }));
  onCleanup(() => window.clearTimeout(timer));
});

function setOpen(visible: boolean) {
  open.value = visible;
  if (visible) {
    query.value = '';
    loadClusters(false);
  }
}

function closePanel() {
  open.value = false;
  trigger.value?.focus();
}

function selectCluster(cluster: ClusterInfo) {
  store.commit(CLUSTER.SWITCH, cluster);
  closePanel();
}

function onFocusOut(event: FocusEvent) {
  const panel = event.currentTarget as HTMLElement;
  if (
    event.relatedTarget instanceof Node &&
    !panel.contains(event.relatedTarget) &&
    event.relatedTarget !== trigger.value
  ) {
    open.value = false;
  }
}

function onKeydown(event: KeyboardEvent) {
  if (event.isComposing) {
    return;
  }
  if (event.key === 'Escape') {
    closePanel();
  } else if (event.key === 'Enter' && event.target instanceof HTMLInputElement) {
    event.preventDefault();
    if (matches.value.length) {
      selectCluster(matches.value[0]);
    }
  } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault();
    const panel = event.currentTarget as HTMLElement;
    const items = Array.from(panel.querySelectorAll<HTMLElement>('input, button'));
    const index = items.indexOf(event.target as HTMLElement);
    items[index + (event.key === 'ArrowDown' ? 1 : -1)]?.focus();
  }
}

async function fetchClusters() {
  if (canSwitch.value) {
    try {
      return await request<unknown, ClusterResult>(KafkaClusterApi.getClusterOptions);
    } catch (e) {
      // 登录后切换权限被收回时，退回到只读的默认集群。
      if (disposed || !isAxiosError(e) || e.response?.status !== 403) {
        throw e;
      }
      canSwitch.value = false;
    }
  }
  return request<unknown, ClusterResult>(KafkaClusterApi.peekClusterInfo);
}

async function loadClusters(initial: boolean) {
  if (loading.value) {
    return;
  }
  loading.value = true;
  error.value = '';
  options.value = [];
  try {
    const result = await fetchClusters();
    if (disposed) {
      return;
    }
    if (result.code !== 0) {
      if (canSwitch.value) {
        error.value = result.msg;
      }
      store.commit(CLUSTER.DELETE);
      return;
    }
    options.value = Array.isArray(result.data) ? result.data : [result.data];
    // 缓存只用于恢复仍可见的集群。展开时若权限已撤销，等待用户重新选择。
    const id = initial ? getClusterInfo()?.id : current.value.id;
    const match = options.value.find((cluster) => String(cluster.id) === String(id));
    const selected = match ?? (initial || !canSwitch.value ? options.value[0] : undefined);
    if (selected) {
      store.commit(CLUSTER.SWITCH, selected);
    } else {
      store.commit(CLUSTER.DELETE);
    }
  } catch {
    // HTTP 和网络错误由请求拦截器提示，不能用旧列表代替本次权限检查。
    error.value = canSwitch.value ? '加载失败，请重新展开集群列表' : '加载失败，请刷新页面';
    if (!disposed && (initial || !canSwitch.value)) {
      store.commit(CLUSTER.DELETE);
    }
  } finally {
    loading.value = false;
    if (!disposed) {
      const hint = options.value.length
        ? '请在右上角选择集群'
        : '暂无可用集群，请先配置集群或联系管理员分配权限';
      emit('loaded', error.value || hint);
    }
  }
}

onMounted(() => loadClusters(true));
onBeforeUnmount(() => {
  disposed = true;
});
</script>

<style scoped>
.current-cluster {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  white-space: nowrap;
}

.cluster-tag {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  max-width: 166px;
  height: 28px;
  padding: 0 8px 0 10px;
  border: 0;
  border-radius: 6px;
  background: var(--console-bg-subtle);
  color: var(--console-text-strong);
  font:
    14px ui-monospace,
    Consolas,
    monospace;
}

button.cluster-tag,
.cluster-option {
  cursor: pointer;
}

.cluster-name {
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
}

.chevron {
  font-size: 11px;
}

.cluster-tag[aria-expanded='true'] .chevron {
  transform: rotate(180deg);
}

button.cluster-tag:hover,
.cluster-tag[aria-expanded='true'],
.cluster-option[aria-pressed='true'] {
  color: var(--console-brand);
  background: var(--console-brand-bg);
}

.search-icon,
.empty {
  color: var(--console-text-muted);
}

.cluster-list {
  margin-top: 5px;
  max-height: 256px;
  overflow-y: auto;
}

.cluster-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
  min-height: 32px;
  padding: 5px 9px;
  border: 0;
  border-radius: 5px;
  color: var(--console-text-strong);
  background: transparent;
  text-align: left;
  overflow-wrap: anywhere;
}

.cluster-option[aria-pressed='true'] {
  font-weight: 600;
}

.cluster-option:hover {
  background: var(--console-bg-subtle);
}

button.cluster-tag:focus-visible,
.cluster-option:focus-visible {
  outline: 2px solid var(--console-brand);
  outline-offset: -2px;
}

.empty {
  padding: 8px;
  text-align: center;
}
</style>
