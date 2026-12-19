<template>
  <a-modal
    title="消息详情" :open="visible" :width="820" :mask="false"
    :destroy-on-close="true" :footer="null" @cancel="close"
  >
    <a-spin :spinning="loading">
      <a-alert v-if="error" type="error" :message="error" show-icon />
      <div v-if="data" class="detail">
        <div class="metadata">
          <strong>{{ data.topic }}</strong>
          <span>分区 {{ data.partition }}</span>
          <span>偏移 {{ data.offset }}</span>
          <span>{{ data.timestampType }} · {{ formatTime(data.timestamp) }}</span>
        </div>
        <a-button v-if="atSource" type="link" size="small" @click="load(record)">返回死信消息</a-button>
        <section v-if="dlq" class="dlq" aria-label="Share 死信来源">
          <h4>Share 死信来源</h4>
          消费组 {{ dlq.group }} · Topic {{ dlq.topic }} · 分区 {{ dlq.partition }} · 位点 {{ dlq.offset }}
          <div v-if="dlq.deliveryCount != null">投递次数 {{ dlq.deliveryCount }}</div>
          <div v-if="dlq.error">{{ dlq.error }}</div>
          <div v-if="data.key == null && data.value == null">此条死信仅含来源元数据，Key 和消息体均为 null。</div>
          <a-button v-if="dlq.source && !atSource" v-action:message:search-offset type="link" size="small"
            @click="load(dlq.source)">查看原消息</a-button>
        </section>

        <div class="header-title">
          <h4>消息头（{{ data.headers.length }}）</h4>
          <CopyText v-if="data.headers.length" :text="headerText">复制全部消息头</CopyText>
        </div>
        <ol v-if="data.headers.length" class="headers">
          <li v-for="(header, index) in data.headers" :key="index">
            <code>{{ header.key || '""' }}</code>
            <code v-if="header.base64 != null">Base64 · {{ header.base64 }}</code>
            <em v-else-if="header.value == null">null（无值）</em>
            <em v-else-if="header.value === ''">空字符串</em>
            <code v-else>{{ header.value }}</code>
            <CopyText :text="header.base64 ?? header.value">复制值</CopyText>
          </li>
        </ol>

        <MessageField
          :label="dlq ? '原消息 Key' : 'Key'" :format="keyFormat" :formats="formats"
          :text="data.keyText ?? display(data.key)" @change="load(data, $event, valueFormat)"
        />
        <MessageField
          :label="dlq ? '原消息体' : '消息体'" :format="valueFormat" :formats="formats"
          :text="data.valueText ?? display(data.value)" @change="load(data, keyFormat, $event)"
        />
        <MessageConsumerStatus
          :key="JSON.stringify([data.topic, data.partition, data.offset])"
          :topic="data.topic" :partition="data.partition" :offset="data.offset"
        />

        <div class="actions">
          <a-popconfirm
            :title="'确认将原始字节重新发送到 ' + data.topic + ' 的分区 ' + data.partition + '？'"
            ok-text="确认" cancel-text="取消" @confirm="resend"
          >
            <a-button v-action:message:resend type="primary" :disabled="loading">
              <template #icon><ReloadOutlined /></template>原样重发
            </a-button>
          </a-popconfirm>
          <a-button v-action:message:send :disabled="loading || !data.textEditable" @click="draft = editDraft(data)">
            <template #icon><EditOutlined /></template>编辑后发送
          </a-button>
          <a-button v-action:message:forward type="dashed" @click="forward = true">
            <template #icon><PlusOutlined /></template>转发消息
          </a-button>
        </div>
        <div v-if="!data.textEditable" v-action:message:send class="hint">
          <template v-if="keyFormat !== 'String' || valueFormat !== 'String'">
            编辑前请将 Key 和消息体都切换到 String。
          </template>
          <template v-else-if="data.value == null">消息体为 null，无法作为文本编辑。</template>
          <template v-else>Key、消息体或消息头含无效 UTF-8 字节，无法无损编辑。可切换到 Hex 或 Base64 查看。</template>
        </div>
        <ForwardMessage :visible="forward" :record="data" @closeForwardDialog="forward = false" />
        <a-modal title="编辑后发送" :open="!!draft" :width="760" :footer="null" :mask-closable="false"
          @cancel="draft = undefined">
          <SendMessage v-if="draft" :topic-list="topicList" :draft="draft" @sent="draft = undefined" />
        </a-modal>
      </div>
    </a-spin>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { message } from "ant-design-vue";
import { EditOutlined, ReloadOutlined, PlusOutlined } from "@ant-design/icons-vue";
import dayjs from "dayjs";
import request from "@/utils/request";
import { KafkaMessageApi } from "@/utils/api";
import { editDraft, type MessageDetail, type MessageDraft } from "@/utils/message-draft";
import CopyText from "./CopyText.vue";
import ForwardMessage from "./ForwardMessage.vue";
import MessageConsumerStatus from "./MessageConsumerStatus.vue";
import MessageField from "./MessageField.vue";
import SendMessage from "./SendMessage.vue";
import { useMessageCluster } from "./useMessageCluster";

type Location = Pick<MessageDetail, "topic" | "partition" | "offset">;
interface Result<T> { code: number; msg: string; data: T }

const props = defineProps<{ visible: boolean; record: Location; topicList: unknown[] }>();
const emit = defineEmits(["closeDetailDialog"]);
const data = ref<MessageDetail>();
const draft = ref<MessageDraft>();
const formats = ref<string[]>([]);
const keyFormat = ref("String");
const valueFormat = ref("String");
const loading = ref(false);
const error = ref("");
const forward = ref(false);
let version = 0;

const headerText = computed(() => JSON.stringify(data.value?.headers.map(({ key, value, base64 }) =>
  base64 == null ? { key, value } : { key, base64 }
), null, 2));

const dlq = computed(() => {
  const headers = new Map(data.value?.headers.map(h => [h.key, h.value]));
  const group = headers.get("__dlq.errors.group");
  const topic = headers.get("__dlq.errors.topic");
  const partition = headers.get("__dlq.errors.partition");
  const offset = headers.get("__dlq.errors.offset");
  if (!group || !topic || partition == null || offset == null) {
    return null;
  }
  const valid = (v: string) => /^\d+$/.test(v) && Number.isSafeInteger(Number(v));
  return {
    group, topic, partition, offset,
    deliveryCount: headers.get("__dlq.errors.delivery.count"),
    error: headers.get("__dlq.errors.message"),
    source: valid(partition) && valid(offset) && Number(partition) <= 2147483647
      ? { topic, partition: Number(partition), offset: Number(offset) } : undefined,
  };
});
const atSource = computed(() => data.value && (data.value.topic !== props.record.topic ||
  data.value.partition !== props.record.partition || data.value.offset !== props.record.offset));

function display(value: unknown) {
  return value == null ? null : String(value);
}

function formatTime(time: number) {
  return time === -1 ? "无时间戳" : dayjs(time).format("YYYY-MM-DD HH:mm:ss.SSS");
}

function clear() {
  version++;
  data.value = draft.value = undefined;
  loading.value = forward.value = false;
  error.value = "";
}

function close() {
  clear();
  emit("closeDetailDialog", { refresh: false });
}

const sameCluster = useMessageCluster(() => {
  if (props.visible) {
    close();
  }
});
onBeforeUnmount(clear);
watch([() => props.visible, () => props.record], ([visible]) => {
  clear();
  if (visible) {
    load(props.record);
    if (!formats.value.length) {
      loadFormats();
    }
  }
}, { immediate: true });

async function loadFormats() {
  try {
    const res = await request<unknown, Result<string[]>>(KafkaMessageApi.deserializerList);
    if (res.code === 0) {
      formats.value = res.data;
    } else {
      message.error(res.msg);
    }
  } catch {
    // 请求拦截器已提示网络或权限错误。
  }
}

async function load({ topic, partition, offset }: Location, key = "String", value = "String") {
  if (!sameCluster()) {
    return;
  }
  const current = ++version;
  loading.value = true;
  error.value = "";
  try {
    const res = await request<unknown, Result<MessageDetail>>({
      ...KafkaMessageApi.searchDetail,
      data: { topic, partition, offset, includeConsumers: false, keyDeserializer: key, valueDeserializer: value },
    });
    if (current !== version) {
      return;
    }
    if (res.code !== 0) {
      error.value = res.msg;
    } else {
      keyFormat.value = key;
      valueFormat.value = value;
      data.value = res.data;
    }
  } catch {
    if (current === version) {
      error.value = "消息读取失败，请检查连接和权限";
    }
  } finally {
    if (current === version) {
      loading.value = false;
    }
  }
}

async function resend() {
  if (loading.value || !sameCluster() || !data.value) {
    return;
  }
  const { topic, partition, offset } = data.value;
  const current = ++version;
  loading.value = true;
  try {
    const res = await request<unknown, Result<unknown>>({
      ...KafkaMessageApi.resend, data: { topic, partition, offset },
    });
    if (current === version) {
      if (res.code === 0) {
        message.success(res.msg);
      } else {
        message.error(res.msg);
      }
    }
  } catch {
    // 请求拦截器已提示网络或权限错误。
  } finally {
    if (current === version) {
      loading.value = false;
    }
  }
}
</script>

<style scoped>
.detail { overflow-wrap: anywhere; }
.metadata, .actions, .header-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 16px;
}
.metadata, .hint, .headers em {
  color: var(--console-text-secondary);
}
.metadata strong { color: var(--console-text-primary); }
.header-title { justify-content: space-between; margin: 16px 0 6px; }
.header-title h4 { margin: 0; }
.headers {
  padding: 0;
  margin: 0;
  max-height: 23vh;
  overflow: auto;
  border: 1px solid var(--console-border);
  border-radius: 6px;
}
.headers li {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 2fr) auto;
  align-items: center;
  gap: 8px;
  padding: 5px 10px;
}
.headers li + li { border-top: 1px solid var(--console-border-divider); }
.headers code { white-space: pre-wrap; }
.headers em, .hint { font-size: 13px; }
.hint { margin-top: 8px; }
.dlq {
  background: var(--console-bg-subtle);
  margin-top: 12px;
  border-radius: 6px;
  padding: 12px;
}
@media (max-width: 560px) {
  .headers li { grid-template-columns: minmax(0, 1fr) auto; }
  .headers li > :first-child { grid-column: 1 / -1; font-weight: bold; }
  .actions { gap: 8px; }
}
</style>
