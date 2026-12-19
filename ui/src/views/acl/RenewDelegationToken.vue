<template>
  <a-modal :open="true" centered :width="560" :footer="null" :mask-closable="false"
    :closable="!saving" :keyboard="!saving" @cancel="close"
    :title="expiry !== undefined ? '续期结果' : reviewing ? '核对令牌续期' : '续期 Delegation Token'">
    <TokenTargetDetails v-bind="props" :changed="expiry !== undefined">
      <template v-if="reviewing">
        <dt>续期时长</dt><dd>{{ duration ? duration + ' 毫秒' : '集群默认值' }}</dd>
      </template>
    </TokenTargetDetails>
    <a-alert v-if="expiry !== undefined" show-icon :type="expiry < token.expiryTimestamp ? 'warning' : 'success'"
      :message="'实际到期时间为 ' + formatTokenTime(expiry)"
      :description="expiry < token.expiryTimestamp ? '到期时间已提前。' : expiry === token.expiryTimestamp ? '到期时间未变。' : ''" />
    <template v-else-if="!reviewing">
      <label for="token-duration">续期时长（毫秒）</label>
      <a-input id="token-duration" v-model:value="duration" inputmode="numeric" @press-enter="review"
        placeholder="例如 3600000 表示 1 小时，留空使用集群默认值" />
      <p>只有所有者和指定续期人可以续期。Kafka 从提交时刻起算，时长受集群续期间隔限制，且无法超过最晚到期时间。</p>
    </template>
    <a-alert v-else-if="!failure" type="warning" show-icon :message="warning" />
    <a-alert v-if="failure" type="error" show-icon :message="failure" />
    <footer>
      <a-button v-if="expiry !== undefined || (reviewing && failure)" type="primary" @click="close">关闭</a-button>
      <template v-else>
        <a-button :disabled="saving" @click="close">取消</a-button>
        <template v-if="reviewing">
          <a-button :disabled="saving" @click="reviewing = false">返回修改</a-button>
          <a-button type="primary" :loading="saving" @click="submit">确认续期</a-button>
        </template>
        <a-button v-else type="primary" @click="review">下一步</a-button>
      </template>
    </footer>
  </a-modal>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { KafkaAclApi } from '@/utils/api';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import { formatTokenTime, tokenTarget, validTokenDuration, type TokenRow } from './delegationToken';
import TokenTargetDetails from './TokenTargetDetails.vue';

const props = defineProps<{ connectionId: string; clusterName?: string; token: TokenRow }>();
const emit = defineEmits<{ close: []; refresh: [] }>();
const duration = ref('');
const reviewing = ref(false);
const saving = ref(false);
const warning = ref('');
const failure = ref('');
const expiry = ref<number>();

function review() {
  if (!validTokenDuration(duration.value)) {
    failure.value = '续期时长须为 1 至 9223372036854775807 之间的整数（毫秒）';
    return;
  }
  failure.value = '';
  const { expiryTimestamp, maxTimestamp } = props.token;
  if (duration.value && BigInt(duration.value) < BigInt(expiryTimestamp - Date.now())) {
    warning.value = '所填时长短于当前剩余有效期，立即提交可能让令牌提前到期。请核对时长和单位。';
  } else if (expiryTimestamp === maxTimestamp) {
    warning.value = '令牌已达到最晚到期时间。继续操作无法延长有效期，还可能让令牌提前到期。';
  } else {
    warning.value = 'Kafka 从提交时刻重新计算有效期。若实际续期时长短于剩余有效期，令牌将提前到期。';
  }
  reviewing.value = true;
}

async function submit() {
  if (saving.value || !reviewing.value || failure.value || expiry.value !== undefined) {
    return;
  }
  if (!props.connectionId || String(getClusterInfo()?.id) !== props.connectionId) {
    failure.value = '集群连接已变化，请刷新页面后重新核对';
    return;
  }
  saving.value = true;
  try {
    const result = await request<unknown, { code: number; msg: string; data: number }>({
      ...KafkaAclApi.renewDelegationToken,
      data: { ...tokenTarget(props.connectionId, props.token), renewTimePeriodMs: duration.value },
    });
    if (result.code === 0) {
      expiry.value = result.data;
    } else {
      failure.value = result.msg;
    }
  } catch {
    failure.value = '未收到续期结果，请先刷新列表核对实际到期时间，避免重复续期';
  } finally {
    saving.value = false;
    emit('refresh');
  }
}

function close() {
  if (!saving.value) {
    emit('close');
  }
}
</script>

<style scoped>
label { display: block; margin-bottom: 6px; font-weight: 500; }
p { margin: 6px 0 12px; font-size: 13px; color: var(--console-text-secondary); }
footer { display: flex; flex-wrap: wrap; gap: 8px; justify-content: flex-end; margin-top: 20px; }
</style>
