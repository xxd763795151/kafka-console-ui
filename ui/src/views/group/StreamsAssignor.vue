<template>
  <a-modal :open="true" :title="group + ' · Streams 分配器配置'" width="min(640px, 92vw)" :footer="null"
    :closable="!saving" :mask-closable="!saving" :keyboard="!saving" @cancel="emit('close')">
    <a-spin :spinning="loading || saving">
      <a-alert v-if="error || writeError" class="modal-alert" type="error" :message="error || writeError" show-icon />
      <template v-if="data">
        <a-descriptions :column="1" size="small" bordered>
          <a-descriptions-item label="streams.assignor.name">{{ data.value ?? '未报告' }}</a-descriptions-item>
          <a-descriptions-item label="配置来源">{{ data.source }}</a-descriptions-item>
          <a-descriptions-item label="下次分配使用">{{ data.nextAssignor ?? '协调者未报告' }}</a-descriptions-item>
        </a-descriptions>
        <p class="assignor-tip">修改配置后，现有任务分配会保留到下一次重平衡。恢复默认后使用 Broker 注册的第一个分配器。</p>
        <a-form v-if="canEdit && data.editable" layout="vertical" @submit="save(false)">
          <a-form-item label="分配器短名">
            <a-input v-model:value="value" aria-label="分配器短名" placeholder="输入 Broker 已注册的短名" :disabled="saving" />
          </a-form-item>
          <a-space>
            <a-button type="primary" html-type="submit" :disabled="saving || !value.trim()">保存</a-button>
            <a-popconfirm v-if="data.overridden" :title="'移除 ' + group + ' 的分配器覆盖值？'"
              ok-text="恢复" cancel-text="取消" @confirm="save(true)">
              <a-button :disabled="saving">恢复默认</a-button>
            </a-popconfirm>
          </a-space>
        </a-form>
      </template>
    </a-spin>
  </a-modal>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { message } from 'ant-design-vue';
import { StreamsGroupApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import request from '@/utils/request';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface AssignorConfig { value: string | null; source: string; overridden: boolean; editable: boolean; nextAssignor: string | null }
const props = defineProps<{ group: string }>();
const emit = defineEmits<{ close: []; changed: [] }>();
const params = { groupId: props.group };
const { data, loading, error, refresh } = useDiagnostic<AssignorConfig>(StreamsGroupApi.assignor, params);
const canEdit = isAuthorized('group:streams-config:edit');
const saving = ref(false);
const writeError = ref('');
const value = ref('');
watch(data, config => { value.value = config?.value ?? ''; });

async function save(restore: boolean) {
  if (saving.value || (!restore && !value.value.trim())) {
    return;
  }
  saving.value = true;
  writeError.value = '';
  try {
    const result = await request<unknown, { code: number; msg: string }>(restore
      ? { ...StreamsGroupApi.restoreAssignor, params }
      : { ...StreamsGroupApi.updateAssignor, data: { ...params, value: value.value.trim() } });
    if (result.code !== 0) {
      writeError.value = result.msg;
      return;
    }
    message.success(restore ? '已恢复默认分配器' : '已保存分配器配置');
    await refresh();
    emit('changed');
  } catch {
    writeError.value = '请求失败，请重新打开分配器配置核对实际值';
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.modal-alert { margin-bottom: 12px; }
.assignor-tip { margin: 12px 0; color: var(--console-text-alpha-mid); }
</style>
