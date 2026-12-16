<template>
  <a-modal
    title="分区详情"
    :open="true"
    :width="1500"
    :mask="false"
    :footer="null"
    @cancel="$emit('closePartitionInfoDialog')"
  >
    <div class="toolbar">
      <code>{{ topic }}</code>
      <div class="actions">
        <a-button size="small" v-action:topic:partition-detail @click="showTieredOffsets = true">
          分层存储位点
        </a-button>
        <a-button size="small" :loading="loading" :disabled="electing" aria-label="刷新分区详情" @click="refresh">
          <template #icon><ReloadOutlined /></template>刷新
        </a-button>
      </div>
    </div>
    <a-alert v-if="error" type="warning" show-icon :message="error" />
    <template v-else>
      <p class="hint">
        ISR 为同步副本，ELR 为 ISR 之外可安全当选 Leader 的副本。两者均显示 Broker ID。
        “无”表示列表为空，“未报告”表示集群未提供该字段。
      </p>
      <a-table
        bordered
        size="small"
        table-layout="fixed"
        :loading="loading || electing"
        :columns="columns"
        :data-source="data ?? []"
        :scroll="{ x: 1160 }"
        :locale="{ emptyText: '未获取到分区信息' }"
        :pagination="{ hideOnSinglePage: true }"
        row-key="partition"
      >
        <template #bodyCell="{ column, text, record }">
          <template v-if="column.key === 'replicas'">
            <div v-for="replica in text" :key="replica">{{ replica }}</div>
          </template>
          <template v-else-if="column.key === 'isr' || column.key === 'elr' || column.key === 'lastKnownElr'">
            <span v-if="text?.length">{{ text.join(', ') }}</span>
            <span v-else class="muted">{{ text == null ? '未报告' : '无' }}</span>
          </template>
          <template v-else-if="column.key === 'operation'">
            <div class="actions">
              <a-button size="small" v-action:topic:producers :disabled="!record.leader"
                @click="producerPartition = record.partition">
                活跃生产者
              </a-button>
              <a-popconfirm
                v-if="!record.internal"
                :title="`确认将 ${topic} 分区 ${record.partition} 的第一个副本选为 Leader？`"
                ok-text="确认"
                cancel-text="取消"
                @confirm="electPreferredLeader(record.partition)"
              >
                <a-button size="small" v-action:topic:partition-detail:preferred>首选副本作为 Leader</a-button>
              </a-popconfirm>
            </div>
          </template>
          <template v-else-if="column.key === 'leader' && !text">
            <a-tag color="warning">无 Leader</a-tag>
          </template>
          <template v-else-if="text == null">
            <span class="muted">不可用</span>
          </template>
        </template>
        <template #expandedRowRender="{ record }">
          有效消息的时间范围　{{ formatTime(record.beginTime) }} ～ {{ formatTime(record.endTime) }}
        </template>
      </a-table>
      <p class="hint">展开分区可查看有效消息的时间范围。</p>
    </template>
  </a-modal>
  <TieredOffsets v-if="showTieredOffsets" :topic="topic" @close="showTieredOffsets = false" />
  <ActiveProducers v-if="producerPartition != null" :topic="topic" :partition="producerPartition"
    @close="producerPartition = null" />
</template>

<script setup lang="ts">
import { ref } from "vue";
import { ReloadOutlined } from "@ant-design/icons-vue";
import { message, notification } from "ant-design-vue";
import dayjs from "dayjs";
import request from "@/utils/request";
import { KafkaOpApi, KafkaTopicApi } from "@/utils/api";
import { useDiagnostic } from "@/utils/use-diagnostic";
import ActiveProducers from "./ActiveProducers.vue";
import TieredOffsets from "./TieredOffsets.vue";

interface Partition {
  partition: number;
  leader: string | null;
  replicas: string[];
  isr: string[];
  elr: string[] | null;
  lastKnownElr: string[] | null;
  beginOffset: number | null;
  endOffset: number | null;
  diff: number | null;
  beginTime: number;
  endTime: number;
}

const props = defineProps<{ topic: string }>();
defineEmits<{ closePartitionInfoDialog: [] }>();
const { data, loading, error, refresh } = useDiagnostic<Partition[]>(KafkaTopicApi.getPartitionInfo, { topic: props.topic });
const producerPartition = ref<number | null>(null);
const showTieredOffsets = ref(false);
const electing = ref(false);
const columns = [
  { title: "分区", dataIndex: "partition", width: 52 },
  { title: "ISR", dataIndex: "isr", key: "isr", width: 70 },
  { title: "ELR", dataIndex: "elr", key: "elr", width: 70 },
  { title: "最近已知 ELR", dataIndex: "lastKnownElr", key: "lastKnownElr", width: 116 },
  { title: "Leader", dataIndex: "leader", key: "leader" },
  { title: "副本", dataIndex: "replicas", key: "replicas" },
  { title: "最小位点", dataIndex: "beginOffset", width: 84 },
  { title: "最大位点", dataIndex: "endOffset", width: 84 },
  { title: "消息总数", dataIndex: "diff", width: 84 },
  { title: "操作", key: "operation", width: 170 },
];

async function electPreferredLeader(partition: number) {
  electing.value = true;
  try {
    const result = await request<unknown, { code: number; msg: string }>({
      ...KafkaOpApi.electPreferredLeader,
      data: { topic: props.topic, partition },
    });
    if (result.code !== 0) {
      notification.error({ message: "选举失败", description: result.msg });
    } else {
      message.success(result.msg);
      await refresh();
    }
  } finally {
    electing.value = false;
  }
}

function formatTime(timestamp: number) {
  return timestamp === -1 ? "—" : dayjs(timestamp).format("YYYY-MM-DD HH:mm:ss.SSS");
}
</script>

<style scoped>
.toolbar, .actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.toolbar { justify-content: space-between; margin: 12px 0; }
code, :deep(.ant-table-cell) { overflow-wrap: anywhere; }
.hint, .muted { color: var(--console-text-secondary); }
.hint { font-size: 13px; margin: 10px 0; }
</style>
