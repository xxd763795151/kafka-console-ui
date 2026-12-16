<template>
  <section class="tokens">
    <div class="toolbar">
      <a-input v-model:value="search" allow-clear aria-label="搜索令牌"
        placeholder="搜索令牌 ID、所有者、申请人或续期人">
        <template #prefix><SearchOutlined /></template>
      </a-input>
      <a-button v-action:acl:delegation-token :loading="loading" @click="refresh">
        <template #icon><ReloadOutlined /></template>刷新
      </a-button>
      <a-button v-action:acl:delegation-token:create type="primary" :disabled="!data" @click="creating = true">
        申请令牌
      </a-button>
    </div>
    <a-alert v-if="error" type="warning" :message="error" show-icon />
    <template v-else>
      <p class="scope">
        <strong v-if="data">可见 {{ data.length }} 条</strong>
        仅显示当前 Kafka 连接账号有权查看的令牌。按当前到期时间升序排列，时间使用浏览器本地时区。
      </p>
      <a-table :columns="columns" :data-source="rows" row-key="tokenId" :loading="loading"
        size="middle" table-layout="fixed" :scroll="{ x: 1080 + actionWidth }" :pagination="{ hideOnSinglePage: true }"
        :locale="{ emptyText: data?.length ? '没有符合搜索条件的令牌' : '当前 Kafka 连接账号暂无可见令牌' }">
        <template #bodyCell="{ column, record, text }">
          <template v-if="column.key === 'actions'">
            <a-button v-action:acl:delegation-token:renew type="link" size="small" :disabled="!validTarget(record)"
              @click="renewing = record">续期</a-button>
            <a-button v-action:acl:delegation-token:expire type="link" size="small" danger :disabled="!validTarget(record)"
              @click="expiring = record">失效</a-button>
          </template>
          <template v-else-if="column.key === 'renewers'">
            <code v-for="principal in record.renewers" :key="principal">{{ principal }}</code>
            <span v-if="!record.renewers.length" class="muted">无</span>
          </template>
          <template v-else-if="typeof text === 'number'">
            <time v-if="validTime(text)">{{ dayjs(text).format('YYYY-MM-DD HH:mm:ss') }}</time>
            <span v-else class="muted">未报告</span>
          </template>
          <code v-else-if="text">{{ text }}</code>
          <span v-else class="muted">未报告</span>
        </template>
      </a-table>
    </template>
    <CreateDelegationToken v-if="creating" :connection-id="connectionId" :cluster-name="clusterName"
      @created="refresh" @close="creating = false" />
    <RenewDelegationToken v-if="renewing" :token="renewing" :connection-id="connectionId" :cluster-name="clusterName"
      @refresh="refresh" @close="renewing = undefined" />
    <ExpireDelegationToken v-if="expiring" :token="expiring" :connection-id="connectionId" :cluster-name="clusterName"
      :reload="reloadTokens" @close="expiring = undefined" />
  </section>
</template>

<script setup lang="ts">
import { computed, ref, shallowRef } from 'vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import dayjs from 'dayjs';
import { KafkaAclApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import { getClusterInfo } from '@/utils/local-cache';
import { useDiagnostic } from '@/utils/use-diagnostic';
import CreateDelegationToken from './CreateDelegationToken.vue';
import ExpireDelegationToken from './ExpireDelegationToken.vue';
import RenewDelegationToken from './RenewDelegationToken.vue';
import type { TokenRow } from './delegationToken';

const { id, clusterName } = getClusterInfo() ?? {};
const connectionId = String(id ?? '');
const creating = ref(false);
const canRenew = isAuthorized('acl:delegation-token:renew');
const canExpire = isAuthorized('acl:delegation-token:expire');
const actionWidth = canRenew && canExpire ? 128 : canRenew || canExpire ? 80 : 0;
const renewing = shallowRef<TokenRow>();
const expiring = shallowRef<TokenRow>();
const { data, loading, error, refresh } = useDiagnostic<TokenRow[]>(KafkaAclApi.delegationTokens);
async function reloadTokens() {
  await refresh();
  return data.value;
}
const search = ref('');
const rows = computed(() => {
  const term = search.value.trim().toLowerCase();
  return data.value?.filter(row => [row.tokenId, row.owner, row.requester, ...row.renewers]
    .some(value => value?.toLowerCase().includes(term))) ?? [];
});
const validTime = (ms: number) => Number.isSafeInteger(ms) && ms >= 0 && dayjs(ms).isValid();
const validTarget = (row: TokenRow) => row.tokenId && row.owner
  && [row.issueTimestamp, row.expiryTimestamp, row.maxTimestamp].every(validTime);
const columns = [
  { title: '令牌 ID', dataIndex: 'tokenId', width: 210 },
  { title: '所有者', dataIndex: 'owner' },
  { title: '申请人', dataIndex: 'requester' },
  { title: '续期人', key: 'renewers' },
  { title: '签发时间', dataIndex: 'issueTimestamp', width: 174 },
  { title: '当前到期时间', dataIndex: 'expiryTimestamp', width: 174 },
  { title: '最晚到期时间', dataIndex: 'maxTimestamp', width: 174 },
  ...(actionWidth ? [{ title: '操作', key: 'actions', width: actionWidth, fixed: 'right' as const }] : []),
];
</script>

<style scoped>
.tokens { min-width: 0; }
.toolbar { display: flex; flex-wrap: wrap; gap: 10px; margin: 4px 0 14px; }
.toolbar .ant-input-affix-wrapper { flex: 1 1 220px; max-width: 420px; }
.scope, .muted { color: var(--console-text-secondary); font-size: 13px; }
.scope { margin: 0 0 12px; }
.scope strong { margin-right: 10px; color: var(--console-brand); }
code { display: block; white-space: pre-wrap; overflow-wrap: anywhere; }
time { font-variant-numeric: tabular-nums; white-space: nowrap; }
</style>
