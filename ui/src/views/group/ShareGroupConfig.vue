<template>
  <a-modal :open="true" :title="group + ' · Share 组配置'" width="min(980px, 92vw)" :footer="null"
    :closable="!saving" :mask-closable="!saving" :keyboard="!saving" @cancel="$emit('close')">
    <a-alert v-if="error || writeError" class="modal-alert" type="error" :message="error || writeError" show-icon />
    <a-alert v-if="dlqError" class="modal-alert" type="warning" :message="'死信队列：' + dlqError" show-icon />
    <p v-if="dlqSettings?.length" class="dlq-tip">死信 Topic 名称须符合集群前缀（默认 <code>dlq.</code>）。手动创建的 Topic 需设置
      <code>errors.deadletterqueue.group.enable=true</code>。集群开启死信 Topic 自动创建后，也可以填写尚未创建的 Topic。</p>
    <a-table :data-source="[...(dlqSettings ?? []), ...(data ?? [])]" :loading="loading || dlqLoading || saving" :columns="columns" :scroll="{ x: 'max-content' }" row-key="name" size="small">
      <template #bodyCell="{ column, record, text }">
        <template v-if="column.dataIndex === 'name' && labels[record.name]">
          {{ labels[record.name] }}<br /><code>{{ record.name }}</code>
        </template>
        <template v-else-if="column.key === 'value'">
          <a-select v-if="editing === copySetting && record.name === copySetting" v-model:value="value" style="min-width: 120px"
            :options="[{ value: 'true', label: '复制' }, { value: 'false', label: '不复制' }]" aria-label="复制原消息" />
          <a-input v-else-if="editing === record.name" v-model:value="value" :aria-label="record.name" />
          <template v-else>
            {{ record.name === topicSetting && !text ? '未配置' : text ?? '—' }}
            <router-link v-if="record.name === topicSetting && text && !saving && canSearch" class="dlq-link"
              :to="{ name: 'Message', query: { dlqTopic: text, shareGroup: group } }">查看死信消息</router-link>
          </template>
        </template>
        <template v-if="column.key === 'actions' && record.editable">
          <a-space v-if="editing === record.name">
            <a-button size="small" type="primary" :disabled="!value.trim()" @click="save(record.name)">保存</a-button>
            <a-button size="small" @click="editing = ''">取消</a-button>
          </a-space>
          <a-space v-else>
            <a-button size="small" v-action:group:share-config:edit @click="edit(record.name, record.value)">编辑</a-button>
            <a-popconfirm v-if="record.overridden && canEdit" :title="'移除 ' + record.name + ' 的组级覆盖值？'"
              @confirm="save(record.name, true)">
              <a-button size="small">恢复默认</a-button>
            </a-popconfirm>
          </a-space>
        </template>
      </template>
    </a-table>
  </a-modal>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { message } from 'ant-design-vue';
import { ShareGroupApi } from '@/utils/api';
import request from '@/utils/request';
import { useDiagnostic } from '@/utils/use-diagnostic';
import { isAuthorized } from '@/utils/auth';

const props = defineProps<{ group: string }>();
defineEmits<{ close: [] }>();
interface Setting { name: string; value: string | null; source: string; overridden: boolean; editable: boolean }
const { data, loading, error, refresh } = useDiagnostic<Setting[]>(ShareGroupApi.config, { groupId: props.group });
const { data: dlqSettings, loading: dlqLoading, error: dlqError, refresh: refreshDlq } =
  useDiagnostic<Setting[]>(ShareGroupApi.dlqConfig, { groupId: props.group });
const topicSetting = 'errors.deadletterqueue.topic.name';
const copySetting = 'errors.deadletterqueue.copy.record.enable';
const labels: Record<string, string> = { [topicSetting]: '死信 Topic', [copySetting]: '复制原消息的 Key 和消息体' };
const canSearch = isAuthorized('message:search-time');
const canEdit = isAuthorized('group:share-config:edit');
const columns = [
  { title: '配置项', dataIndex: 'name' }, { title: '当前值', key: 'value', dataIndex: 'value' },
  { title: '来源', dataIndex: 'source' }, ...(canEdit ? [{ title: '操作', key: 'actions' }] : []),
];
const editing = ref('');
const value = ref('');
const saving = ref(false);
const writeError = ref('');
function edit(name: string, current: string | null) {
  editing.value = name;
  value.value = current ?? '';
  writeError.value = '';
}
async function save(name: string, restore = false) {
  if (saving.value) {
    return;
  }
  saving.value = true;
  writeError.value = '';
  const params = { groupId: props.group, name };
  try {
    const result = await request<unknown, { code: number; msg: string }>(restore
      ? { ...ShareGroupApi.restoreConfig, params }
      : { ...ShareGroupApi.updateConfig, data: { ...params, value: value.value } });
    if (result.code !== 0) {
      writeError.value = result.msg;
      return;
    }
    editing.value = '';
    message.success(restore ? '已移除组级覆盖值' : '已保存组配置');
    await (labels[name] ? refreshDlq() : refresh());
  } catch {
    writeError.value = '请求失败，请重新打开组配置核对实际值';
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.modal-alert { margin-bottom: 12px; }
.dlq-tip { margin: 0 0 12px; color: var(--console-text-alpha-mid); }
.dlq-link { margin-left: 8px; }
</style>
