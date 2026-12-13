<template>
  <a-button class="refresh" size="small" :loading="loading" @click="refresh">刷新 Controller 列表</a-button>
  <a-alert v-if="error" type="warning" :message="error" />
  <a-table v-else :loading="loading" :columns="columns" :data-source="data ?? []" row-key="nodeId"
    size="small" :pagination="false" :scroll="{ x: 540 }" :locale="{ emptyText: '未报告已注册的 Controller' }">
    <template #bodyCell="{ column, record }">
      <template v-if="column.key === 'usable'">
        {{ record.error ? '—' : record.apiDetails.filter((api: ApiDetail) => api.status === 'USABLE').length + ' / ' + record.apiDetails.length }}
      </template>
      <template v-if="column.key === 'details'">
        <span v-if="record.error">{{ record.error }}</span>
        <a-button v-else type="link" size="small" @click="selected = record">详情</a-button>
      </template>
    </template>
  </a-table>
  <VersionInfo v-if="selected" node-role="Controller" :node-id="selected.nodeId" :api-details="selected.apiDetails"
    @close="selected = undefined" />
</template>

<script setup lang="ts">
import { shallowRef } from 'vue';
import { DiagnosticsApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import type { ApiDetail } from '../home/broker-api';
import VersionInfo from '../home/VersionInfo.vue';

interface ControllerApis { nodeId: number; address: string; apiDetails: ApiDetail[]; error: string | null }
const { data, loading, error, refresh } = useDiagnostic<ControllerApis[]>(DiagnosticsApi.controllerApiVersions);
const selected = shallowRef<ControllerApis>();
const columns = [
  { title: 'Controller ID', dataIndex: 'nodeId' },
  { title: '监听地址', dataIndex: 'address' },
  { title: '可用 API / 总数', key: 'usable' },
  { title: 'API 明细', key: 'details' },
];
</script>

<style scoped>
.refresh { margin-bottom: 12px; }
</style>
