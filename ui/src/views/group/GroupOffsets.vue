<template>
  <a-modal :open="true" :title="group + ' · ' + offsetTitle" width="min(820px, 92vw)" :footer="null"
    :closable="!saving" :mask-closable="!saving" :keyboard="!saving" @cancel="$emit('close')">
    <a-alert v-if="error || submitError" class="modal-alert" type="warning" :message="error || submitError" show-icon />
    <p v-if="(canReset || canDelete) && state !== 'Empty'" class="state-tip">组状态为 {{ state }}。停止应用并重新查询组列表，组进入 Empty 后可修改位点。</p>
    <a-table :data-source="data ?? []" :loading="loading" :columns="columns" :row-key="key"
      :scroll="{ x: 'max-content' }" :locale="{ emptyText: '没有已记录的分区位点' }">
      <template #bodyCell="{ column, record, text }">
        <a-input v-if="column.key === 'target'" v-model:value="draft[key(record)]" :disabled="saving"
          inputmode="numeric" placeholder="保留当前位点" :aria-label="key(record) + ' 的目标位点'" />
        <template v-else>{{ text ?? '未记录' }}</template>
      </template>
    </a-table>
    <template v-if="editable">
      <p v-if="invalid" class="invalid-tip">目标位点必须是 0 到 9223372036854775807 之间的整数。</p>
      <div class="reset-action">
        <a-popconfirm :title="'确认重置 ' + group + ' 的 ' + targets.length + ' 个分区？消费将从新位点开始。'"
          ok-text="确认重置" cancel-text="取消" @confirm="reset">
          <a-button danger v-action:[resetPermission] :disabled="!targets.length || invalid || loading || saving" :loading="pending === 'reset'">
            重置已填写的分区
          </a-button>
        </a-popconfirm>
      </div>
    </template>
    <div v-if="canDelete && state === 'Empty'" class="topic-delete">
      <a-select v-model:value="selectedTopics" mode="multiple" aria-label="要删除位点的 Topic"
        placeholder="选择要删除位点的 Topic" :options="topicOptions" :disabled="loading || saving" />
      <a-popconfirm :title="'确认删除 ' + group + ' 在 ' + selectedTopics.join('、') + ' 上的全部分区位点？'"
        ok-text="删除位点" cancel-text="取消" @confirm="deleteOffsets">
        <a-button danger v-action:group:share-offset:delete :disabled="!selectedTopics.length || loading || saving" :loading="pending === 'delete'">
          删除所选 Topic 的位点
        </a-button>
      </a-popconfirm>
    </div>
    <div v-if="deleteResults.length" class="reset-results" aria-live="polite">
      <h4>本次删除结果</h4>
      <ul><li v-for="r in deleteResults" :key="r.topic">{{ r.topic }}：{{ r.success ? '已删除位点' : r.error }}</li></ul>
    </div>
    <div v-if="results.length" class="reset-results" aria-live="polite">
      <h4>本次重置结果</h4>
      <ul><li v-for="r in results" :key="key(r)">{{ r.topic }} / {{ r.partition }} → {{ r.offset }}：{{ r.success ? '成功' : r.error }}</li></ul>
    </div>
  </a-modal>
</template>
<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { DiagnosticsApi, ShareGroupApi, StreamsGroupApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import request from '@/utils/request';
import { useDiagnostic } from '@/utils/use-diagnostic';
const props = defineProps<{ group: string; state: string; type: 'Streams' | 'Share' }>();
defineEmits<{ close: [] }>();
interface Partition { topic: string; partition: number }
interface Offset extends Partition { startOffset?: string | null; offset?: string }
interface Result extends Partition { offset: string; success: boolean; error: string | null }
interface TopicResult { topic: string; success: boolean; error: string | null }
const share = props.type === 'Share';
const offsetTitle = share ? '分区起始位点' : '分区已提交位点';
const resetPermission = share ? 'group:share-offset:reset' : 'group:streams-offset:reset';
const api = share ? ShareGroupApi : StreamsGroupApi;
const { data, loading, error, refresh } = useDiagnostic<Offset[]>(share ? DiagnosticsApi.shareOffsets : StreamsGroupApi.offsets, { groupId: props.group });
const canReset = isAuthorized(resetPermission);
const canDelete = share && isAuthorized('group:share-offset:delete');
const selectedTopics = ref<string[]>([]);
const topicOptions = computed(() => [...new Set(data.value?.map(r => r.topic))].map(value => ({ value })));
const deleteResults = ref<TopicResult[]>([]);
const editable = computed(() => canReset && props.state === 'Empty');
const columns = computed(() => [
  { title: 'Topic', dataIndex: 'topic' }, { title: '分区', dataIndex: 'partition' }, { title: share ? '起始位点' : '已提交位点', dataIndex: share ? 'startOffset' : 'offset' },
  ...(editable.value ? [{ title: '目标位点', key: 'target' }] : []),
]);
const key = (row: Partition) => row.topic + ':' + row.partition;
const draft = reactive<Record<string, string>>({});
const targets = computed(() => (data.value ?? []).filter(r => draft[key(r)]?.trim()).map(r =>
  ({ topic: r.topic, partition: r.partition, offset: draft[key(r)].trim() })));
const invalid = computed(() => targets.value.some(r => !/^[0-9]+$/.test(r.offset) || BigInt(r.offset) > 9223372036854775807n));
const results = ref<Result[]>([]);
const pending = ref<'reset' | 'delete' | null>(null);
const saving = computed(() => pending.value !== null);
const submitError = ref('');
async function reset() {
  if (!editable.value || !targets.value.length || invalid.value || saving.value) {
    return;
  }
  pending.value = 'reset';
  results.value = [];
  deleteResults.value = [];
  submitError.value = '';
  try {
    const res = await request<unknown, { code: number; msg: string; data: Result[] }>({
      ...api.resetOffsets, data: { groupId: props.group, partitions: targets.value },
    });
    if (res.code !== 0) {
      submitError.value = res.msg;
      return;
    }
    results.value = res.data;
    for (const row of res.data) {
      if (row.success) {
        delete draft[key(row)];
      }
    }
  } catch {
    submitError.value = '请求失败，请刷新并核对各分区的实际位点';
  } finally {
    await refresh();
    pending.value = null;
  }
}

async function deleteOffsets() {
  if (!canDelete || props.state !== 'Empty' || !selectedTopics.value.length || saving.value || loading.value) {
    return;
  }
  pending.value = 'delete';
  results.value = [];
  deleteResults.value = [];
  submitError.value = '';
  try {
    const res = await request<unknown, { code: number; msg: string; data: TopicResult[] }>({
      ...ShareGroupApi.deleteOffsets, data: { groupId: props.group, topics: selectedTopics.value },
    });
    if (res.code !== 0) {
      submitError.value = res.msg;
      return;
    }
    deleteResults.value = res.data;
    const deleted = new Set(res.data.filter(row => row.success).map(row => row.topic));
    for (const row of data.value ?? []) {
      if (deleted.has(row.topic)) {
        delete draft[key(row)];
      }
    }
  } catch {
    submitError.value = '删除请求失败，请核对各 Topic 的实际位点';
  } finally {
    await refresh();
    selectedTopics.value = [];
    pending.value = null;
  }
}
</script>
<style scoped>
.modal-alert { margin-bottom: 12px; }
.state-tip { margin: 0 0 12px; color: var(--console-text-alpha-mid); }
.invalid-tip { margin: 12px 0 0; color: var(--console-danger-bright); }
.reset-action { margin-top: 12px; }
.reset-results { margin-top: 16px; }
.topic-delete { display: flex; gap: 8px; margin-top: 16px; }
.topic-delete .ant-select { flex: 1; min-width: 0; }
</style>
