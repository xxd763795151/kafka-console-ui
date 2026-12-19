<template>
  <div>
    <div class="summary-tools">
      <span>Key 以 UTF-8 预览，最多 256 字节。大小按序列化后的 Key、正文分别计算，不含消息头和协议开销，— 表示 null。</span>
      <div class="exports">
        <span>已加载 {{ data.length }} 条摘要</span>
        <a-button size="small" :disabled="!data.length" @click="downloadSummaries(data, 'json')">导出 JSON</a-button>
        <a-button size="small" :disabled="!data.length" @click="downloadSummaries(data, 'csv')">导出 CSV</a-button>
      </div>
    </div>
    <a-table
      :columns="columns"
      :data-source="data"
      :scroll="{ x: 1160 }"
      bordered
      :row-key="
        (record, index) => {
          return index;
        }
      "
      @change="handleChange"
    >
      <template #bodyCell="{ column, record }">
        <template v-if="column.key === 'keyPreview'">
          <a-tag v-if="record.keyTruncated" color="orange">已截断</a-tag>
          <span v-if="record.keyPreview == null" class="empty">null（无值）</span>
          <span v-else-if="record.keyPreview === ''" class="empty">空字符串</span>
          <code v-else class="preview">{{ record.keyPreview }}</code>
        </template>
        <template v-else-if="column.key === 'keySize' || column.key === 'valueSize'">
          {{ record[column.key] >= 0 ? record[column.key] : "—" }}
        </template>
        <a-button
          v-else-if="column.key === 'operation'"
          size="small"
          class="operation-btn"
          @click="openDetailDialog(record)"
          v-action:message:detail
          >消息详情
        </a-button>
      </template>
    </a-table>
    <MessageDetail
      :visible="showDetailDialog"
      :record="record"
      :topic-list="topicList"
      @closeDetailDialog="closeDetailDialog"
    ></MessageDetail>
  </div>
</template>

<script lang="ts">
import { defineComponent, reactive, toRefs, computed, type PropType } from "vue";
import { downloadSummaries, type MessageSummary } from "@/utils/message-export";
import dayjs from "dayjs";
import MessageDetail from "@/views/message/MessageDetail.vue";

interface RecordItem {
  topic: string;
  partition: number;
  offset: number;
  timestamp: number;
  [key: string]: any;
}

interface SortedInfo {
  columnKey?: string;
  order?: string;
  [key: string]: any;
}

export default defineComponent({
  name: "MessageList",
  components: { MessageDetail },
  props: {
    topicList: {
      type: Array,
      default: () => [],
    },
    data: {
      type: Array as PropType<MessageSummary[]>,
      default: () => [],
    },
  },
  setup() {
    const state = reactive({
      showDetailDialog: false,
      record: {} as RecordItem,
      sortedInfo: null as SortedInfo | null,
    });

    const openDetailDialog = (record: RecordItem) => {
      state.record = record;
      state.showDetailDialog = true;
    };

    const closeDetailDialog = () => {
      state.showDetailDialog = false;
    };

    const handleChange = (_pagination: any, _filters: any, sorter: any) => {
      state.sortedInfo = sorter;
    };

    const columns = computed(() => {
      let sortedInfo = state.sortedInfo || {};
      const cols = [
        {
          title: "Topic",
          dataIndex: "topic",
          key: "topic",
          width: 190,
        },
        {
          title: "分区",
          dataIndex: "partition",
          key: "partition",
          width: 74,
        },
        {
          title: "偏移",
          dataIndex: "offset",
          key: "offset",
          width: 120,
        },
        { title: "Key 预览", dataIndex: "keyPreview", key: "keyPreview" },
        { title: "Key (B)", key: "keySize", width: 98, align: "right" },
        { title: "正文 (B)", key: "valueSize", width: 110, align: "right" },
        {
          title: "时间",
          dataIndex: "timestamp",
          key: "timestamp",
          width: 224,
          customRender: ({ text }: { text: number }) => {
            return text == -1
              ? -1
              : dayjs(text).format("YYYY-MM-DD HH:mm:ss:SSS");
          },
          sorter: (a: RecordItem, b: RecordItem) => a.timestamp - b.timestamp,
          sortOrder: sortedInfo.columnKey === "timestamp" && sortedInfo.order,
          sortDirections: ["ascend", "descend"],
        },
        {
          title: "操作",
          key: "operation",
          fixed: "right",
          width: 112,
        },
      ];
      return cols;
    });

    return {
      ...toRefs(state),
      downloadSummaries,
      openDetailDialog,
      closeDetailDialog,
      handleChange,
      columns,
    };
  },
});
</script>

<style scoped>
.summary-tools, .exports {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.summary-tools {
  margin: 14px 0 10px;
  font-size: 13px;
  justify-content: space-between;
}
.summary-tools, .empty { color: var(--console-text-secondary); }
.preview { white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
