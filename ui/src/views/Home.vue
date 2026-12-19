<template>
  <div class="home">
    <section class="panel" aria-labelledby="broker-heading">
      <h2 id="broker-heading">Broker API 兼容性</h2>
      <a-alert v-if="brokerError" type="warning" :message="brokerError" />
      <a-table
        v-else
        :columns="columns"
        :data-source="brokerRows"
        :loading="brokersLoading"
        :pagination="{ hideOnSinglePage: true }"
        :scroll="{ x: 650 }"
        size="middle"
        row-key="brokerId"
      >
        <template #headerCell="{ column }">
          <template v-if="column.dataIndex === 'brokerVersion'">
            推测版本
            <a-tooltip :trigger="['hover', 'focus', 'click']" title="根据 Broker 支持的 API 推测版本范围，结果可能随运行模式而异。">
              <button type="button" class="version-help" aria-label="推测版本说明">
                <InfoCircleOutlined />
              </button>
            </a-tooltip>
          </template>
        </template>
        <template #bodyCell="{ column, text, record }">
          <code v-if="column.dataIndex === 'host'" class="address">{{ text }}</code>
          <a-button
            v-else-if="column.key === 'operation'"
            type="link"
            size="small"
            class="details-link"
            @click="selectedBroker = record"
          >详情</a-button>
        </template>
      </a-table>
    </section>

    <section class="panel" aria-labelledby="config-heading">
      <h2 id="config-heading">控制台默认配置</h2>
      <a-alert v-if="configError" type="warning" :message="configError" />
      <a-spin v-else :spinning="configLoading">
        <dl v-if="configRows.length" class="settings">
          <div v-for="{ key, label, value } in configRows" :key="key" class="setting">
            <dt :title="key">{{ label }}</dt>
            <dd>
              <span v-if="key === 'cacheConsumerConnection'" class="flag">
                {{ value ? '配置已忽略（按次独占）' : '按次独占' }}
              </span>
              <span v-else-if="typeof value === 'boolean'" class="flag" :class="{ enabled: value }">
                {{ value ? '已开启' : '已关闭' }}
              </span>
              <span v-else-if="value == null || value === ''" class="muted">未配置</span>
              <template v-else-if="typeof value === 'object'">
                <details v-if="Object.keys(value).length">
                  <summary>查看 {{ Object.keys(value).length }} 项</summary>
                  <pre>{{ JSON.stringify(value, null, 2) }}</pre>
                </details>
                <span v-else class="muted">无</span>
              </template>
              <code v-else>{{ value }}</code>
            </dd>
          </div>
        </dl>
        <p v-else-if="!configLoading" class="muted">暂无默认配置</p>
      </a-spin>
    </section>

    <VersionInfo
      v-if="selectedBroker"
      node-role="Broker"
      :node-id="selectedBroker.brokerId"
      :api-details="selectedBroker.apiDetails"
      :version-info="selectedBroker.versionInfo"
      @close="selectedBroker = undefined"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { InfoCircleOutlined } from '@ant-design/icons-vue';
import { KafkaClusterApi, KafkaConfigApi } from '@/utils/api';
import { useDiagnostic } from '@/utils/use-diagnostic';
import VersionInfo from '@/views/home/VersionInfo.vue';
import type { BrokerApiVersion } from './home/broker-api';

const { data: brokers, loading: brokersLoading, error: brokerError } =
  useDiagnostic<BrokerApiVersion[]>(KafkaClusterApi.getBrokerApiVersionInfo);
const selectedBroker = ref<BrokerApiVersion>();
const hasDetails = computed(() => brokers.value?.some(broker => broker.apiDetails != null));
const brokerRows = computed(() => (brokers.value ?? []).map(broker => {
  if (!broker.apiDetails) {
    return broker;
  }
  const usable = broker.apiDetails.filter(api => api.status === 'USABLE').length;
  return { ...broker, usable, unavailable: broker.apiDetails.length - usable };
}));
const columns = computed(() => [
  { title: 'Broker ID', dataIndex: 'brokerId' },
  { title: '地址', dataIndex: 'host' },
  { title: '推测版本', dataIndex: 'brokerVersion' },
  { title: hasDetails.value ? '可用 API' : '支持 API', dataIndex: hasDetails.value ? 'usable' : 'supportNums' },
  { title: hasDetails.value ? '不可用 API' : '不支持 API', dataIndex: hasDetails.value ? 'unavailable' : 'unSupportNums' },
  { title: '操作', key: 'operation' },
]);

const { data: config, loading: configLoading, error: configError } =
  useDiagnostic<Record<string, unknown>>(KafkaConfigApi.getConfig);

const configLabels = new Map([
  ['cacheAdminConnection', 'Admin 连接缓存'],
  ['cacheProducerConnection', 'Producer 连接缓存'],
  ['cacheConsumerConnection', 'Consumer 连接缓存'],
  ['bootstrapServer', '默认接入地址'],
  ['zookeeperAddr', 'ZooKeeper 地址'],
  ['properties', '客户端属性'],
]);

const configRows = computed(() => {
  const values = new Map(Object.entries(config.value ?? {}));
  const keys = new Set([...configLabels.keys(), ...Array.from(values.keys()).sort()]);
  return Array.from(keys)
    .filter(key => values.has(key))
    .map(key => ({ key, label: configLabels.get(key) ?? key, value: values.get(key) }));
});
</script>

<style scoped>
.home {
  display: grid;
  grid-template-columns: minmax(0, 2fr) minmax(300px, 1fr);
  align-items: start;
  gap: 20px;
}

.panel {
  min-width: 0;
  padding: 18px 20px;
  border: 1px solid var(--console-border);
  border-radius: 10px;
  background: var(--console-bg-surface);
}

.panel h2 {
  margin: 0 0 16px;
  color: var(--console-text-primary);
  font-size: 17px;
  font-weight: 600;
}

.settings,
.setting dd {
  margin: 0;
}

.setting {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(0, 1fr);
  align-items: baseline;
  gap: 4px 12px;
  padding: 9px 0;
  overflow-wrap: anywhere;
}

.setting + .setting {
  border-top: 1px solid var(--console-border-divider);
}

.setting dd {
  text-align: right;
}

.setting:has(details[open]) dd {
  grid-column: 1 / -1;
}

.setting summary,
.details-link {
  color: var(--console-brand);
  cursor: pointer;
}

.setting pre {
  max-height: 16rem;
  overflow: auto;
  margin: 6px 0 0;
  padding: 10px;
  border-radius: 6px;
  background: var(--console-bg-code);
  white-space: pre-wrap;
  text-align: left;
}

.address,
.setting code,
.setting pre {
  font-family: ui-monospace, Consolas, monospace;
  overflow-wrap: anywhere;
}

.flag {
  display: inline-block;
  padding: 1px 8px;
  border-radius: 5px;
  background: var(--console-bg-subtle);
  color: var(--console-text-secondary);
  font-size: 13px;
}

.flag.enabled {
  background: var(--console-brand-bg);
  color: var(--console-brand);
}

.muted,
.version-help {
  color: var(--console-text-muted);
}

.version-help {
  padding: 0 2px;
  background: none;
  border: 0;
  cursor: help;
}

@media (max-width: 1100px) {
  .home {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 600px) {
  .home {
    gap: 12px;
  }

  .panel {
    padding: 14px;
  }
}
</style>
