<template>
  <a-modal :open="true" centered :width="560" :footer="null" :mask-closable="false"
    :closable="!saving" :keyboard="!saving" @cancel="close"
    :title="step === 'result' ? '令牌失效结果' : step === 'review' ? '核对令牌失效操作' : '使 Delegation Token 失效'">
    <TokenTargetDetails :token="token" :connection-id="connectionId" :cluster-name="clusterName" :changed="expiry !== undefined">
      <template v-if="step !== 'edit'">
        <dt>失效方式</dt><dd>{{ immediate ? '立即失效' : duration + ' 毫秒后失效' }}</dd>
      </template>
    </TokenTargetDetails>
    <template v-if="step === 'edit'">
      <a-radio-group v-model:value="mode" aria-label="失效方式" @change="failure = ''">
        <a-radio value="DELAYED">指定时长后失效</a-radio>
        <a-radio value="IMMEDIATE">立即失效</a-radio>
      </a-radio-group>
      <template v-if="!immediate">
        <label for="token-delay">失效前时长（毫秒）</label>
        <a-input id="token-delay" v-model:value="duration" inputmode="numeric" placeholder="例如 300000 表示 5 分钟" />
        <p>从 Kafka 处理请求时起算。请填写短于当前剩余有效期的时长。</p>
      </template>
      <p>只有所有者或指定续期人可以执行此操作。请先确认使用令牌的客户端已准备好切换凭据。</p>
    </template>
    <template v-else-if="step === 'review'">
      <template v-if="immediate">
        <a-alert type="error" show-icon message="Kafka 将立即移除该令牌，无法撤销。使用它的客户端将无法再次用此令牌认证。" />
        <label for="token-confirmation">输入上方完整的令牌 ID 确认</label>
        <a-input id="token-confirmation" v-model:value="confirmation" :disabled="saving" autocomplete="off" />
      </template>
      <a-alert v-else type="warning" show-icon message="此操作将缩短令牌的有效期。到期后，客户端无法再用此令牌认证。" />
    </template>
    <template v-else-if="expiry !== undefined">
      <a-alert type="success" show-icon :message="(immediate ? 'Kafka 已移除令牌，失效时间为 ' : 'Kafka 返回的到期时间为 ') + formatTokenTime(expiry)" />
    </template>
    <a-alert v-if="failure" type="error" show-icon :message="failure" />
    <a-alert v-if="step === 'result'" :type="verified ? 'success' : checking ? 'info' : 'warning'" show-icon
      :message="checking ? '正在重新查询令牌列表…' : readback" />
    <footer>
      <template v-if="step === 'result'">
        <a-button v-if="!verified" :loading="checking" @click="checkResult">再次核对</a-button>
        <a-button type="primary" @click="close">关闭</a-button>
      </template>
      <template v-else>
        <a-button :disabled="saving" @click="close">取消</a-button>
        <a-button v-if="step === 'edit'" type="primary" @click="review">下一步</a-button>
        <template v-else>
          <a-button :disabled="saving" @click="edit">返回修改</a-button>
          <a-button type="primary" danger :loading="saving" :disabled="immediate && confirmation !== token.tokenId"
            @click="submit">{{ immediate ? '确认立即失效' : '确认设置失效时间' }}</a-button>
        </template>
      </template>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { KafkaAclApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import { formatTokenTime, tokenTarget, validTokenDuration, type TokenRow } from './delegationToken';
import TokenTargetDetails from './TokenTargetDetails.vue';

const props = defineProps<{
  connectionId: string;
  clusterName?: string;
  token: TokenRow;
  reload: () => Promise<TokenRow[] | undefined>;
}>();
const emit = defineEmits<{ close: [] }>();
const step = ref<'edit' | 'review' | 'result'>('edit');
const mode = ref<'DELAYED' | 'IMMEDIATE'>('DELAYED');
const immediate = computed(() => mode.value === 'IMMEDIATE');
const duration = ref('');
const confirmation = ref('');
const saving = ref(false);
const failure = ref('');
const expiry = ref<number>();
const checking = ref(false);
const readback = ref('');
const verified = ref(false);
const sameCluster = () => !!props.connectionId && String(getClusterInfo()?.id) === props.connectionId;

function edit() {
  step.value = 'edit';
  confirmation.value = '';
  failure.value = '';
}

function review() {
  if (!immediate.value && (!duration.value || !validTokenDuration(duration.value))) {
    failure.value = '请填写正整数毫秒，最大值为 9223372036854775807';
    return;
  }
  if (!immediate.value && BigInt(duration.value) >= BigInt(props.token.expiryTimestamp - Date.now())) {
    failure.value = '失效前时长须短于当前剩余有效期';
    return;
  }
  failure.value = '';
  step.value = 'review';
}

async function submit() {
  if (saving.value || step.value !== 'review' || (immediate.value && confirmation.value !== props.token.tokenId)) {
    return;
  }
  if (!sameCluster()) {
    failure.value = '集群连接已变化，请刷新页面后重新核对';
    return;
  }
  saving.value = true;
  failure.value = '';
  try {
    const result = await request<unknown, { code: number; msg: string; data: number }>({
      ...KafkaAclApi.expireDelegationToken,
      data: { ...tokenTarget(props.connectionId, props.token), mode: mode.value,
        expiryTimePeriodMs: immediate.value ? '' : duration.value, confirmation: confirmation.value },
    });
    if (result.code === 0) {
      expiry.value = result.data;
    } else {
      failure.value = result.msg;
    }
  } catch {
    failure.value = '未收到操作结果，请核对令牌状态，避免重复提交';
  } finally {
    saving.value = false;
  }
  step.value = 'result';
  await checkResult();
}

async function checkResult() {
  if (checking.value) {
    return;
  }
  checking.value = true;
  try {
    const rows = sameCluster() ? await props.reload() : undefined;
    if (!sameCluster()) {
      readback.value = '集群连接已变化，请返回原集群核对';
    } else if (!rows) {
      readback.value = '未能读取最新令牌列表，请再次核对';
    } else {
      const row = rows.find(t => t.tokenId === props.token.tokenId);
      verified.value = expiry.value !== undefined && (immediate.value ? !row : row?.expiryTimestamp === expiry.value);
      readback.value = !row ? '最新列表中已无此令牌'
        : verified.value ? '已确认列表中的到期时间与 Kafka 返回值一致'
        : '令牌仍在列表中，当前到期时间为 ' + formatTokenTime(row.expiryTimestamp);
    }
  } finally {
    checking.value = false;
  }
}

function close() {
  if (!saving.value) {
    emit('close');
  }
}
</script>

<style scoped>
label { display: block; font-weight: 500; margin: 14px 0 6px; }
p { color: var(--console-text-secondary); font-size: 13px; margin: 6px 0 12px; }
.ant-alert { margin-top: 12px; }
footer { display: flex; flex-wrap: wrap; gap: 8px; justify-content: flex-end; margin-top: 20px; }
</style>
