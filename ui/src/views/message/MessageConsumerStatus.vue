<template>
  <section v-action:message:detail aria-label="消费状态" class="consumer-status">
    <h4>消费状态</h4>
    <div class="controls">
      <a-input
        v-model:value="groupId"
        placeholder="输入消费组 ID"
        aria-label="消费组 ID"
        allow-clear
        :disabled="!!pending"
        @pressEnter="query(false)"
      />
      <a-button
        type="primary"
        :loading="pending === 'single'"
        :disabled="!groupId.trim() || pending === 'all'"
        @click="query(false)"
      >查询</a-button>
      <a-button :loading="pending === 'all'" :disabled="pending === 'single'" @click="query(true)">
        查询全部消费组
      </a-button>
    </div>
    <div class="hint" role="status">
      <span v-if="pending">{{ pending === 'all' && !confirmed ? '正在检查可见消费组…' : '正在查询提交位点…' }}</span>
      <span v-else-if="preview">等待确认 · {{ preview.total }} 个可见消费组</span>
      <span v-else-if="!result && !error">未查询</span>
      <span v-else-if="result && !result.total">当前无可见消费组</span>
      <span v-else-if="result && queriedAll && result.rows.length">
        {{ result.warning ? '已确认' : '共' }} {{ result.rows.length }} 个消费组在此 Topic 有提交记录
      </span>
      <span v-else-if="result && queriedAll && !result.warning">未找到在此 Topic 有提交记录的消费组</span>
      <span v-else-if="result && !queriedAll">指定消费组的查询结果</span>
      <span v-if="!error">提交进度超过此消息，不能证明业务处理成功。</span>
    </div>
    <a-alert v-if="error" type="error" show-icon :message="error" />
    <a-alert v-else-if="result?.warning" type="warning" show-icon :message="result.warning" />
    <a-table
      v-if="result?.rows.length"
      :data-source="result.rows"
      row-key="groupId"
      :columns="columns"
      :pagination="{ pageSize: 5, hideOnSinglePage: true, showSizeChanger: false }"
      size="small"
      :scroll="{ x: 480 }"
      bordered
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'committedOffset'">{{ record.committedOffset ?? '—' }}</template>
        <template v-else-if="column.key === 'status'">
          <a-tag v-if="record.status === 'consumed'" color="success">提交进度已超过此消息</a-tag>
          <a-tag v-else-if="record.status === 'unconsume'" color="processing">提交进度尚未超过此消息</a-tag>
          <a-tag v-else-if="record.status === 'no_commit'">当前分区无提交记录</a-tag>
          <span v-else class="failure">查询失败 · {{ record.error }}</span>
        </template>
      </template>
    </a-table>
    <a-modal
      title="查询全部消费组"
      :open="!!preview"
      ok-text="继续查询"
      cancel-text="取消"
      @ok="query(true, preview?.confirmationToken)"
      @cancel="preview = undefined"
    >
      将检查当前可见的 <strong>{{ preview?.total }}</strong> 个消费组，只显示在
      <strong>{{ topic }}</strong> 有提交记录的组及其在分区 {{ partition }} 的进度。
      查询可能增加集群负载，是否继续？
    </a-modal>
  </section>
</template>

<script setup lang="ts">
import { ref } from "vue";
import request from "@/utils/request";
import { KafkaMessageApi } from "@/utils/api";

interface Result {
  total: number;
  confirmationToken?: string;
  warning?: string;
  rows: { groupId: string; committedOffset: string | null; status: string; error?: string }[];
}

const props = defineProps<{ topic: string; partition: number; offset: number }>();
const groupId = ref("");
const queriedAll = ref(false);
const pending = ref<"single" | "all">();
const confirmed = ref(false);
const result = ref<Result>();
const preview = ref<Result>();
const error = ref("");
const columns = [
  { title: "消费组", dataIndex: "groupId", key: "groupId" },
  { title: "已提交位点", key: "committedOffset", width: 140 },
  { title: "当前分区的提交进度", key: "status", width: 210 },
];

async function query(all: boolean, confirmationToken?: string) {
  if (pending.value || (!all && !groupId.value.trim())) {
    return;
  }
  pending.value = all ? "all" : "single";
  queriedAll.value = all;
  confirmed.value = !!confirmationToken;
  result.value = preview.value = undefined;
  error.value = "";
  try {
    const res = await request<unknown, { code: number; msg: string; data: Result }>({
      ...KafkaMessageApi.consumerStatus,
      data: { ...props, all, groupId: all ? undefined : groupId.value, confirmationToken },
    });
    if (res.code !== 0) {
      error.value = res.msg;
    } else if (res.data.confirmationToken) {
      preview.value = res.data;
    } else {
      result.value = res.data;
    }
  } catch {
    error.value = "消费状态查询失败，请检查权限或网络连接";
  } finally {
    pending.value = undefined;
  }
}
</script>

<style scoped>
.consumer-status {
  margin: 20px 0;
  border-top: 1px solid var(--console-border-divider);
  padding-top: 14px;
}
.controls, .hint {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.controls .ant-input-affix-wrapper {
  flex: 1 1 190px;
}
.hint {
  justify-content: space-between;
  color: var(--console-text-secondary);
  font-size: 13px;
  margin: 8px 0;
}
.failure {
  color: var(--console-danger);
}
</style>
