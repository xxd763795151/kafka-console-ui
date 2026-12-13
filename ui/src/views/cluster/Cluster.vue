<template>
  <main class="cluster-page">
    <section class="cluster-panel" aria-labelledby="broker-nodes-heading">
      <header class="panel-heading">
        <h2 id="broker-nodes-heading"><DatabaseOutlined aria-hidden="true" />Broker 节点</h2>
        <div class="cluster-actions">
          <span v-if="clusterId" class="cluster-id">集群 ID <code>{{ clusterId }}</code></span>
          <a-button size="small" @click="showClientMetrics = true" v-action:cluster:client-metrics>客户端遥测订阅</a-button>
          <a-button size="small" @click="showTransactions = true" v-action:cluster:transactions>事务查询</a-button>
        </div>
      </header>
      <a-table :loading="loading" :columns="columns" :data-source="data" row-key="id"
        size="middle" :pagination="{ hideOnSinglePage: true }" :scroll="{ x: 650 }">
        <template #bodyCell="{ column, text, record }">
          <code v-if="column.key === 'addr'">{{ record.host }}:{{ record.port }}</code>
          <span v-else-if="column.key === 'controller'" :class="text ? 'controller-yes' : 'controller-no'">
            {{ text ? '是' : '否' }}
          </span>
          <div v-else-if="column.key === 'operation' && !record.internal" class="broker-actions">
            <a-button size="small" @click="storageBrokerId = record.id" v-action:cluster:log-dirs>
              磁盘与副本
            </a-button>
            <a-button size="small" @click="openBrokerConfigDialog(record, false)" v-action:cluster:property-config>
              属性配置
            </a-button>
            <a-button size="small" @click="openBrokerConfigDialog(record, true)" v-action:cluster:log-config>
              日志配置
            </a-button>
          </div>
        </template>
      </a-table>
    </section>
    <ClusterDiagnostics />
    <ClientMetrics v-if="showClientMetrics" @close="showClientMetrics = false" />
    <Transactions v-if="showTransactions" @close="showTransactions = false" />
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
import BrokerConfig from "@/views/cluster/BrokerConfig.vue";
import BrokerLogDirs from "./BrokerLogDirs.vue";
import ClusterDiagnostics from "./ClusterDiagnostics.vue";
import ClientMetrics from "./ClientMetrics.vue";
import Transactions from "./Transactions.vue";
import notification from "ant-design-vue/lib/notification";

interface NodeRecord {
  id: number;
  host: string;
  port: number;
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
  components: { BrokerConfig, BrokerLogDirs, ClusterDiagnostics, ClientMetrics, DatabaseOutlined, Transactions },
  data() {
    return {
      data: [] as NodeRecord[],
      columns,
      loading: false,
      clusterId: "",
      showClientMetrics: false,
      showTransactions: false,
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
      }).then((res: any) => {
        this.loading = false;
        if (res.code == 0) {
          this.data = res.data.nodes;
          this.clusterId = res.data.clusterId;
        } else {
          notification.error({
            message: "error",
            description: res.msg,
          });
        }
      });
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
  border: 1px solid #dce3e7;
  border-radius: 10px;
  background: #fff;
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
  color: #182a38;
  font-size: 17px;
  font-weight: 600;
}
.cluster-page .panel-heading h2 .anticon {
  color: #0f766e;
}
</style>

<style scoped>
.cluster-id {
  display: flex;
  align-items: baseline;
  gap: 8px;
  color: #526373;
  font-size: 13px;
}
.cluster-id code {
  overflow-wrap: anywhere;
  padding: 2px 7px;
  border-radius: 4px;
  background: #f1f4f5;
  color: #263947;
}
.controller-yes {
  color: #0f766e;
  font-weight: 600;
}
.controller-no {
  color: #63717c;
}
.broker-actions, .cluster-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}
</style>
