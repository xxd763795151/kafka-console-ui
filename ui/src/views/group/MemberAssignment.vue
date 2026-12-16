<template>
  <a-popover v-if="items?.length" trigger="click" placement="bottomRight">
    <template #title>
      <a-typography-text :copyable="{ text: items.join(', ') }">
        {{ summary }}
        <template #copyableTooltip="{ copied }">{{ copied ? '已复制' : '复制完整列表' }}</template>
      </a-typography-text>
    </template>
    <template #content>
      <div class="assignment-list">
        <div v-for="{ name, ids } in groups" :key="name" class="assignment-group">
          <strong>{{ name }}</strong>
          <div>{{ ids.join(', ') }}</div>
        </div>
      </div>
    </template>
    <button type="button" class="assignment" :aria-label="'查看分配详情，' + summary">
      <template v-if="groups.length === 1">
        <span class="name">{{ groups[0].name }}</span>
        <span class="ranges">{{ ranges }}</span>
      </template>
      <span v-else class="name">{{ tasks ? items.length + ' 个任务' : summary }}</span>
      <DownOutlined />
    </button>
  </a-popover>
  <span v-else>{{ tasks ? '—' : '无' }}</span>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { DownOutlined } from '@ant-design/icons-vue';

const props = defineProps<{ items?: string[]; tasks?: boolean }>();

// DiagnosticsService 已按 Topic 或子拓扑分组，并按分区号升序返回。
const groups = computed(() => {
  const result: { name: string; ids: number[] }[] = [];
  for (const item of props.items ?? []) {
    const separator = item.lastIndexOf(':');
    const name = item.slice(0, separator);
    let group = result[result.length - 1];
    if (group?.name !== name) {
      group = { name, ids: [] };
      result.push(group);
    }
    group.ids.push(Number(item.slice(separator + 1)));
  }
  return result;
});

const summary = computed(() =>
  props.tasks
    ? `${groups.value.length} 个子拓扑 · ${props.items?.length} 个任务`
    : `${groups.value.length} 个 Topic · ${props.items?.length} 个分区`,
);

const ranges = computed(() => {
  const { ids } = groups.value[0];
  const result: string[] = [];
  let start = ids[0];
  for (let i = 0; i < ids.length; i++) {
    if (ids[i + 1] === ids[i] + 1) {
      continue;
    }
    result.push(start === ids[i] ? String(start) : `${start}–${ids[i]}`);
    start = ids[i + 1];
  }
  return result.join(', ');
});
</script>

<style scoped>
.assignment {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  width: 100%;
  padding: 0;
  border: 0;
  background: none;
  color: var(--console-brand);
  cursor: pointer;
}

.name,
.ranges {
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

.ranges {
  flex: none;
  max-width: 48%;
  padding: 0 6px;
  border-radius: 4px;
  background: var(--console-brand-bg);
  font-variant-numeric: tabular-nums;
}

.assignment .anticon {
  font-size: 10px;
}

.assignment-list {
  max-width: min(460px, 75vw);
  max-height: 40vh;
  overflow: auto;
  overflow-wrap: anywhere;
}

.assignment-group + .assignment-group {
  margin-top: 8px;
}
</style>
