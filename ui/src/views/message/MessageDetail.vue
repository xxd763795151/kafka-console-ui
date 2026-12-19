<template>
  <a-modal
    title="消息详情"
    :open="show"
    :width="800"
    :mask="false"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="true"
    @cancel="handleCancel"
  >
    <div>
      <a-spin :spinning="loading">
        <div>
          <h4>消息信息</h4>
          <hr />
          <div class="message-detail" id="message-detail">
            <p>
              <label class="title">Topic: </label>
              <span class="m-info">{{ data.topic }}</span>
            </p>
            <p>
              <label class="title">分区: </label>
              <span class="m-info">{{ data.partition }}</span>
            </p>
            <p>
              <label class="title">偏移: </label>
              <span class="m-info">{{ data.offset }}</span>
            </p>
            <p>
              <label class="title">消息头: </label>
              <span class="m-info">{{ data.headers }}</span>
            </p>
            <section v-if="dlq" aria-label="Share 死信来源">
              <h4>Share 死信来源</h4>
              <p>消费组 {{ dlq.group }} · Topic {{ dlq.topic }} · 分区 {{ dlq.partition }} · 位点 {{ dlq.offset }}</p>
              <p v-if="dlq.deliveryCount != null">投递次数 {{ dlq.deliveryCount }}</p>
              <p v-if="dlq.error">{{ dlq.error }}</p>
              <p v-if="data.key == null && data.value == null">此条死信仅含来源元数据，Key 和消息体均为 null。</p>
            </section>
            <p>
              <label class="title">时间类型: </label>
              <span class="m-info"
                >{{
                  data.timestampType
                }}(表示下面的时间是哪种类型：消息创建、写入日志亦或其它)</span
              >
            </p>
            <p>
              <label class="title">时间: </label>
              <span class="m-info">{{ formatTime(data.timestamp) }}</span>
            </p>
            <p>
              <label class="title">Key反序列化: </label>
              <a-select
                style="width: 120px"
                v-model:value="keyDeserializer"
                @change="keyDeserializerChange"
                :filter-option="true"
                option-filter-prop="label"
              >
                <a-select-option
                  v-for="v in deserializerList"
                  :key="v"
                  :value="v"
                  :label="String(v)"
                >
                  {{ v }}
                </a-select-option>
              </a-select>
              <span>选一个合适反序列化器，要不可能乱码了</span>
            </p>
            <p>
              <label class="title">{{ dlq ? '原消息 Key' : 'Key' }}: </label>
              <span class="m-info">{{ data.key ?? (dlq ? 'null' : '') }}</span>
            </p>
            <p>
              <label class="title">消息体反序列化: </label>
              <a-select
                v-model:value="valueDeserializer"
                style="width: 120px"
                @change="valueDeserializerChange"
                :filter-option="true"
                option-filter-prop="label"
              >
                <a-select-option
                  v-for="v in deserializerList"
                  :key="v"
                  :value="v"
                  :label="String(v)"
                >
                  {{ v }}
                </a-select-option>
              </a-select>
              <span>选一个合适反序列化器，要不可能乱码了</span>
              <a-button
                v-if="typeof data.value === 'string' && valueDeserializer === 'String'"
                type="link"
                size="small"
                @click="toggleFormat"
              >{{ formatted == null ? "格式化 JSON" : "显示原文" }}</a-button>
            </p>
            <p>
              <label class="title">{{ dlq ? '原消息体' : '消息体' }}: </label>
              <a-textarea
                type="textarea"
                :value="formatted ?? data.value ?? (dlq ? 'null' : '')"
                :rows="5"
                :read-only="true"
              ></a-textarea>
            </p>
          </div>
        </div>
        <MessageConsumerStatus
          v-if="show && data.topic && data.partition != null && data.offset != null"
          :key="JSON.stringify([data.topic, data.partition, data.offset])"
          :topic="data.topic"
          :partition="data.partition"
          :offset="data.offset"
        />
        <div>
          <h4>操作</h4>
          <hr />
          <a-popconfirm
            title="确定将当前这条消息重新发回broker？"
            ok-text="确认"
            cancel-text="取消"
            @confirm="resend"
          >
            <a-button type="primary" v-action:message:resend>
              <template #icon><ReloadOutlined /></template>
              重新发送
            </a-button>
          </a-popconfirm>
          <a-button
            type="dashed"
            class="mar-left"
            v-action:message:forward
            @click="openForwardDialog()"
          >
            <template #icon><PlusOutlined /></template>
            转发消息
          </a-button>
        </div>
      </a-spin>
      <ForwardMessage
        :visible="showForwardDialog"
        :record="data"
        @closeForwardDialog="closeForwardDialog"
      ></ForwardMessage>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { computed, defineComponent, onUnmounted, reactive, toRefs, watch } from "vue";
import store from "@/store";
import { Cache } from "@/utils/constants";
import { formatMessageJson } from "@/utils/format-message";
import { ReloadOutlined, PlusOutlined } from "@ant-design/icons-vue";
import request from "@/utils/request";
import { KafkaMessageApi } from "@/utils/api";
import notification from "ant-design-vue/lib/notification";
import dayjs from "dayjs";
import ForwardMessage from "@/views/message/ForwardMessage.vue";
import MessageConsumerStatus from "@/views/message/MessageConsumerStatus.vue";
import { message } from "ant-design-vue";

interface DataItem {
  topic?: string;
  partition?: number;
  offset?: number;
  headers?: { key: string; value: string | null }[];
  timestampType?: string;
  timestamp?: number;
  key?: string;
  value?: string;
  [key: string]: any;
}

export default defineComponent({
  name: "MessageDetail",
  components: { ForwardMessage, MessageConsumerStatus, ReloadOutlined, PlusOutlined },
  props: {
    record: {
      type: Object,
      default: () => ({}),
    },
    visible: {
      type: Boolean,
      default: false,
    },
  },
  setup(props, { emit }) {
    const state = reactive({
      show: props.visible,
      data: {} as DataItem,
      formatted: undefined as string | undefined,
      loading: false,
      deserializerList: [] as string[],
      keyDeserializer: "String",
      valueDeserializer: "String",
      showForwardDialog: false,
    });

    const dlq = computed(() => {
      const headers = new Map(state.data.headers?.map(h => [h.key, h.value]));
      const group = headers.get('__dlq.errors.group');
      const topic = headers.get('__dlq.errors.topic');
      const partition = headers.get('__dlq.errors.partition');
      const offset = headers.get('__dlq.errors.offset');
      if (!group || !topic || partition == null || offset == null) {
        return null;
      }
      return { group, topic, partition, offset, deliveryCount: headers.get('__dlq.errors.delivery.count'),
        error: headers.get('__dlq.errors.message') };
    });
    let detailRequest = 0;
    watch(
      [() => props.visible, () => props.record],
      ([v]) => {
        detailRequest++;
        state.data = {};
        state.showForwardDialog = false;
        state.show = v;
        if (state.show) {
          getMessageDetail();
          getDeserializerList();
        }
      }
    );

    const getMessageDetail = () => {
      const current = ++detailRequest;
      state.formatted = undefined;
      state.loading = true;
      const params = Object.assign({}, props.record, {
        includeConsumers: false,
        keyDeserializer: state.keyDeserializer,
        valueDeserializer: state.valueDeserializer,
      });
      request({
        url: KafkaMessageApi.searchDetail.url,
        method: KafkaMessageApi.searchDetail.method,
        data: params,
      }).then((res: any) => {
        if (current !== detailRequest) {
          return;
        }
        if (res.code != 0) {
          notification.error({
            message: "error",
            description: res.msg,
          });
        } else {
          state.data = res.data;
        }
      }).catch(() => {
        // HTTP errors are reported by the request interceptor.
      }).finally(() => {
        if (current === detailRequest) {
          state.loading = false;
        }
      });
    };

    const getDeserializerList = () => {
      request({
        url: KafkaMessageApi.deserializerList.url,
        method: KafkaMessageApi.deserializerList.method,
      }).then((res: any) => {
        if (res.code != 0) {
          notification.error({
            message: "error",
            description: res.msg,
          });
        } else {
          state.deserializerList = res.data;
        }
      });
    };

    const handleCancel = () => {
      detailRequest++;
      state.show = false;
      state.showForwardDialog = false;
      state.data = {};
      emit("closeDetailDialog", { refresh: false });
    };

    const clusterChanged = () => {
      if (state.show) {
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

    const formatTime = (time: number) => {
      return time == -1 ? -1 : dayjs(time).format("YYYY-MM-DD HH:mm:ss:SSS");
    };

    const toggleFormat = () => {
      if (state.formatted != null) {
        state.formatted = undefined;
      } else if (typeof state.data.value === "string") {
        state.formatted = formatMessageJson(state.data.value);
        if (state.formatted == null) {
          message.info("消息体不是有效的 JSON，已保留原文");
        }
      }
    };

    const keyDeserializerChange = () => {
      getMessageDetail();
    };

    const valueDeserializerChange = () => {
      getMessageDetail();
    };

    const resend = () => {
      const params = Object.assign({}, state.data);
      state.loading = true;
      request({
        url: KafkaMessageApi.resend.url,
        method: KafkaMessageApi.resend.method,
        data: params,
      }).then((res: any) => {
        state.loading = false;
        if (res.code != 0) {
          notification.error({
            message: "error",
            description: res.msg,
          });
        } else {
          message.success(res.msg);
        }
      });
    };

    const openForwardDialog = () => {
      state.showForwardDialog = true;
    };

    const closeForwardDialog = () => {
      state.showForwardDialog = false;
    };

    return {
      ...toRefs(state),
      dlq,
      getMessageDetail,
      getDeserializerList,
      handleCancel,
      formatTime,
      toggleFormat,
      keyDeserializerChange,
      valueDeserializerChange,
      resend,
      openForwardDialog,
      closeForwardDialog,
    };
  },
});
</script>

<style scoped>
.m-info {
}
.title {
  width: 15%;
  display: inline-block;
  text-align: right;
  margin-right: 2%;
  font-weight: bold;
}
.ant-spin-container #message-detail textarea {
  max-width: 80% !important;
  vertical-align: top !important;
}
.mar-left {
  margin-left: 1%;
}
</style>
