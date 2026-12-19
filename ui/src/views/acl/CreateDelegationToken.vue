<template>
  <a-modal :open="true" centered :width="570" :footer="null" :mask-closable="false"
    :closable="!saving && !created" :keyboard="!saving && !created" @cancel="close"
    :title="created ? '令牌已签发' : reviewing ? '核对令牌申请' : '申请 Delegation Token'">
    <section class="application">
      <p>目标集群　<strong>{{ clusterName }}（ID {{ connectionId }}）</strong></p>
      <template v-if="created">
        <a-alert type="warning" show-icon message="请妥善保存令牌 ID 和密钥。关闭后，管理台无法再次显示密钥。" />
        <dl>
          <dt>令牌 ID</dt><dd><code>{{ created.token.tokenId }}</code></dd>
          <dt>所有者</dt><dd>{{ created.token.owner }}</dd>
          <dt>续期人</dt><dd>{{ created.token.renewers.join('、') || '无' }}</dd>
          <dt>当前到期时间</dt><dd>{{ formatTime(created.token.expiryTimestamp) }}</dd>
          <dt>最晚到期时间</dt><dd>{{ formatTime(created.token.maxTimestamp) }}</dd>
        </dl>
        <div class="secret">
          <strong>HMAC 密钥（Base64）</strong>
          <a-button type="link" size="small" @click="visible = !visible">{{ visible ? '隐藏' : '显示密钥' }}</a-button>
          <a-button size="small" @click="copySecret">复制密钥</a-button>
        </div>
        <code class="value">{{ visible ? created.hmac : '••••••••••••••••' }}</code>
        <footer><a-button type="primary" @click="close">我已保存，关闭</a-button></footer>
      </template>
      <template v-else>
        <template v-if="!reviewing">
          <label for="token-owner">所有者</label>
          <a-input id="token-owner" v-model:value="owner" placeholder="留空使用当前 Kafka 连接账号" />
          <p class="hint">格式为 类型:名称，例如 User:orders。代他人申请需要 CREATE_TOKENS 权限。</p>
          <label for="token-renewers">续期人</label>
          <a-textarea id="token-renewers" v-model:value="renewersText" :auto-size="{ minRows: 2, maxRows: 5 }"
            placeholder="可选，每行一个 User:名称" />
          <p class="hint">续期人可以通过 Kafka API 获取密钥并续期。请仅填写可信主体。</p>
          <label for="token-lifetime">最大有效期（毫秒）</label>
          <a-input id="token-lifetime" v-model:value="lifetime" inputmode="numeric"
            placeholder="例如 3600000 表示 1 小时，留空使用集群默认值" />
          <p class="hint">实际有效期受集群上限约束。当前到期时间可能早于最晚到期时间。</p>
        </template>
        <template v-else>
          <dl>
            <dt>所有者</dt><dd>{{ owner || '当前 Kafka 连接账号' }}</dd>
            <dt>续期人</dt><dd>{{ renewers.join('、') || '无' }}</dd>
            <dt>最大有效期</dt><dd>{{ lifetime ? lifetime + ' 毫秒' : '集群默认值' }}</dd>
          </dl>
          <a-alert type="warning" show-icon message="持有令牌 ID 和密钥即可使用所有者的权限。请核对集群与主体，确保连接安全。" />
        </template>
        <a-alert v-if="failure" type="error" :message="failure" show-icon />
        <footer>
          <a-button :disabled="saving" @click="close">取消</a-button>
          <template v-if="reviewing">
            <a-button :disabled="saving" @click="reviewing = false; failure = ''">返回修改</a-button>
            <a-button type="primary" :loading="saving" @click="submit">确认申请</a-button>
          </template>
          <a-button v-else type="primary" @click="review">下一步</a-button>
        </footer>
      </template>
    </section>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef } from 'vue';
import { message } from 'ant-design-vue';
import dayjs from 'dayjs';
import { KafkaAclApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import { validTokenDuration, type TokenRow } from './delegationToken';

interface CreatedToken { token: TokenRow; hmac: string }
const props = defineProps<{ connectionId: string; clusterName?: string }>();
const emit = defineEmits<{ close: []; created: [] }>();
const owner = ref('');
const renewersText = ref('');
const renewers = computed(() => renewersText.value.split('\n').map(s => s.trim()).filter(Boolean));
const lifetime = ref('');
const reviewing = ref(false);
const saving = ref(false);
const failure = ref('');
const created = shallowRef<CreatedToken>();
const visible = ref(false);
const formatTime = (ms: number) => dayjs(ms).format('YYYY-MM-DD HH:mm:ss');

function review() {
  const validPrincipal = (s: string) => /^[^:\s]+:\S.*$/u.test(s) && s === s.trim();
  if (owner.value && !validPrincipal(owner.value)) {
    failure.value = '所有者应为“类型:名称”，例如 User:orders';
  } else if (renewers.value.some(s => !s.startsWith('User:') || !validPrincipal(s))) {
    failure.value = '请每行填写一个续期人，格式为 User:名称';
  } else if (new Set(renewers.value).size !== renewers.value.length) {
    failure.value = '续期人不能重复';
  } else if (!validTokenDuration(lifetime.value)) {
    failure.value = '最大有效期须为 1 至 9223372036854775807 之间的整数（毫秒）';
  } else {
    failure.value = '';
    reviewing.value = true;
  }
}

async function submit() {
  if (saving.value || created.value || !reviewing.value) {
    return;
  }
  if (!props.connectionId || String(getClusterInfo()?.id) !== props.connectionId) {
    failure.value = '集群连接已变化，请刷新页面后重新核对';
    return;
  }
  saving.value = true;
  failure.value = '';
  try {
    const result = await request<unknown, { code: number; msg: string; data: CreatedToken }>({
      ...KafkaAclApi.createDelegationToken,
      data: { connectionId: props.connectionId, owner: owner.value, renewers: renewers.value, maxLifetimeMs: lifetime.value },
    });
    if (result.code !== 0) {
      failure.value = result.msg;
      return;
    }
    created.value = result.data;
    emit('created');
  } catch {
    failure.value = '未收到申请结果，请先刷新令牌列表核对，避免重复申请';
  } finally {
    saving.value = false;
  }
}

async function copySecret() {
  if (!created.value) {
    return;
  }
  try {
    await navigator.clipboard.writeText(created.value.hmac);
    message.success('密钥已复制，请妥善保管并及时清空剪贴板');
  } catch {
    message.warning('无法写入剪贴板，请显示密钥后手动复制');
  }
}

function close() {
  if (saving.value) {
    return;
  }
  created.value = undefined;
  emit('close');
}
window.addEventListener('pagehide', close);
onBeforeUnmount(() => {
  window.removeEventListener('pagehide', close);
  created.value = undefined;
});
</script>

<style scoped>
.application { overflow-wrap: anywhere; }
label { display: block; font-weight: 500; margin: 14px 0 6px; }
.hint { color: var(--console-text-secondary); font-size: 13px; margin: 5px 0 12px; }
dl { display: grid; grid-template-columns: 100px 1fr; gap: 8px 12px; margin: 16px 0; }
dt { color: var(--console-text-secondary); }
dd { margin: 0; white-space: pre-wrap; }
.secret, footer { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.secret strong { margin-right: auto; }
.value { display: block; background: var(--console-bg-token); padding: 10px; margin-top: 8px; user-select: all; }
.ant-alert { margin-top: 12px; }
footer { justify-content: flex-end; margin-top: 20px; }
</style>
