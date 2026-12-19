<template>
  <a-form class="send-form" layout="vertical" :model="form" :disabled="sending" @finish="submit">
    <div class="destination">
      <a-form-item label="Topic" name="topic" :rules="[{ required: true, message: '请选择 Topic' }]">
        <a-select
          v-model:value="form.topic" show-search option-filter-prop="label" placeholder="请选择 Topic" :disabled="sending"
          @change="changeTopic"
        >
          <a-select-option v-for="v in topicList" :key="v" :value="v" :label="String(v)">
            {{ v }}
          </a-select-option>
        </a-select>
      </a-form-item>
      <a-form-item label="分区" name="partition" :rules="[{ required: true, message: '请选择分区' }]">
        <a-select v-if="canListPartitions" v-model:value="form.partition" :loading="loading" :disabled="loading">
          <a-select-option :value="-1">默认（自动分配）</a-select-option>
          <a-select-option v-for="p in partitions" :key="p" :value="p">{{ p }}</a-select-option>
        </a-select>
        <a-input-number v-else v-model:value="form.partition" :min="-1" :precision="0" />
        <span v-if="!canListPartitions" class="hint"> -1 为默认分区</span>
      </a-form-item>
    </div>

    <a-form-item label="消息头">
      <div v-for="(row, index) in form.headers" :key="index" class="header-row">
        <a-textarea v-model:value="row.headerKey" :auto-size="autoSize" placeholder="Key" aria-label="消息头 Key" />
        <a-textarea
          v-model:value="row.headerValue" :auto-size="autoSize" :disabled="row.nullValue"
          placeholder="Value" aria-label="消息头 Value"
        />
        <a-checkbox v-model:checked="row.nullValue">null</a-checkbox>
        <a-button danger type="text" @click="form.headers.splice(index, 1)">删除</a-button>
      </div>
      <a-button type="dashed" :disabled="form.headers.length >= 32" @click="form.headers.push(emptyHeader())">
        添加消息头
      </a-button>
      <span class="hint"> 未填写的新增行会忽略</span>
    </a-form-item>

    <a-form-item label="消息 Key">
      <div class="key-row">
        <a-textarea
          v-model:value="form.key" :auto-size="autoSize" :disabled="form.nullKey"
          placeholder="留空发送空字符串" aria-label="消息 Key"
        />
        <a-checkbox v-model:checked="form.nullKey">null</a-checkbox>
      </div>
    </a-form-item>
    <a-form-item label="消息体">
      <a-checkbox v-model:checked="form.tombstone">Tombstone（发送 null）</a-checkbox>
      <a-alert
        v-if="form.tombstone" show-icon type="warning" class="body"
        message="请核对目标分区和 Key。对于启用日志压缩的 Topic，这条消息会标记删除该 Key 的旧值。"
      />
      <a-textarea
        v-else v-model:value="form.body" class="body" aria-label="消息体"
        :auto-size="{ minRows: 5, maxRows: 14 }" placeholder='留空发送空字符串，输入 null 发送四个字符'
      />
    </a-form-item>
    <div class="options">
      <a-form-item label="发送条数" name="num" :rules="[{ required: true, message: '请输入条数' }]">
        <a-input-number v-model:value="form.num" :min="1" :max="32" :precision="0" />
      </a-form-item>
      <a-form-item label="发送类型">
        <a-radio-group v-model:value="form.sync">
          <a-radio :value="false">异步发送</a-radio>
          <a-radio :value="true">同步发送</a-radio>
        </a-radio-group>
      </a-form-item>
    </div>
    <a-button v-action:message:send type="primary" html-type="submit" :disabled="loading" :loading="sending">
      {{ form.tombstone ? "发送 Tombstone" : "发送消息" }}
    </a-button>
    <a-modal
      :open="!!confirmation" title="确认发送 Tombstone" ok-text="确认发送" cancel-text="取消"
      :ok-button-props="{ danger: true }" @ok="confirmSend" @cancel="confirmation = undefined"
    >
      将向 Topic <strong>{{ confirmation?.topic }}</strong> 的分区
      <strong>{{ confirmation?.partition === -1 ? "默认（由生产者分配）" : confirmation?.partition }}</strong>
      发送 {{ confirmation?.num }} 条消息，消息体为 null。
      <pre class="confirm-key">Key = {{ JSON.stringify(confirmation?.key) }}</pre>
    </a-modal>
  </a-form>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { message } from "ant-design-vue";
import request from "@/utils/request";
import { KafkaTopicApi, KafkaMessageApi } from "@/utils/api";
import { isAuthorized } from "@/utils/auth";
import { emptyHeader, newDraft, sendPayload, type MessageDraft } from "@/utils/message-draft";
import { useMessageCluster } from "./useMessageCluster";

const props = defineProps<{ topicList: unknown[]; draft?: MessageDraft }>();
const emit = defineEmits(["sent"]);
const autoSize = { minRows: 1, maxRows: 5 };
const form = ref(props.draft ?? newDraft());
const partitions = ref<number[]>([]);
const loading = ref(false);
const sending = ref(false);
const confirmation = ref<ReturnType<typeof sendPayload>>();
const canListPartitions = computed(() => isAuthorized("topic:partition-detail"));
let version = 0;

function reset() {
  version++;
  form.value = newDraft();
  partitions.value = [];
  confirmation.value = undefined;
  loading.value = sending.value = false;
}
const sameCluster = useMessageCluster(reset);
onBeforeUnmount(() => version++);

async function loadPartitions(topic: string) {
  const current = ++version;
  partitions.value = form.value.partition < 0 ? [] : [form.value.partition];
  if (!canListPartitions.value) {
    return;
  }
  loading.value = true;
  try {
    const res = await request<unknown, { code: number; msg: string; data: { partition: number }[] }>({
      ...KafkaTopicApi.getPartitionInfo, params: { topic },
    });
    if (version !== current) {
      return;
    }
    if (res.code !== 0) {
      message.error(res.msg);
    } else {
      partitions.value = res.data.map(item => item.partition);
    }
  } catch {
    // 请求拦截器已提示网络或权限错误。
  } finally {
    if (current === version) {
      loading.value = false;
    }
  }
}

if (form.value.topic) {
  loadPartitions(form.value.topic);
}

function changeTopic(topic: string) {
  form.value.partition = -1;
  loadPartitions(topic);
}

function submit() {
  if (loading.value || sending.value || !sameCluster()) {
    return;
  }
  const payload = sendPayload(form.value);
  if (payload.tombstone) {
    if (!payload.key?.trim()) {
      message.warning("发送 Tombstone 必须填写有效的消息 Key");
      return;
    }
    confirmation.value = payload;
    return;
  }
  send(payload);
}

function confirmSend() {
  const payload = confirmation.value;
  confirmation.value = undefined;
  if (payload && sameCluster()) {
    send(payload);
  }
}

async function send(payload: ReturnType<typeof sendPayload>) {
  const current = version;
  sending.value = true;
  try {
    const res = await request<unknown, { code: number; msg: string }>({ ...KafkaMessageApi.send, data: payload });
    if (current !== version) {
      return;
    }
    if (res.code === 0) {
      message.success(payload.sync ? "消息已发送" : "已提交异步发送");
      emit("sent");
    } else {
      message.error(res.msg);
    }
  } catch {
    // 请求拦截器已提示网络或权限错误。
  } finally {
    if (current === version) {
      sending.value = false;
    }
  }
}
</script>

<style scoped>
.send-form {
  max-width: 760px;
  margin: 0 auto;
}
.destination, .header-row, .key-row {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(150px, 1fr);
  gap: 8px;
}
.header-row, .key-row {
  grid-template-columns: minmax(0, 1fr) minmax(0, 2fr) auto auto;
  align-items: start;
  margin-bottom: 8px;
}
.key-row {
  grid-template-columns: minmax(0, 1fr) auto;
}
.header-row .ant-checkbox-wrapper, .key-row .ant-checkbox-wrapper {
  padding-top: 5px;
}
.hint {
  color: var(--console-text-secondary);
  font-size: 13px;
}
.body { margin-top: 10px; }
.options {
  display: flex;
  flex-wrap: wrap;
  column-gap: 24px;
}
.confirm-key {
  max-height: 160px;
  overflow: auto;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
@media (max-width: 560px) {
  .destination { grid-template-columns: minmax(0, 1fr); }
  .header-row { grid-template-columns: minmax(0, 1fr) auto; }
  .header-row textarea { grid-column: 1 / -1; }
}
</style>
