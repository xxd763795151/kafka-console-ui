<template>
  <a-modal
    :title="topic + ' · 属性配置'"
    :open="open"
    :width="1400"
    :mask="false"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="true"
    @cancel="handleCancel"
  >
    <div>
      <a-spin :spinning="loading">
        <div class="toolbar">
          <a-input-search
            placeholder="属性"
            style="width: 200px"
            v-model:value="search"
          />
          <a-button v-action:topic:property-config:edit :disabled="loading || !data.length"
            @click="showLag = true">分层存储上传延迟</a-button>
        </div>

        <a-alert v-if="error" type="error" show-icon :message="error">
          <template #action>
            <a-button size="small" @click="getTopicConfig">重新读取</a-button>
          </template>
        </a-alert>
        <a-table
          v-else
          :columns="columns"
          :data-source="filterData"
          :scroll="{ x: 900 }"
          bordered
          :rowKey="(record) => record.name"
        >
          <template #bodyCell="{ column, text, record }">
            <template v-if="column.key === 'operation'">
              <a-button
                size="small"
                href="javascript:;"
                class="operation-btn"
                v-show="!record.readOnly"
                @click="openEditConfigDialog(record)"
                v-action:topic:property-config:edit
                >编辑
              </a-button>
              <a-popconfirm
                :title="isCopyLag(record.name) ? resetPrompt(record) : '删除配置项 ' + record.name + '？'"
                ok-text="确认"
                cancel-text="取消"
                v-if="!record.readOnly && record.source === 'DYNAMIC_TOPIC_CONFIG'"
                @confirm="deleteTopicConfig(record)"
              >
                <a-button
                  size="small"
                  href="javascript:;"
                  class="operation-btn"
                  type="primary"
                  danger
                  v-action:topic:property-config:del
                  >{{ isCopyLag(record.name) ? '恢复默认' : '删除' }}
                </a-button>
              </a-popconfirm>
            </template>
          </template>
        </a-table>
        <RemoteCopyLag v-if="showLag" :topic="topic" :configs="data"
          @close="showLag = false" @changed="getTopicConfig" />
        <EditConfig
          :open="showEditConfigDialog"
          :record="selectData"
          :topic="topic"
          @closeEditConfigDialog="closeEditConfigDialog"
        ></EditConfig>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { computed, defineComponent, ref, watch } from "vue";
import { message, notification } from "ant-design-vue";
import request from "@/utils/request";
import { KafkaConfigApi } from "@/utils/api";
import EditConfig from "@/views/topic/EditConfig.vue";
import RemoteCopyLag from "./RemoteCopyLag.vue";
import { isCopyLag, resetPrompt, type TopicConfigEntry } from "./remoteCopyLag";

const columns = [
  {
    title: "属性",
    dataIndex: "name",
    key: "name",
    width: 300,
  },
  {
    title: "值",
    dataIndex: "value",
    key: "value",
  },
  {
    title: "属性源",
    dataIndex: "source",
    key: "source",
    width: 200,
  },
  {
    title: "操作",
    key: "operation",
    width: 180,
  },
];

export default defineComponent({
  name: "TopicConfig",
  components: { EditConfig, RemoteCopyLag },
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
  emits: ["closeTopicConfigDialog"],
  setup(props, { emit }) {
    const data = ref<TopicConfigEntry[]>([]);
    const error = ref("");
    const showLag = ref(false);
    let requestId = 0;
    const loading = ref(false);
    const search = ref("");
    const filterData = computed(() => data.value.filter(entry => entry.name.includes(search.value)));
    const showEditConfigDialog = ref(false);
    const selectData = ref<any>({});

    watch(
      [() => props.open, () => props.topic],
      () => {
        requestId++;
        showLag.value = false;
        showEditConfigDialog.value = false;
        search.value = "";
        data.value = [];
        if (props.open) {
          getTopicConfig();
        }
      },
      { immediate: true }
    );

    async function getTopicConfig() {
      const id = ++requestId;
      showLag.value = false;
      loading.value = true;
      error.value = "";
      try {
        const res = await request<unknown, { code: number; data: TopicConfigEntry[]; msg: string }>({
          ...KafkaConfigApi.getTopicConfig,
          params: { topic: props.topic },
        });
        if (id !== requestId) {
          return;
        }
        if (res.code === 0) {
          data.value = res.data;
        } else {
          error.value = res.msg || "无法读取 Topic 配置";
        }
      } catch {
        if (id === requestId) {
          error.value = "无法读取 Topic 配置，请检查连接和访问权限。";
        }
      } finally {
        if (id === requestId) {
          if (error.value) {
            data.value = [];
          }
          loading.value = false;
        }
      }
    }

    async function deleteTopicConfig(record: TopicConfigEntry) {
      const id = ++requestId;
      loading.value = true;
      try {
        const res = await request<unknown, { code: number; msg: string }>({
          ...KafkaConfigApi.deleteTopicConfig,
          data: { name: record.name, entity: props.topic },
        });
        if (id !== requestId) {
          return;
        }
        if (res.code !== 0) {
          notification.error({ message: "恢复默认失败", description: res.msg });
        } else {
          message.success("已恢复集群默认值");
          getTopicConfig();
        }
      } catch {
        // The request interceptor reports transport errors.
      } finally {
        if (id === requestId) {
          loading.value = false;
        }
      }
    }

    function handleCancel() {
      emit("closeTopicConfigDialog", {});
    }

    function openEditConfigDialog(record: TopicConfigEntry) {
      if (isCopyLag(record.name)) {
        showLag.value = true;
        return;
      }
      showEditConfigDialog.value = true;
      selectData.value = record;
    }

    function closeEditConfigDialog(params: { refresh: boolean }) {
      showEditConfigDialog.value = false;
      if (params.refresh) {
        getTopicConfig();
      }
    }

    return {
      columns,
      data,
      loading,
      search,
      filterData,
      showEditConfigDialog,
      selectData,
      getTopicConfig,
      deleteTopicConfig,
      handleCancel,
      openEditConfigDialog,
      closeEditConfigDialog,
      isCopyLag,
      resetPrompt,
      error,
      showLag,
    };
  },
});
</script>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 16px;
}
.operation-btn {
  margin-right: 3%;
}
</style>
