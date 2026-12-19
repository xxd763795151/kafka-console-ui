<template>
  <a-form class="search-form" layout="vertical" :model="form" :disabled="loading" @finish="search">
    <div class="criteria">
      <a-form-item label="Topic" name="topic" :rules="[{ required: true, message: '请选择 Topic' }]">
        <a-select v-model:value="form.topic" show-search option-filter-prop="label" placeholder="请选择 Topic"
          :options="topicList.map(value => ({ value, label: String(value) }))" @change="changeTopic" />
      </a-form-item>
      <a-form-item label="分区">
        <a-select v-if="form.latest" mode="multiple" :value="selected" :max-tag-count="2"
          :options="partitionOptions" placeholder="请选择分区" @change="selectPartitions" />
        <a-select v-else v-model:value="partition" show-search option-filter-prop="label" :options="partitionOptions" />
      </a-form-item>
      <a-form-item label="最大扫描条数" name="filterNumber" :rules="[{ required: true, message: '请输入扫描条数' }]">
        <a-input-number v-model:value="form.filterNumber" :min="1" :max="100000" :precision="0" />
      </a-form-item>
      <a-form-item label="消息过滤">
        <a-select v-model:value="form.filter" :options="filters" @change="clearFilter" />
      </a-form-item>
    </div>

    <div class="range">
      <a-radio-group v-model:value="form.latest" button-style="solid" @change="syncPartitions">
        <a-radio-button :value="false">按时间</a-radio-button>
        <a-radio-button :value="true">每分区最近 N 条</a-radio-button>
      </a-radio-group>
      <template v-if="form.latest">
        <a-input-number v-model:value="form.latestCount" aria-label="每分区最近条数" :min="1" :max="1000" :precision="0" />
        <span class="hint">每分区最多 1,000 条，先取最近的可见消息，再过滤。分区内按位点倒序，不跨分区按时间排序。</span>
      </template>
      <template v-else>
        <a-range-picker v-model:value="form.time" show-time format="YYYY-MM-DD HH:mm:ss"
          :placeholder="['开始时间', '结束时间']" />
        <div class="shortcuts">
          <a-button v-for="item in shortcuts" :key="item.label" type="link" size="small"
            @click="setRange(item.minutes)">{{ item.label }}</a-button>
        </div>
      </template>
    </div>

    <div v-if="form.filter === 'body' || form.filter === 'key'" class="filter">
      <a-select v-model:value="form.format" aria-label="过滤类型" :options="formats" @change="form.regex = false" />
      <a-input v-model:value="form.value" :maxlength="form.regex ? 256 : undefined"
        :placeholder="filterHint" :aria-label="form.filter === 'key' ? 'Key 过滤值' : '消息体过滤值'" />
      <a-checkbox v-if="form.filter === 'body' && form.format === 'String'" v-model:checked="form.regex">
        正则匹配
      </a-checkbox>
      <span v-if="form.regex" class="hint">RE2/J，最多 256 个字符，正文超过 64 KiB 会跳过并提示。</span>
    </div>
    <div v-else-if="form.filter === 'header'" class="filter">
      <a-input v-model:value="form.headerKey" placeholder="消息头 Key" />
      <a-input v-model:value="form.headerValue" placeholder="UTF-8 值，留空仅检查 Key 是否存在" />
    </div>

    <div class="submit">
      <span class="hint">所有分区共享扫描上限，最多扫描 100,000 条，返回 5,000 条或 1 MiB 摘要，查询最长 15 秒。</span>
      <a-button type="primary" html-type="submit" :loading="loading || resolving" :disabled="resolving">搜索</a-button>
    </div>
  </a-form>

  <a-alert v-if="error" type="error" show-icon :message="error" />
  <template v-if="result">
    <div class="result">
      <strong>已扫描 {{ result.searchNum }} 条（上限 {{ result.scanLimit }}），返回 {{ result.realNum }} 条</strong>
      <span class="hint">{{ result.costMs }} ms</span>
    </div>
    <a-alert v-if="result.truncated" type="warning" show-icon message="本次查询不完整，返回条数不代表全部命中数">
      <template #description>
        <div>{{ result.truncationMessage }}</div>
        <div v-if="result.failedPartitions?.length">
          失败分区
          <span v-for="fp in result.failedPartitions" :key="fp.partition"> {{ fp.partition }}（{{ fp.reason }}）</span>
        </div>
      </template>
    </a-alert>
    <details v-if="result.windows" class="windows">
      <summary>每分区最近 {{ result.latestCount }} 条 · {{ windowSummary }}（过滤前）</summary>
      <ul>
        <li v-for="w in result.windows" :key="w.partition">
          分区 {{ w.partition }} · {{ w.visible }} 条可见消息 · {{ windowLabels[w.status] }}
        </li>
      </ul>
    </details>
    <MessageList :data="result.data" :topic-list="topicList" />
  </template>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import dayjs, { type Dayjs } from "dayjs";
import { useRoute } from "vue-router";
import { KafkaMessageApi } from "@/utils/api";
import type { MessageSummary } from "@/utils/message-export";
import MessageList from "./MessageList.vue";
import { useMessageSearch } from "./useMessageSearch";

defineProps<{ topicList: string[] }>();

const windowLabels = {
  FILLED: "已取满", EXHAUSTED: "已读到分区起点", LOOKBACK_LIMIT: "达到回溯上限", INCOMPLETE: "查询中断",
};
interface SearchResult {
  realNum: number;
  searchNum: number;
  costMs: number;
  scanLimit: number;
  truncated: boolean;
  truncationMessage?: string;
  failedPartitions: { partition: number; reason: string }[];
  latestCount?: number;
  windows?: { partition: number; visible: number; status: keyof typeof windowLabels }[];
  data: MessageSummary[];
}

const route = useRoute();
const filters = [
  { value: "none", label: "不启用过滤" }, { value: "key", label: "根据 Key 过滤" },
  { value: "body", label: "根据消息体过滤" }, { value: "header", label: "根据消息头过滤" },
];
const shortcuts = [
  { label: "最近 5 分钟", minutes: 5 }, { label: "15 分钟", minutes: 15 },
  { label: "1 小时", minutes: 60 }, { label: "6 小时", minutes: 360 }, { label: "今天", minutes: 0 },
];
const formats = ["String", "Integer", "Long", "Float", "Double"].map(value => ({ value }));
const form = reactive({
  topic: undefined as string | undefined,
  time: undefined as [Dayjs, Dayjs] | undefined,
  latest: false,
  latestCount: 50,
  filterNumber: 5000,
  filter: "none",
  format: "String",
  value: "",
  regex: false,
  headerKey: "",
  headerValue: "",
});
const partition = ref(-1);
const selected = ref([-1]);
const { result, error, loading, resolving, partitionOptions, loadPartitions, clearResult, runSearch } =
  useMessageSearch<SearchResult>(KafkaMessageApi.searchByTime, () => {
    form.topic = undefined;
    partition.value = -1;
    selected.value = [-1];
  });
const filterHint = computed(() => {
  if (form.regex) {
    return "输入正则表达式";
  }
  return (form.filter === "key" ? "Key" : "消息体") + (form.format === "String" ? "包含文本" : "精确数值");
});
const windowSummary = computed(() => {
  const totals = new Map<string, number>();
  for (const row of result.value?.windows ?? []) {
    const label = windowLabels[row.status];
    totals.set(label, (totals.get(label) ?? 0) + 1);
  }
  return Array.from(totals, ([label, count]) => count + " 个分区" + label).join("，");
});

function setRange(minutes: number) {
  const now = dayjs();
  form.time = [minutes ? now.subtract(minutes, "minute") : now.startOf("day"), now];
}

function clearFilter() {
  form.regex = false;
  form.format = "String";
  form.value = form.headerKey = form.headerValue = "";
}

function syncPartitions() {
  clearResult();
  if (form.latest) {
    selected.value = [partition.value];
  } else {
    partition.value = selected.value.length === 1 ? selected.value[0] : -1;
  }
}

function selectPartitions(ids: number[]) {
  selected.value = ids.at(-1) === -1 ? [-1] : ids.filter(id => id !== -1);
}

function changeTopic(topic: string) {
  partition.value = -1;
  selected.value = [-1];
  return loadPartitions(topic);
}

function validate() {
  if (form.latest && (!selected.value.length || !form.latestCount)) {
    return "请选择分区并输入每分区最近条数";
  }
  if (!form.latest && (!form.time?.[0] || !form.time?.[1])) {
    return "请选择查询时间范围";
  }
  if ((form.filter === "body" || form.filter === "key") &&
      (!form.value || (!form.regex && form.filter === "body" && !form.value.trim()))) {
    return form.regex ? "请输入正则表达式" : "请输入" + filterHint.value;
  }
  if (form.filter === "header" && !form.headerKey.trim()) {
    return "请输入消息头 Key";
  }
  return "";
}

async function search() {
  const problem = validate();
  if (problem) {
    clearResult();
    error.value = problem;
    return;
  }
  const { topic, latest, latestCount, filterNumber, filter, value, regex, headerKey, headerValue, format } = form;
  await runSearch({
    topic, latest, filterNumber, filter,
    ...(latest ? { latestCount, partition: -1, partitions: selected.value.includes(-1) ? undefined : selected.value }
      : { partition: partition.value, startTime: form.time[0].valueOf(), endTime: form.time[1].valueOf() }),
    ...(filter === "body" && { value, valueDeserializer: format, regex }),
    ...(filter === "key" && { value, keyDeserializer: format }),
    ...(filter === "header" && { headerKey, headerValue }),
  });
}

onMounted(async () => {
  const { dlqTopic, shareGroup } = route.query;
  if (typeof dlqTopic === "string" && dlqTopic && typeof shareGroup === "string" && shareGroup) {
    form.topic = dlqTopic;
    setRange(60);
    form.filter = "header";
    form.headerKey = "__dlq.errors.group";
    form.headerValue = shareGroup;
    await changeTopic(dlqTopic);
    if (form.topic === dlqTopic && form.headerValue === shareGroup) {
      await search();
    }
  }
});
</script>

<style scoped>
.search-form {
  padding: 18px 20px;
  margin-bottom: 16px;
  background: var(--console-bg-search);
  border: 1px solid var(--console-border);
  border-radius: 8px;
}
.criteria {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(0, 1.3fr) 150px minmax(170px, 1fr);
  gap: 14px;
}
.criteria .ant-form-item { min-width: 0; margin-bottom: 0; }
.criteria .ant-input-number { width: 100%; }
.range, .filter, .shortcuts, .submit, .result {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}
.range, .filter, .submit, .windows { margin-top: 14px; }
.range .ant-picker { flex: 0 1 380px; min-width: 0; }
.shortcuts { gap: 2px; }
.filter .ant-select { width: 125px; }
.filter .ant-input { flex: 1 1 200px; min-width: 0; }
.filter .ant-checkbox-wrapper { white-space: nowrap; }
.submit {
  padding-top: 14px;
  border-top: 1px solid var(--console-border-divider);
  justify-content: space-between;
}
.hint, .windows { font-size: 13px; color: var(--console-text-secondary); }
.result { margin-bottom: 10px; }
.windows summary { cursor: pointer; }
.windows ul { max-height: 165px; overflow: auto; margin: 8px 0; }
@media (max-width: 960px) {
  .criteria { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
@media (max-width: 560px) {
  .search-form { padding: 14px; }
  .criteria { grid-template-columns: minmax(0, 1fr); }
  .submit .ant-btn, .filter .ant-select { width: 100%; }
  .filter .ant-input { flex-basis: 100%; }
}
</style>
