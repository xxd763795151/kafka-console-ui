<template>
  <a-modal :open="true" title="初始化 Share 组位点" width="min(760px, 92vw)" :footer="null"
    :closable="!busy" :mask-closable="!busy" :keyboard="!busy" @cancel="$emit('close')">
    <a-form layout="vertical">
      <a-form-item label="目标 Share 组 ID">
        <a-input v-model:value="group" :disabled="!!busy" placeholder="新组或处于 Empty 状态的 Share 组" />
      </a-form-item>
      <a-form-item label="位点来源">
        <a-radio-group v-model:value="mode" :disabled="!!busy">
          <a-radio-button v-if="canRead" value="group">普通消费组</a-radio-button>
          <a-radio-button value="csv">CSV 文件</a-radio-button>
        </a-radio-group>
      </a-form-item>
      <a-form-item v-if="mode === 'group'" label="源消费组 ID" html-for="share-offset-source-group">
        <a-auto-complete id="share-offset-source-group" v-model:value="source" :options="sourceOptions"
          :disabled="!!busy" :default-active-first-option="false" :virtual="false" allow-clear
          placeholder="输入完整组 ID，或从已加载的普通消费组中选择" />
      </a-form-item>
      <a-form-item v-else label="CSV 文件">
        <div class="csv-actions">
          <input type="file" accept=".csv,text/csv" :disabled="!!busy" aria-label="选择位点 CSV 文件" @change="selectFile" />
          <a :href="csvTemplateUrl" download="share-offsets-template.csv"><DownloadOutlined /> 下载三列模板</a>
        </div>
        <template #extra>
          <div>UTF-8 编码，无表头。两种格式不能混用，四列文件仅导入与目标组 ID 匹配的行。</div>
          <div class="csv-examples">
            <span>三列（Topic、分区、位点）</span>
            <code>{{ csvExample }}</code>
            <span>四列（组 ID、Topic、分区、位点）</span>
            <code>share-demo,{{ csvExample }}</code>
          </div>
        </template>
      </a-form-item>
      <a-button :disabled="!!busy || !group.trim() || (mode === 'group' ? !source?.trim() : !file)"
        :loading="busy === 'preview'" @click="preview">预览位点</a-button>
    </a-form>
    <a-alert v-if="error" type="warning" :message="error" show-icon />
    <template v-if="rows.length">
      <p>{{ group }} · {{ rows.length }} 个分区</p>
      <a-table :data-source="rows" :columns="columns" :row-key="rowKey" :scroll="{ x: 'max-content' }" size="small">
        <template #bodyCell="{ column, record, text }">
          <template v-if="column.key === 'result'">{{ record.success ? '成功' : record.error }}</template>
          <template v-else>{{ text }}</template>
        </template>
      </a-table>
      <div v-if="!submitted" class="submit-action">
        <a-popconfirm :title="'确认将预览中的 ' + rows.length + ' 个分区写入 ' + group + '？已有分区的起始位点将被覆盖。'"
          ok-text="确认写入" cancel-text="取消" @confirm="initialize">
          <a-button danger v-action:group:share-offset:initialize :disabled="!!busy" :loading="busy === 'write'">初始化预览中的分区</a-button>
        </a-popconfirm>
      </div>
    </template>
  </a-modal>
</template>
<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { DownloadOutlined } from '@ant-design/icons-vue';
import { ShareGroupApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';

interface Offset { topic: string; partition: number; offset: string }
interface Result extends Offset { success: boolean; error: string | null }
interface Response<T> { code: number; msg: string; data: T }
const props = defineProps<{ sourceGroupIds: string[] }>();
const emit = defineEmits<{ close: []; submitted: [] }>();
const canRead = isAuthorized('group:consumer-detail');
const mode = ref<'group' | 'csv'>(canRead ? 'group' : 'csv');
const group = ref('');
const source = ref<string>();
const sourceOptions = computed(() => {
  const query = source.value?.toLowerCase() ?? '';
  const options: { value: string }[] = [];
  for (const id of props.sourceGroupIds) {
    if (id.toLowerCase().includes(query)) {
      options.push({ value: id });
      if (options.length === 20) {
        break;
      }
    }
  }
  return options;
});
const file = ref<File>();
const csvExample = 'example-topic,0,100';
const csvTemplateUrl = 'data:text/csv;charset=utf-8,' + encodeURIComponent(`${csvExample}\r\nexample-topic,1,200\r\n`);
const rows = ref<Offset[]>([]);
const submitted = ref(false);
const busy = ref<'preview' | 'write'>();
const error = ref('');
const clusterId = () => getClusterInfo()?.id;
let previewCluster: ReturnType<typeof clusterId>;
const rowKey = (row: Offset) => row.topic + ':' + row.partition;
const columns = computed(() => [
  { title: 'Topic', dataIndex: 'topic' }, { title: '分区', dataIndex: 'partition' },
  { title: '目标起始位点', dataIndex: 'offset' }, ...(submitted.value ? [{ title: '写入结果', key: 'result' }] : []),
]);

watch([group, source, mode, file], () => {
  rows.value = [];
  error.value = '';
  submitted.value = false;
});
watch(mode, () => { file.value = undefined; });
function selectFile(event: Event) {
  file.value = (event.target as HTMLInputElement).files?.[0];
}
async function preview() {
  if (busy.value) {
    return;
  }
  busy.value = 'preview';
  error.value = '';
  submitted.value = false;
  rows.value = [];
  previewCluster = clusterId();
  try {
    const config = mode.value === 'group'
      ? { ...ShareGroupApi.committedOffsets, params: { sourceGroup: source.value } }
      : { ...ShareGroupApi.csvPreview, data: { groupId: group.value, csv: await file.value!.text() } };
    const res = await request<unknown, Response<Offset[]>>(config);
    if (res.code === 0) {
      rows.value = res.data;
    } else {
      error.value = res.msg;
    }
  } catch {
    error.value = '无法读取位点，请检查来源后重新预览';
  } finally {
    busy.value = undefined;
  }
}
async function initialize() {
  if (busy.value || submitted.value || !rows.value.length) {
    return;
  }
  if (clusterId() !== previewCluster) {
    rows.value = [];
    error.value = '当前集群已切换，请重新预览';
    return;
  }
  busy.value = 'write';
  error.value = '';
  try {
    const res = await request<unknown, Response<Result[]>>({
      ...ShareGroupApi.initialize, data: { groupId: group.value, partitions: rows.value },
    });
    if (res.code === 0) {
      rows.value = res.data;
      submitted.value = true;
    } else {
      error.value = res.msg;
    }
  } catch {
    rows.value = [];
    error.value = '未收到写入结果，请在目标组核对实际位点';
  } finally {
    busy.value = undefined;
    emit('submitted');
  }
}
</script>
<style scoped>
.ant-alert, p { margin-top: 16px; }
.csv-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px 16px; }
.csv-actions input { max-width: 100%; }
.csv-examples { display: grid; grid-template-columns: max-content 1fr; column-gap: 12px; }
.csv-examples code { color: var(--console-text-alpha-high); overflow-wrap: anywhere; }
@media (max-width: 640px) {
  .csv-examples { grid-template-columns: 1fr; }
}
.submit-action { margin-top: 12px; }
</style>
