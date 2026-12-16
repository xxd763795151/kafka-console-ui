<template>
  <main class="cluster-page">
    <section class="cluster-panel" aria-labelledby="broker-nodes-heading">
      <header class="panel-heading">
        <h2 id="broker-nodes-heading"><DatabaseOutlined aria-hidden="true" />Broker 节点</h2>
        <div class="cluster-actions">
          <span v-if="clusterId" class="cluster-id">集群 ID <code>{{ clusterId }}</code></span>
          <a-button size="small" @click="showClientMetrics = true" v-action:cluster:client-metrics>客户端遥测订阅</a-button>
          <a-button size="small" @click="showTransactions = true" v-action:cluster:transactions>事务查询</a-button>
          <a-button size="small" @click="openUnregisterDialog(null)" v-action:cluster:broker:unregister>注销退役 Broker</a-button>
          <a-button size="small" aria-label="刷新 Broker 节点" :loading="loading" @click="getClusterInfo">刷新</a-button>
        </div>
      </header>
      <a-table :loading="loading" :columns="columns" :data-source="data" row-key="id"
        size="middle" :pagination="{ hideOnSinglePage: true }" :scroll="{ x: 760 }">
        <template #bodyCell="{ column, text, record }">
          <code v-if="column.key === 'addr'">{{ record.host }}:{{ record.port }}</code>
          <a-tag v-else-if="column.key === 'status'" :color="record.fenced ? 'orange' : 'green'">
            {{ record.fenced ? '已隔离' : '在线' }}
          </a-tag>
          <span v-else-if="column.key === 'controller'" :class="text ? 'controller-yes' : 'controller-no'">
            {{ text ? '是' : '否' }}
          </span>
          <div v-else-if="column.key === 'operation' && !record.internal" class="broker-actions">
            <a-button size="small" :disabled="record.fenced"
              :title="record.fenced ? '已隔离的离线 Broker 无法查询磁盘与副本' : undefined"
              @click="storageBrokerId = record.id" v-action:cluster:log-dirs>
              磁盘与副本
            </a-button>
            <a-button size="small" @click="openBrokerConfigDialog(record, false)" v-action:cluster:property-config>
              属性配置
            </a-button>
            <a-button size="small" :disabled="record.fenced"
              :title="record.fenced ? '已隔离的离线 Broker 无法查询日志配置' : undefined"
              @click="openBrokerConfigDialog(record, true)" v-action:cluster:log-config>
              日志配置
            </a-button>
            <a-button v-if="record.fenced" size="small" danger
              @click="openUnregisterDialog(record.id)" v-action:cluster:broker:unregister>
              注销
            </a-button>
          </div>
        </template>
      </a-table>
    </section>
    <ClusterDiagnostics />
    <ClientMetrics v-if="showClientMetrics" @close="showClientMetrics = false" />
    <Transactions v-if="showTransactions" @close="showTransactions = false" />
    <UnregisterBroker v-if="showUnregisterDialog" :initial-broker-id="unregisterBrokerId"
      :brokers="data" :fenced-brokers-supported="fencedBrokersSupported"
      :connection-id="connectionId" :cluster-name="clusterName"
      @close="closeUnregisterDialog" @readback="applyBrokerReadback" />
    <BrokerLogDirs v-if="storageBrokerId != null" :key="storageBrokerId"
      :broker-id="storageBrokerId" @close="storageBrokerId = null" />
    <BrokerConfig
      :open="showBrokerConfigDialog"
      :id="select.idString"
      :is-logger-config="isLoggerConfig"
      @closeBrokerConfigDialog="closeBrokerConfigDialog"
    />
  </main>
</template>

<script lang="ts">
import { defineComponent } from "vue";
import { DatabaseOutlined } from "@ant-design/icons-vue";
import request from "@/utils/request";
import { KafkaClusterApi } from "@/utils/api";
import { getClusterInfo as getSelectedCluster } from "@/utils/local-cache";
import BrokerConfig from "@/views/cluster/BrokerConfig.vue";
import BrokerLogDirs from "./BrokerLogDirs.vue";
import ClusterDiagnostics from "./ClusterDiagnostics.vue";
import ClientMetrics from "./ClientMetrics.vue";
import Transactions from "./Transactions.vue";
import UnregisterBroker from "./UnregisterBroker.vue";
import type { BrokerSnapshot } from "./brokers";
import notification from "ant-design-vue/lib/notification";

interface NodeRecord {
  id: number;
  host: string;
  port: number;
  rack?: string | null;
  fenced: boolean;
  controller: boolean;
  internal: boolean;
  idString: string;
}

const columns = [
  {
    title: "Broker ID",
    dataIndex: "id",
    key: "id",
  },
  {
    title: "地址",
    key: "addr",
  },
  {
    title: "状态",
    key: "status",
    dataIndex: "fenced",
  },
  {
    title: "控制器",
    key: "controller",
    dataIndex: "controller",
  },
  {
    title: "操作",
    key: "operation",
  },
];

export default defineComponent({
  name: "Cluster",
  components: { BrokerConfig, BrokerLogDirs, ClusterDiagnostics, ClientMetrics, DatabaseOutlined, Transactions, UnregisterBroker },
  data() {
    const selected = getSelectedCluster();
    return {
      data: [] as NodeRecord[],
      columns,
      loading: false,
      clusterId: "",
      fencedBrokersSupported: true,
      connectionId: String(selected?.id ?? ""),
      clusterName: selected?.clusterName ?? "",
      showClientMetrics: false,
      showTransactions: false,
      showUnregisterDialog: false,
      unregisterBrokerId: null as number | null,
      storageBrokerId: null as number | null,
      showBrokerConfigDialog: false,
      select: {} as NodeRecord,
      isLoggerConfig: false,
    };
  },
  methods: {
    getClusterInfo() {
      this.loading = true;
      request({
        url: KafkaClusterApi.getClusterInfo.url,
        method: KafkaClusterApi.getClusterInfo.method,
        params: { includeFenced: true },
      }).then((res: any) => {
        this.loading = false;
        if (res.code == 0) {
          this.data = (res.data.nodes || []).map((n: any) => ({
            ...n,
            fenced: Boolean(n.fenced),
          }));
          this.clusterId = res.data.clusterId;
          this.fencedBrokersSupported = Boolean(res.data.fencedBrokersSupported);
        } else {
          notification.error({
            message: "error",
            description: res.msg,
          });
        }
      }).catch(() => {
        this.loading = false;
      });
    },
    openUnregisterDialog(brokerId: number | null) {
      const selected = getSelectedCluster();
      this.connectionId = String(selected?.id ?? "");
      this.clusterName = selected?.clusterName ?? "";
      this.unregisterBrokerId = brokerId;
      this.showUnregisterDialog = true;
    },
    closeUnregisterDialog() {
      this.showUnregisterDialog = false;
      this.unregisterBrokerId = null;
    },
    applyBrokerReadback(snapshot: BrokerSnapshot) {
      this.clusterId = snapshot.clusterId;
      this.fencedBrokersSupported = snapshot.fencedBrokersSupported;
      this.data = snapshot.brokers.map((b) => ({
        id: b.id,
        idString: String(b.id),
        host: b.host,
        port: b.port,
        rack: b.rack ?? null,
        fenced: Boolean(b.fenced),
        controller: Boolean(b.controller),
        internal: false,
      }));
    },
    openBrokerConfigDialog(record: NodeRecord, isLoggerConfig: boolean) {
      this.select = record;
      this.showBrokerConfigDialog = true;
      this.isLoggerConfig = isLoggerConfig;
    },
    closeBrokerConfigDialog() {
      this.showBrokerConfigDialog = false;
    },
  },
  created() {
    this.getClusterInfo();
  },
});
</script>

<style>
main.cluster-page {
  --panel-gap: clamp(12px, 1.4vw, 20px);
  --panel-padding: clamp(14px, 1.6vw, 22px);
  display: grid;
  gap: var(--panel-gap);
  max-width: 1560px;
  height: auto;
  margin-inline: auto;
  padding: 4px clamp(12px, 2vw, 32px) clamp(28px, 4vw, 56px);
}
.cluster-page .cluster-panel {
  min-width: 0;
  padding: var(--panel-padding);
  border: 1px solid var(--console-border);
  border-radius: 10px;
  background: var(--console-bg-surface);
}
.cluster-page .panel-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 16px;
  margin-bottom: 14px;
}
.cluster-page .panel-heading h2 {
  display: flex;
  align-items: center;
  gap: 9px;
  margin: 0;
  color: var(--console-text-primary);
  font-size: 17px;
  font-weight: 600;
}
.cluster-page .panel-heading h2 .anticon {
  color: var(--console-brand);
}
</style>

<style scoped>
.cluster-id {
  display: flex;
  align-items: baseline;
  gap: 8px;
  color: var(--console-text-secondary);
  font-size: 13px;
}
.cluster-id code {
  overflow-wrap: anywhere;
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--console-bg-subtle);
  color: var(--console-text-strong);
}
.controller-yes {
  color: var(--console-brand);
  font-weight: 600;
}
.controller-no {
  color: var(--console-text-faint);
}
.broker-actions, .cluster-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}
</style>
