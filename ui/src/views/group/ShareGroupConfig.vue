<template>
  <a-modal :open="true" :title="group + ' · Share 组配置'" width="980px" :footer="null"
    :closable="!saving" :mask-closable="!saving" :keyboard="!saving" @cancel="$emit('close')">
    <a-alert v-if="error || writeError" type="error" :message="error || writeError" show-icon />
    <a-table :data-source="data ?? []" :loading="loading || saving" :columns="columns" row-key="name" size="small">
      <template #bodyCell="{ column, record, text }">
        <template v-if="column.key === 'value'">
          <a-input v-if="editing === record.name" v-model:value="value" :aria-label="record.name" />
          <span v-else>{{ text ?? '—' }}</span>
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
  if (saving.value) return;
  saving.value = true;
  writeError.value = '';
  const params = { groupId: props.group, name };
  try {
    const result = await request<unknown, { code: number; msg: string }>(restore
      ? { ...ShareGroupApi.restoreConfig, params }
      : { ...ShareGroupApi.updateConfig, data: { ...params, value: value.value } });
    if (result.code !== 0) { writeError.value = result.msg; return; }
    editing.value = '';
    message.success(restore ? '已移除组级覆盖值' : '已保存组配置');
    await refresh();
  } catch {
    writeError.value = '请求失败，请重新打开组配置核对实际值';
  } finally {
    saving.value = false;
  }
}
</script>
