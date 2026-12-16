<template>
  <dl>
    <dt>目标集群</dt><dd>{{ clusterName }}（ID {{ connectionId }}）</dd>
    <dt>令牌 ID</dt><dd><code>{{ token.tokenId }}</code></dd>
    <dt>所有者</dt><dd>{{ token.owner }}</dd>
    <dt>续期人</dt><dd>{{ token.renewers.join('、') || '无' }}</dd>
    <dt>{{ changed ? '原到期时间' : '当前到期时间' }}</dt><dd>{{ formatTokenTime(token.expiryTimestamp) }}</dd>
    <dt>最晚到期时间</dt><dd>{{ formatTokenTime(token.maxTimestamp) }}</dd>
    <slot />
  </dl>
</template>

<script setup lang="ts">
import { formatTokenTime, type TokenRow } from './delegationToken';

defineProps<{ connectionId: string; clusterName?: string; token: TokenRow; changed: boolean }>();
</script>

<style scoped>
dl { display: grid; grid-template-columns: 100px 1fr; gap: 8px 12px; margin: 16px 0; }
dt, :slotted(dt) { color: var(--console-text-secondary); }
dd, :slotted(dd) { margin: 0; overflow-wrap: anywhere; white-space: pre-wrap; font-variant-numeric: tabular-nums; }
code { user-select: all; }
</style>
