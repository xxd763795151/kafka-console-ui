<template>
  <a-modal
    :title="'Topic: ' + topic"
    :open="show"
    :width="1200"
    :mask="false"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="true"
    @cancel="handleCancel"
  >
    <div class="consumed-detail">
      <div class="toolbar">
        <div class="summary" role="status">
          <span v-if="loading">正在查询消费详情…</span>
          <span v-else-if="detail">
            {{
              `${detail.fromCache ? "缓存命中 · 已刷新" : "全量扫描 · 已检查"} ${detail.visibleGroups} 个${detail.fromCache ? "候选组" : "可见消费组"}，匹配 ${detail.matchedGroups} 个在此 Topic 有提交记录的消费组`
            }}
          </span>
          <span class="muted">仅按此 Topic 的已提交位点筛选，不代表消费组当前处于活跃订阅状态。</span>
        </div>
        <div class="actions">
          <a-button type="primary" size="small" :loading="loading" @click="getConsumerDetail(false)">
            <template #icon><ReloadOutlined /></template>
            刷新
          </a-button>
          <a-button size="small" :disabled="loading" @click="getConsumerDetail(true)">
            重新扫描消费组
          </a-button>
        </div>
      </div>

      <a-alert v-if="error" class="notice" type="error" show-icon :message="error" />
      <a-alert v-if="detail?.warning" class="notice" type="warning" show-icon :message="detail.warning" />

      <a-spin :spinning="loading">
        <a-empty
          v-if="!loading && !error && detail && detail.groups.length === 0"
          :description="detail.warning
            ? '未找到已确认的消费组（部分查询未完成，详见上方提示）'
            : '未找到在此 Topic 有提交记录的消费组'"
        />
        <div v-for="group in detail?.groups || []" :key="group.groupId" class="group-block">
          <div class="group-header">
            <span>
              <strong>消费组: </strong>
              <span class="color-font">{{ group.groupId }}</span>
              <strong> | 积压: </strong>
              <span v-if="group.lagComplete" class="color-font">{{ group.lag }}</span>
              <template v-else>
                <a-tag color="warning">不完整</a-tag>
                <span v-if="group.partialLag != null" class="muted">
                  （已知分区合计 {{ group.partialLag }}）
                </span>
              </template>
            </span>
          </div>
          <a-alert v-if="group.warning" class="notice" type="warning" show-icon :message="group.warning" />
          <a-table
            :columns="columns"
            :data-source="group.data"
            bordered
            size="small"
            :pagination="{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }"
            :scroll="{ x: 640 }"
            :rowKey="(record: PartitionItem) => record.groupId + ':' + record.partition"
          >
            <template #bodyCell="{ column, text, record }">
              <template v-if="column.key === 'clientId'">
                <span v-if="text">{{ text }}@{{ record.host }}</span>
                <span v-else-if="group.memberWarning" class="muted">成员信息不可用</span>
                <span v-else class="muted">—</span>
              </template>
              <template v-else-if="column.key === 'logEndOffset'">
                <span v-if="record.logEndOffset != null">{{ record.logEndOffset }}</span>
                <span v-else class="failure">不可用{{ record.error ? `（${record.error}）` : "" }}</span>
              </template>
              <template v-else-if="column.key === 'consumerOffset'">
                {{ record.committedOffset ?? record.consumerOffset }}
              </template>
              <template v-else-if="column.key === 'lag'">
                <span v-if="record.lag != null">{{ record.lag }}</span>
                <span v-else class="muted">—</span>
              </template>
            </template>
          </a-table>
        </div>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { defineComponent, onUnmounted, ref, watch } from "vue";
import { ReloadOutlined } from "@ant-design/icons-vue";
import request from "@/utils/request";
import { KafkaConsumerApi } from "@/utils/api";
import store from "@/store";
import { Cache } from "@/utils/constants";

interface PartitionItem {
  topic: string;
  partition: number;
  groupId: string;
  consumerOffset: number;
  committedOffset?: string;
  logEndOffset: number | null;
  lag: number | null;
  consumerId: string;
  clientId: string;
  host: string;
  error?: string | null;
}

interface GroupItem {
  groupId: string;
  data: PartitionItem[];
  lag: number | null;
  lagComplete: boolean;
  partialLag: number | null;
  missingCommittedPartitions: number[];
  missingEndOffsetPartitions: number[];
  memberWarning?: string | null;
  warning?: string | null;
}

interface TopicConsumerDetail {
  topic: string;
  fromCache: boolean;
  totalPartitions: number;
  visibleGroups: number;
  matchedGroups: number;
  groups: GroupItem[];
  missingEndOffsetPartitions: number[];
  warning?: string | null;
}

const columns = [
  {
    title: "分区",
    dataIndex: "partition",
    key: "partition",
    width: 80,
  },
  {
    title: "客户端",
    dataIndex: "clientId",
    key: "clientId",
    width: 340,
  },
  {
    title: "日志位点",
    dataIndex: "logEndOffset",
    key: "logEndOffset",
  },
  {
    title: "消费位点",
    dataIndex: "consumerOffset",
    key: "consumerOffset",
  },
  {
    title: "积压",
    dataIndex: "lag",
    key: "lag",
  },
];

export default defineComponent({
  name: "ConsumedDetail",
  components: {
    ReloadOutlined,
  },
  props: {
    topic: {
      type: String,
      default: "",
    },
    open: {
      type: Boolean,
      default: false,
    },
  },
  emits: ["closeConsumedDetailDialog"],
  setup(props, { emit }) {
    const show = ref(props.open);
    const detail = ref<TopicConsumerDetail>();
    const loading = ref(false);
    const error = ref("");
    let requestSeq = 0;

    watch(
      [() => props.open, () => props.topic],
      ([open, topic]) => {
        requestSeq++;
        detail.value = undefined;
        error.value = "";
        show.value = open;
        if (open && topic) {
          getConsumerDetail(false);
        }
      }
    );

    function getConsumerDetail(refresh = false) {
      if (!props.topic) {
        return;
      }
      const current = ++requestSeq;
      loading.value = true;
      error.value = "";
      request<unknown, { code: number; msg: string; data: TopicConsumerDetail }>({
        url: KafkaConsumerApi.getTopicConsumerDetail.url,
        method: KafkaConsumerApi.getTopicConsumerDetail.method,
        params: { topic: props.topic, refresh },
      })
        .then((res) => {
          if (current !== requestSeq) {
            return;
          }
          if (res.code != 0) {
            detail.value = undefined;
            error.value = res.msg || "查询消费详情失败";
          } else {
            detail.value = res.data;
          }
        })
        .catch(() => {
          if (current !== requestSeq) {
            return;
          }
          detail.value = undefined;
          error.value = "查询消费详情失败，请检查权限或网络连接";
        })
        .finally(() => {
          if (current === requestSeq) {
            loading.value = false;
          }
        });
    }

    function handleCancel() {
      requestSeq++;
      show.value = false;
      loading.value = false;
      detail.value = undefined;
      error.value = "";
      emit("closeConsumedDetailDialog", {});
    }

    const clusterChanged = () => {
      if (show.value) {
        handleCancel();
      }
    };
    watch(() => store.state.clusterInfo, clusterChanged);
    const storageChanged = (event: StorageEvent) => {
      if (event.key === Cache.clusterInfo || event.key === null) {
        clusterChanged();
      }
    };
    window.addEventListener("storage", storageChanged);
    onUnmounted(() => window.removeEventListener("storage", storageChanged));

    return {
      columns,
      show,
      detail,
      loading,
      error,
      getConsumerDetail,
      handleCancel,
    };
  },
});
</script>

<style scoped>
.consumed-detail {
  min-height: 120px;
}
.toolbar {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--console-border-divider);
}
.summary {
  display: flex;
  flex-direction: column;
  gap: 2px;
  font-size: 13px;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}
.notice {
  margin-bottom: 12px;
}
.group-block {
  margin-bottom: 18px;
}
.group-header {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 8px;
}
.color-font {
  color: var(--console-brand);
}
.muted {
  color: var(--console-text-secondary);
  font-size: 12px;
}
.failure {
  color: var(--console-danger);
}
</style>
