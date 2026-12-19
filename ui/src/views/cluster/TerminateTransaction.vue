<template>
  <a-modal :open="true" title="终止事务" width="min(680px, 96vw)" centered :mask-closable="false"
    :closable="!submitting" :keyboard="!submitting" @cancel="close">
    <div class="review">
      <code>{{ target.transactionalId }}</code>
      <a-spin v-if="loading" tip="正在核对事务和分区起始位点"><div class="loading" /></a-spin>
      <a-alert v-else-if="error" type="error" show-icon :message="error" />
      <a-alert v-else-if="result" :type="result.warning ? 'warning' : 'success'" show-icon
        :message="result.warning || 'Kafka 已确认终止请求'"
        :description="result.state ? '当前事务状态为 ' + result.state : undefined" />
      <template v-else-if="preview">
        <a-alert type="warning" show-icon message="此操作不可撤销，原生产者将无法继续提交。"
          description="终止会影响该 ID 的整笔事务，包括无权查看的分区。请先暂停使用此 ID 的生产者，并核对外部协调器状态，以免误终止新事务。" />
        <dl>
          <div><dt>目标集群</dt><dd>{{ preview.clusterName }} · {{ target.clusterId }}</dd></div>
          <div><dt>开始时间</dt><dd>{{ dayjs(target.startTimeMs).format('YYYY-MM-DD HH:mm:ss.SSS') }}</dd></div>
          <div><dt>生产者 ID / Epoch</dt><dd>{{ target.producerId }} / {{ target.producerEpoch }}</dd></div>
          <div><dt>协调器 ID</dt><dd>{{ target.coordinatorId }}</dd></div>
        </dl>
        <a-table :data-source="preview.partitions" :columns="columns" :row-key="partitionKey" size="small"
          :pagination="false" :scroll="{ x: 400, y: 175 }" />
        <label for="confirm-transaction">请输入完整事务 ID 以确认终止</label>
        <a-input id="confirm-transaction" v-model:value="confirmation" autocomplete="off" :disabled="submitting" />
      </template>
    </div>
    <template #footer>
      <a-button :disabled="submitting" @click="close">{{ error || result ? '关闭' : '取消' }}</a-button>
      <a-button v-if="preview && !error && !result" type="primary" danger :loading="submitting"
        :disabled="!confirmed" @click="terminate">确认终止</a-button>
    </template>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import dayjs from 'dayjs';
import request from '@/utils/request';
import { DiagnosticsApi } from '@/utils/api';

export interface TransactionTarget {
  clusterId: string | null;
  connectionId: string;
  transactionalId: string;
  startTimeMs: number;
  coordinatorId: number;
  producerId: string;
  producerEpoch: number;
}
interface PartitionStart { topic: string; partition: number; startOffset: string }
interface Preview { target: TransactionTarget; clusterName: string; partitions: PartitionStart[] }
interface Result { state: string | null; warning: string | null }
interface Response<T> { code: number; msg: string; data: T }

const props = defineProps<{ target: TransactionTarget }>();
const emit = defineEmits<{ close: []; changed: [] }>();
const preview = ref<Preview>();
const result = ref<Result>();
const loading = ref(true);
const submitting = ref(false);
const error = ref('');
const confirmation = ref('');
const confirmed = computed(() => !!preview.value && confirmation.value === props.target.transactionalId);
const partitionKey = (row: PartitionStart) => row.topic + '-' + row.partition;
const columns = [
  { title: '可见 Topic', dataIndex: 'topic' },
  { title: '分区', dataIndex: 'partition', width: 72 },
  { title: '事务起始位点', dataIndex: 'startOffset', width: 180 },
];

onMounted(async () => {
  try {
    const res = await request<unknown, Response<Preview>>({ ...DiagnosticsApi.previewTermination, data: props.target });
    if (res.code === 0) {
      preview.value = res.data;
    } else {
      error.value = res.msg;
    }
  } catch {
    error.value = '无法核对事务，请检查连接和访问权限';
  } finally {
    loading.value = false;
  }
});

function close() {
  if (!submitting.value) {
    emit('close');
  }
}

async function terminate() {
  if (!confirmed.value || submitting.value || result.value || error.value) {
    return;
  }
  submitting.value = true;
  try {
    const res = await request<unknown, Response<Result>>({
      ...DiagnosticsApi.terminateTransaction,
      data: { preview: preview.value, confirmation: confirmation.value },
    });
    if (res.code === 0) {
      result.value = res.data;
    } else {
      error.value = res.msg;
    }
  } catch {
    error.value = '终止结果未确认，请先刷新事务状态，勿重复提交';
  } finally {
    submitting.value = false;
    emit('changed');
  }
}
</script>

<style scoped>
.review { max-height: 68vh; overflow-y: auto; overflow-wrap: anywhere; }
.loading { min-height: 98px; }
code { display: block; font-size: 15px; margin: 10px 0 14px; white-space: pre-wrap; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 230px), 1fr)); gap: 12px; margin: 16px 0; }
dt { color: var(--console-text-secondary); font-size: 13px; }
dd { margin: 3px 0 0; font-variant-numeric: tabular-nums; }
label { display: block; margin: 16px 0 6px; }
</style>
