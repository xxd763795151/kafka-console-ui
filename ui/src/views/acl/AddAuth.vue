<template>
  <a-modal :title="existing ? '增加权限' : '新增主体权限'" :open="true" width="min(660px, 96vw)" centered
    ok-text="提交" cancel-text="取消" :confirm-loading="saving"
    :ok-button-props="{ disabled: !hostReady, htmlType: 'submit', form: 'acl-grant' }"
    :mask-closable="false" :closable="!saving" :keyboard="!saving" :cancel-button-props="{ disabled: saving }"
    @cancel="emit('addAuthDialog', { refresh: false })">
    <a-form id="acl-grant" :model="form" :disabled="saving" :label-col="{ sm: { span: 5 } }"
      :wrapper-col="{ sm: { span: 18 } }" @finish="submit">
      <a-form-item :label="existing ? '用户名' : '主体标识'" name="username"
        :rules="[{ required: true, whitespace: true, message: '请输入主体标识' }]">
        <a-input v-model:value="form.username" :disabled="existing || saving" />
      </a-form-item>
      <a-form-item label="资源类型" name="resourceType">
        <a-radio-group v-model:value="form.resourceType">
          <a-radio value="TOPIC">Topic</a-radio>
          <a-radio value="GROUP">消费组</a-radio>
        </a-radio-group>
      </a-form-item>
      <a-form-item label="资源名称" name="resourceName"
        :rules="[{ required: true, whitespace: true, message: '请输入资源名称' }]">
        <a-input v-model:value="form.resourceName" placeholder="请输入 Topic 或消费组名称" />
      </a-form-item>
      <a-form-item label="主机" name="host" required :validate-status="hostError ? 'error' : undefined">
        <a-input v-model:value="form.host" placeholder="单个 IP、CIDR 网段或 *" />
        <template #extra>
          <div class="host-hint" aria-live="polite">
            <div v-if="hostError" class="host-error">
              {{ hostError }}
              <a-button v-if="cidr" type="link" size="small" @click="retry++">重新校验</a-button>
            </div>
            <div v-else-if="cidr && !version">正在校验网段和集群版本…</div>
            <div v-else-if="cidr">当前 metadata.version 为 {{ version }}，支持 CIDR。</div>
            <div v-else>* 匹配所有主机。CIDR 需要 metadata.version ≥ 4.4-IV1。</div>
            <div>网段示例：<code>192.0.2.0/24</code> 或 <code>2001:db8::/32</code></div>
          </div>
        </template>
      </a-form-item>
      <a-form-item label="操作类型" name="operation" :rules="[{ required: true, message: '请选择操作类型' }]">
        <a-select v-model:value="form.operation" placeholder="请选择操作类型">
          <a-select-option v-for="operation in operations" :key="operation">{{ operation }}</a-select-option>
        </a-select>
      </a-form-item>
      <a-form-item label="权限类型" name="permissionType">
        <a-radio-group v-model:value="form.permissionType">
          <a-radio value="ALLOW">允许</a-radio>
          <a-radio value="DENY">拒绝</a-radio>
        </a-radio-group>
      </a-form-item>
      <a-alert v-if="failure" type="error" show-icon :message="failure" />
    </a-form>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { message } from 'ant-design-vue';
import { KafkaAclApi } from '@/utils/api';
import request from '@/utils/request';

const props = defineProps<{ username?: string }>();
const emit = defineEmits<{ addAuthDialog: [result: { refresh: boolean }] }>();
const existing = props.username !== undefined;
const form = reactive({
  username: props.username ?? '', resourceType: 'TOPIC', resourceName: '',
  host: '*', operation: undefined as string | undefined, permissionType: 'ALLOW',
});
const saving = ref(false);
const failure = ref('');
const operations = ref<string[]>([]);
const version = ref('');
const hostError = ref('');
const retry = ref(0);
const cidr = computed(() => form.host.includes('/'));
const hostReady = computed(() => !hostError.value && (!cidr.value || !!version.value));
type Result<T> = { code: number; msg: string; data: T };

watch([() => form.host, retry], ([host], _, onCleanup) => {
  version.value = '';
  failure.value = '';
  hostError.value = host.trim() ? '' : '请输入主机，匹配所有主机请填写 *';
  if (!cidr.value) {
    return;
  }

  let active = true;
  const timer = window.setTimeout(async () => {
    try {
      const res = await request<unknown, Result<string>>({ ...KafkaAclApi.validateHost, data: { host } });
      if (!active) {
        return;
      }
      if (res.code === 0) {
        version.value = res.data;
      } else {
        hostError.value = res.msg;
      }
    } catch {
      if (active) {
        hostError.value = '无法校验 CIDR 主机，请重试';
      }
    }
  }, 350);
  onCleanup(() => {
    active = false;
    window.clearTimeout(timer);
  });
});

onMounted(async () => {
  try {
    const res = await request<unknown, Result<string[]>>(KafkaAclApi.getOperationList);
    if (res.code === 0) {
      operations.value = res.data;
    } else {
      message.error(res.msg);
    }
  } catch {
    // The request interceptor reports transport errors.
  }
});

async function submit() {
  if (saving.value || !hostReady.value) {
    return;
  }
  saving.value = true;
  failure.value = '';
  try {
    const res = await request<unknown, Result<void>>({ ...KafkaAclApi.addAclAuth, data: { ...form } });
    if (res.code !== 0) {
      failure.value = res.msg;
      return;
    }
    message.success('已增加权限');
    emit('addAuthDialog', { refresh: true });
  } catch {
    // The request interceptor reports transport errors.
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.host-hint {
  margin-top: 4px;
  overflow-wrap: anywhere;
}
.host-error {
  color: var(--console-danger);
}
</style>
