<template>
  <a-modal :open="true" :title="titles[mode]" :width="mode === 'list' ? 'min(980px, 96vw)' : 'min(640px, 96vw)'"
    centered :footer="null" :mask-closable="mode === 'list'" :closable="!saving" :keyboard="!saving"
    @cancel="cancel">
    <section class="subscriptions" :class="{ editing: mode !== 'list' }">
      <p v-if="data" class="cluster">当前集群 <strong>{{ data.clusterName }}</strong></p>
      <template v-if="mode === 'list'">
        <div class="toolbar">
          <a-input v-model:value="search" allow-clear placeholder="搜索订阅名称、匹配条件或指标" aria-label="搜索订阅">
            <template #prefix><SearchOutlined /></template>
          </a-input>
          <a-button :loading="loading" @click="refresh">
            <template #icon><ReloadOutlined /></template>刷新
          </a-button>
          <a-button v-action:cluster:client-metrics:edit type="primary" :disabled="!data" @click="open('new')">
            新增订阅
          </a-button>
        </div>
        <a-alert v-if="error" :message="error" type="warning" show-icon />
        <template v-else>
          <a-table :columns="columns" :data-source="rows" row-key="name" size="small" :loading="loading"
            table-layout="fixed" :scroll="{ x: 750 }" :pagination="{ hideOnSinglePage: true }"
            :locale="{ emptyText: data?.items.length ? '没有匹配的订阅' : '暂无客户端遥测订阅' }">
            <template #bodyCell="{ column, record }">
              <template v-if="column.key === 'name'">
                <code>{{ record.name }}</code>
                <div v-if="record.error" class="error">{{ record.error }}</div>
              </template>
              <template v-else-if="record.error">—</template>
              <code v-else-if="column.key === 'match'">{{ record.overrides.match || '全部客户端' }}</code>
              <code v-else-if="column.key === 'metrics'">{{ record.overrides.metrics || '未订阅指标' }}</code>
              <template v-else-if="column.key === 'interval'">
                {{ record.overrides['interval.ms'] ?? '300000（默认）' }}
              </template>
              <template v-else-if="column.key === 'actions'">
                <a-button v-action:cluster:client-metrics:edit type="link" size="small"
                  @click="open('edit', record)">编辑</a-button>
                <a-button v-action:cluster:client-metrics:delete type="link" size="small" danger
                  @click="open('delete', record)">删除</a-button>
              </template>
            </template>
          </a-table>
          <p class="hint">* 表示全部指标。实际采集还需客户端启用指标推送、Broker 配置遥测接收器。</p>
        </template>
      </template>
      <template v-else>
        <template v-if="mode === 'delete'">
          <a-alert type="warning" show-icon message="删除后将移除此订阅的全部配置，其他订阅仍然生效。" />
          <dl>
            <dt>订阅名称</dt><dd><code>{{ form.name }}</code></dd>
            <dt>匹配条件</dt><dd><code>{{ form.match || '全部客户端' }}</code></dd>
            <dt>指标前缀</dt><dd><code>{{ form.metrics || '未订阅指标' }}</code></dd>
            <dt>上报间隔</dt><dd>{{ form.intervalMs || '300000' }} ms</dd>
          </dl>
          <label for="subscription-confirm">输入完整订阅名称以确认删除</label>
          <a-input id="subscription-confirm" v-model:value="confirmation" :disabled="saving" />
        </template>
        <template v-else>
          <div class="settings">
            <div>
              <label for="subscription-name">订阅名称</label>
              <a-input id="subscription-name" v-model:value="form.name" :disabled="mode === 'edit' || saving"
                placeholder="例如 orders-producers" />
            </div>
            <div>
              <label for="subscription-interval">上报间隔（毫秒）</label>
              <a-input id="subscription-interval" v-model:value="form.intervalMs" :disabled="saving"
                inputmode="numeric" placeholder="100 至 3600000，默认 300000" />
            </div>
          </div>
          <p class="hint">间隔留空恢复默认。Kafka 4.4.0 合并匹配的指标，取默认间隔与各订阅间隔中的最小值。</p>
          <label for="subscription-match">匹配条件</label>
          <a-textarea id="subscription-match" v-model:value="form.match" :disabled="saving" :auto-size="{ minRows: 2 }"
            placeholder="client_id=orders-.*,client_software_name=apache-kafka-java" />
          <p class="hint">点击字段添加条件，用逗号分隔。客户端须同时满足所有正则表达式。</p>
          <div class="selectors">
            <a-button v-for="key in selectors" :key="key" size="small" :disabled="saving" @click="addSelector(key)">
              {{ key }}
            </a-button>
          </div>
          <label for="subscription-metrics">指标前缀</label>
          <a-input id="subscription-metrics" v-model:value="form.metrics" :disabled="saving"
            placeholder="org.apache.kafka.producer.,org.apache.kafka.consumer." />
          <p class="hint">多个前缀用逗号分隔。填 * 订阅全部指标，留空则不订阅指标。</p>
        </template>
      </template>
    </section>
    <template v-if="mode !== 'list'">
      <a-alert v-if="mode !== 'delete' && !form.match.trim()" type="warning" show-icon
        message="匹配条件留空将匹配集群中的全部客户端。" />
      <a-alert v-if="failure" type="error" :message="failure" show-icon />
      <footer>
        <a-button :disabled="saving" @click="cancel">取消</a-button>
        <a-button v-if="mode === 'delete'" danger type="primary" :loading="saving"
          :disabled="confirmation !== form.name" @click="submit">确认删除</a-button>
        <a-button v-else type="primary" :loading="saving" :disabled="!form.name.trim()" @click="submit">保存订阅</a-button>
      </footer>
    </template>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { message } from 'ant-design-vue';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons-vue';
import { KafkaConfigApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import request from '@/utils/request';
import { useDiagnostic } from '@/utils/use-diagnostic';

interface Subscription {
  name: string;
  overrides: Record<string, string>;
  error: string | null;
}
interface Subscriptions {
  clusterName: string;
  connectionId: string;
  items: Subscription[];
}

const emit = defineEmits<{ close: [] }>();
const titles = { list: '客户端遥测订阅', new: '新增遥测订阅', edit: '编辑遥测订阅', delete: '删除遥测订阅' };
const mode = ref<keyof typeof titles>('list');
const { data, loading, error, refresh } = useDiagnostic<Subscriptions>(KafkaConfigApi.clientMetrics);
const search = ref('');
const rows = computed(() => {
  const term = search.value.trim().toLowerCase();
  return data.value?.items.filter(row => [row.name, row.overrides.match, row.overrides.metrics]
    .some(value => value?.toLowerCase().includes(term))) ?? [];
});
const columns = [
  { title: '订阅名称', key: 'name', width: 148 },
  { title: '匹配条件', key: 'match' },
  { title: '指标前缀', key: 'metrics' },
  { title: '上报间隔 (ms)', key: 'interval', width: 134 },
];
if (isAuthorized('cluster:client-metrics:edit') || isAuthorized('cluster:client-metrics:delete')) {
  columns.push({ title: '操作', key: 'actions', width: 112 });
}

const selectors = ['client_id', 'client_instance_id', 'client_software_name', 'client_software_version',
  'client_source_address', 'client_source_port'];
const form = ref({ name: '', match: '', metrics: '', intervalMs: '' });
const previous = ref<Record<string, string>>({});
const saving = ref(false);
const confirmation = ref('');
const failure = ref('');

function open(action: 'new' | 'edit' | 'delete', row?: Subscription) {
  mode.value = action;
  previous.value = row?.overrides ?? {};
  form.value = {
    name: row?.name ?? '',
    match: previous.value.match ?? '',
    metrics: previous.value.metrics ?? '',
    intervalMs: previous.value['interval.ms'] ?? '',
  };
  confirmation.value = '';
  failure.value = '';
}

function addSelector(key: string) {
  const current = form.value.match.trim();
  form.value.match = current + (current && !current.endsWith(',') ? ',' : '') + key + '=';
}

function cancel() {
  if (saving.value) {
    return;
  }
  if (mode.value === 'list') {
    emit('close');
  } else {
    mode.value = 'list';
  }
}

async function submit() {
  if (!data.value || saving.value) {
    return;
  }
  const deleting = mode.value === 'delete';
  const api = deleting ? KafkaConfigApi.deleteClientMetrics : KafkaConfigApi.saveClientMetrics;
  const target = { connectionId: data.value.connectionId, name: form.value.name, previous: previous.value };
  saving.value = true;
  failure.value = '';
  try {
    const result = await request<unknown, { code: number; msg: string }>({
      ...api,
      data: deleting ? { ...target, confirmation: confirmation.value } : { ...target, ...form.value },
    });
    if (result.code !== 0) {
      failure.value = result.msg;
      return;
    }
    message.success(deleting ? '已删除订阅' : '已保存订阅');
    mode.value = 'list';
    search.value = '';
    await refresh();
  } catch {
    failure.value = '请求失败，请返回列表刷新并核对实际订阅';
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.subscriptions { max-height: 74vh; overflow-y: auto; padding: 0 2px; }
.editing { max-height: max(160px, calc(100vh - 280px)); }
.settings { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(230px, 100%), 1fr)); gap: 0 16px; }
.cluster, .hint { margin: 8px 0; color: var(--console-text-secondary); font-size: 13px; overflow-wrap: anywhere; }
.cluster strong { color: var(--console-text-primary); margin-left: 6px; }
.toolbar, .selectors, footer { display: flex; flex-wrap: wrap; gap: 8px; }
.toolbar { margin-bottom: 14px; }
.toolbar .ant-input-affix-wrapper { flex: 1 1 220px; }
.selectors .ant-btn { font-family: monospace; font-size: 12px; }
code { white-space: pre-wrap; overflow-wrap: anywhere; }
.error { color: var(--console-danger-soft); }
label { display: block; margin: 14px 0 6px; font-weight: 500; }
dl { display: grid; grid-template-columns: auto 1fr; gap: 8px 16px; margin: 16px 0; }
dt { color: var(--console-text-secondary); }
dd { margin: 0; min-width: 0; }
.ant-alert { margin-top: 12px; }
footer { justify-content: flex-end; margin-top: 18px; }
</style>
