<template>
  <a-modal
    :open="true"
    width="min(1100px, 92vw)"
    :destroyOnClose="true"
    :footer="null"
    :closable="!deleting"
    :mask-closable="!deleting"
    :keyboard="!deleting"
    @cancel="$emit('closeConsumerDetailDialog')"
  >
    <template #title><div class="group-title">消费组 · {{ group }}</div></template>
    <div>
      <div class="detail-actions">
        <template v-if="canDelete && Object.keys(data).length">
          <span>可跨 Topic、跨页选择分区。仍在订阅的 Topic 无法删除位点。</span>
          <a-button danger v-action:group:consumer-detail:delete
            :disabled="loading || !selected.length" @click="openDeletion">
            删除所选位点（{{ selected.length }}）
          </a-button>
        </template>
        <a-button :loading="loading" :disabled="deleting" @click="getConsumerDetail()">
          <template #icon><ReloadOutlined /></template>
          刷新
        </a-button>
      </div>
      <a-alert v-if="deleteError" type="warning" show-icon :message="deleteError" />
      <div v-if="results.length" class="delete-results" aria-live="polite">
        <strong>本次删除结果 · 成功 {{ results.filter(r => r.success).length }} / {{ results.length }}</strong>
        <ul>
          <li v-for="row in results" :key="row.topic + ':' + row.partition">
            {{ row.topic }} / 分区 {{ row.partition }} · 位点 {{ row.offset }}
            <span :class="{ 'result-error': !row.success }"> · {{ row.success ? '已删除' : row.error }}</span>
          </li>
        </ul>
      </div>
      <a-spin :spinning="loading">
        <a-alert v-if="readError" type="warning" show-icon :message="readError" />
        <a-empty v-else-if="!loading && !Object.keys(data).length" description="未查到已提交位点" />
        <div v-for="(v, k) in data" :key="k as string" class="topic-section">
          <div class="topic-header">
            <div class="topic-header-main">
              <span><strong>Topic: </strong><span class="color-font">{{ k as string }}</span></span>
              <span><strong>积压: </strong><span class="color-font">{{ v.lag }}</span></span>
              <span v-if="canResetTopic"><strong>重置消费位点: </strong></span>
              <a-popconfirm
                :title="
                  '重置topic下列所有分区: ' + k + '的消费位点为最小位点，从头消费？'
                "
                ok-text="确认"
                cancel-text="取消"
                @confirm="resetTopicOffsetToEndpoint(group, k as string, 1)"
              >
                <a-button
                  size="small"
                  type="primary"
                  danger
                  v-action:group:consumer-detail:min
                  >最小位点
                </a-button>
              </a-popconfirm>
              <a-popconfirm
                :title="
                  '重置topic下列所有分区: ' + k + '的消费位点为最新位点，继续消费？'
                "
                ok-text="确认"
                cancel-text="取消"
                @confirm="resetTopicOffsetToEndpoint(group, k as string, 2)"
              >
                <a-button
                  size="small"
                  type="primary"
                  danger
                  v-action:group:consumer-detail:last
                  >最新位点
                </a-button>
              </a-popconfirm>

              <a-button
                size="small"
                type="primary"
                danger
                @click="openResetOffsetByTimeDialog(k as string)"
                v-action:group:consumer-detail:timestamp
                >时间戳
              </a-button>
            </div>
          </div>
          <hr />
          <a-table
            :columns="columns"
            :data-source="v.data"
            :scroll="{ x: 'max-content' }"
            bordered
            row-key="partition"
            :row-selection="canDelete ? rowSelection(k as string) : undefined"
          >
            <template #bodyCell="{ column, text, record }">
              <template v-if="column.key === 'clientId'">
                <span v-if="text">{{ text }}@{{ record.host }}</span>
                <span v-else>—</span>
              </template>
              <template v-else-if="column.key === 'operation'">
                <a-button
                  type="primary"
                  size="small"
                  @click="
                    openResetPartitionOffsetDialog(record.topic, record.partition)
                  "
                  v-action:group:consumer-detail:any
                  >重置位点
                </a-button>
              </template>
            </template>
          </a-table>
          <p v-if="canResetTopic || canResetPartition" class="reset-tip">重置位点前需停止该组所有消费端。</p>
        </div>

        <a-modal v-if="pending.length" :open="true" title="删除已提交位点" width="min(580px, 94vw)" centered
          :mask-closable="false" :closable="!deleting" :keyboard="!deleting"
          :confirm-loading="deleting" :ok-button-props="{ danger: true, disabled: confirmation !== group }"
          :cancel-button-props="{ disabled: deleting }" ok-text="确认删除" cancel-text="取消"
          @ok="deleteOffsets" @cancel="pending = []">
          <div class="delete-confirm">
            <div>{{ cluster?.clusterName }} · {{ type }} 组 <strong>{{ group }}</strong></div>
            <a-alert type="warning" show-icon
              message="仅删除下列分区的已提交位点，保留消息。下次消费将按客户端的 auto.offset.reset 策略定位，可能重复消费、跳过消息或报错。"
              description="请先停止相关消费端。Kafka 执行删除时仍可能清除刚提交的新位点。" />
            <strong>共 {{ pending.length }} 个分区</strong>
            <ul>
              <li v-for="row in pending" :key="row.topic + ':' + row.partition">
                {{ row.topic }} / 分区 {{ row.partition }} · 位点 {{ row.offset }}
              </li>
            </ul>
            <label for="offset-confirmation">请输入完整组 ID <strong>{{ group }}</strong> 确认删除</label>
            <a-input id="offset-confirmation" v-model:value="confirmation" :disabled="deleting" autocomplete="off" />
          </div>
        </a-modal>

        <a-modal
          id="resetPartitionOffsetModal"
          v-model:open="showResetPartitionOffsetDialog"
          :title="'重置' + select.topic + '[' + select.partition + ']消费位点'"
          :destroyOnClose="true"
          @cancel="closeResetPartitionOffsetDialog"
        >
          <template #footer>
            <a-button key="back" @click="closeResetPartitionOffsetDialog">
              取消
            </a-button>
            <a-button key="submit" type="primary" @click="resetPartitionOffset">
              确认
            </a-button>
          </template>

          <a-form
            ref="resetPartitionOffsetFormRef"
            :model="resetPartitionOffsetFormState"
            :label-col="{ span: 8 }"
            :wrapper-col="{ span: 12 }"
          >
            <a-form-item
              label="重置消费位点到"
              name="offset"
              :rules="[{ required: true, message: '输入消费位点!' }]"
            >
              <a-input-number
                v-model:value="resetPartitionOffsetFormState.offset"
                :min="0"
                style="width: 100%"
              />
            </a-form-item>
          </a-form>
        </a-modal>
        <ResetOffsetByTime
          :visible="showResetOffsetByTimeDialog"
          :group="group"
          :topic="select.topic"
          @closeResetOffsetByTimeDialog="closeResetOffsetByTimeDialog"
        ></ResetOffsetByTime>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { defineComponent, reactive, ref } from 'vue';
import { ReloadOutlined } from '@ant-design/icons-vue';
import request from '@/utils/request';
import { KafkaConsumerApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import { getClusterInfo } from '@/utils/local-cache';
import { notification } from 'ant-design-vue';
import ResetOffsetByTime from '@/views/group/ResetOffsetByTime.vue';

type Offset = { topic: string; partition: number; offset: string };
type Result = Offset & { success: boolean; error: string | null };
type Detail = Record<string, { lag: number; data: { topic: string; partition: number; committedOffset: string }[] }>;

export default defineComponent({
  name: 'ConsumerDetail',
  components: { ReloadOutlined, ResetOffsetByTime },
  props: {
    group: { type: String, required: true },
    type: { type: String, required: true },
  },
  emits: ['closeConsumerDetailDialog', 'offsetsChanged'],
  setup() {
    const resetPartitionOffsetFormRef = ref();
    const resetPartitionOffsetFormState = reactive({
      offset: 0,
    });
    return {
      resetPartitionOffsetFormRef,
      resetPartitionOffsetFormState,
    };
  },
  data() {
    return {
      cluster: getClusterInfo(),
      data: {} as Detail,
      readError: '',
      selectedKeys: new Map<string, number[]>(),
      pending: [] as Offset[],
      confirmation: '',
      deleting: false,
      deleteError: '',
      results: [] as Result[],
      loading: false,
      showResetPartitionOffsetDialog: false,
      select: {
        topic: '',
        partition: 0,
      },
      showResetOffsetByTimeDialog: false,
    };
  },
  mounted() {
    this.getConsumerDetail();
  },
  computed: {
    canResetTopic(): boolean {
      return ['min', 'last', 'timestamp'].some(action => isAuthorized('group:consumer-detail:' + action));
    },
    canResetPartition(): boolean {
      return isAuthorized('group:consumer-detail:any');
    },
    columns() {
      return this.canResetPartition ? columns : columns.filter(column => column.key !== 'operation');
    },
    canDelete(): boolean {
      return ['Classic', 'Consumer'].includes(this.type) && isAuthorized('group:consumer-detail:delete');
    },
    selected(): Offset[] {
      return Object.entries(this.data as Detail).flatMap(([topic, detail]) => {
        const keys = new Set(this.selectedKeys.get(topic));
        return detail.data.filter(row => keys.has(row.partition))
          .map(row => ({ topic, partition: row.partition, offset: row.committedOffset }));
      });
    },
  },
  methods: {
    rowSelection(topic: string) {
      return {
        selectedRowKeys: this.selectedKeys.get(topic) ?? [],
        getCheckboxProps: (row: { partition: number }) => ({ 'aria-label': topic + ' 分区 ' + row.partition }),
        onChange: (keys: (string | number)[]) => this.selectedKeys.set(topic, keys.map(Number)),
      };
    },
    openDeletion() {
      this.confirmation = '';
      this.pending = this.selected;
    },
    async deleteOffsets() {
      if (!this.canDelete || this.deleting || this.loading || !this.pending.length || this.confirmation !== this.group) {
        return;
      }
      this.deleting = true;
      this.loading = true;
      this.results = [];
      this.deleteError = '';
      try {
        const res = await request<unknown, { code: number; msg: string; data: Result[] }>({
          ...KafkaConsumerApi.deleteOffsets,
          data: {
            connectionId: String(this.cluster?.id ?? ''), groupId: this.group, type: this.type,
            partitions: this.pending, confirmation: this.confirmation,
          },
        });
        if (res.code === 0) {
          this.results = res.data;
        } else {
          this.deleteError = res.msg;
        }
      } catch {
        this.deleteError = '未收到删除结果，请先核对各分区的实际位点。';
      } finally {
        this.pending = [];
        this.$emit('offsetsChanged');
        await this.getConsumerDetail(true);
        this.deleting = false;
      }
    },
    async getConsumerDetail(keepResults = false) {
      if (!keepResults) {
        this.results = [];
        this.deleteError = '';
      }
      this.selectedKeys.clear();
      this.data = {};
      this.readError = '';
      this.loading = true;
      try {
        if (this.cluster?.id !== getClusterInfo()?.id) {
          this.readError = '当前集群已切换，请重新打开消费详情';
          return;
        }
        const res = await request<unknown, { code: number; msg: string; data: Detail }>({
          ...KafkaConsumerApi.getConsumerDetail, params: { groupId: this.group },
        });
        if (res.code === 0) {
          this.data = res.data;
        } else {
          this.readError = '消费详情读取失败，' + res.msg;
        }
      } catch {
        this.readError = '无法读取消费详情，请刷新重试';
      } finally {
        this.loading = false;
      }
    },
    resetTopicOffsetToEndpoint(groupId: string, topic: string, type: number) {
      this.requestResetOffset({
        groupId: groupId,
        topic: topic,
        level: 1,
        type: type,
      });
    },
    requestResetOffset(data: any, callbackOnSuccess?: () => void) {
      this.loading = true;
      let refreshing = false;
      request({
        url: KafkaConsumerApi.resetOffset.url,
        method: KafkaConsumerApi.resetOffset.method,
        data: data,
      })
        .then((res: any) => {
          if (res.code != 0) {
            notification.error({
              message: 'error',
              description: res.msg,
            });
          } else {
            this.$message.success(res.msg);
            if (callbackOnSuccess) {
              callbackOnSuccess();
            }
            refreshing = true;
            this.getConsumerDetail();
          }
        })
        .catch(() => {
          // The request interceptor reports HTTP and network errors.
        })
        .finally(() => {
          if (!refreshing) {
            this.loading = false;
          }
        });
    },
    openResetPartitionOffsetDialog(topic: string, partition: number) {
      this.resetPartitionOffsetFormState.offset = 0;
      this.showResetPartitionOffsetDialog = true;
      this.select.topic = topic;
      this.select.partition = partition;
    },
    closeResetPartitionOffsetDialog() {
      this.resetPartitionOffsetFormState.offset = 0;
      this.showResetPartitionOffsetDialog = false;
    },
    async resetPartitionOffset() {
      try {
        await this.resetPartitionOffsetFormRef.validate();
      } catch {
        return;
      }
      const values = { ...this.resetPartitionOffsetFormState };
      const data = Object.assign({}, values);
      Object.assign(data, this.select);
      (data as any).groupId = this.group;
      (data as any).level = 2;
      (data as any).type = 4;
      this.requestResetOffset(data, this.closeResetPartitionOffsetDialog);
    },
    openResetOffsetByTimeDialog(topic: string) {
      this.select.topic = topic;
      this.showResetOffsetByTimeDialog = true;
    },
    closeResetOffsetByTimeDialog(params: any) {
      this.showResetOffsetByTimeDialog = false;
      if (params.refresh) {
        this.getConsumerDetail();
      }
    },
  },
});

const columns = [
  {
    title: '分区',
    dataIndex: 'partition',
    key: 'partition',
    width: 80,
  },
  {
    title: '客户端',
    dataIndex: 'clientId',
    key: 'clientId',
    width: 320,
  },
  {
    title: '日志位点',
    dataIndex: 'logEndOffset',
    key: 'logEndOffset',
    width: 120,
  },
  {
    title: '消费位点',
    dataIndex: 'committedOffset',
    key: 'committedOffset',
    width: 120,
  },
  {
    title: '积压',
    dataIndex: 'lag',
    key: 'lag',
    width: 100,
  },
  {
    title: '操作',
    key: 'operation',
    width: 120,
  },
];
</script>

<style scoped>
.color-font {
  color: var(--console-brand);
}
.group-title, .topic-header-main, .delete-confirm, .delete-results {
  overflow-wrap: anywhere;
}
.group-title { padding-right: 28px; }
.detail-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-bottom: 16px;
}
.detail-actions span { margin-right: auto; }
.delete-confirm { display: grid; gap: 12px; }
.delete-results { margin-bottom: 16px; }
.delete-confirm ul, .delete-results ul {
  margin: 0;
  padding-left: 20px;
  max-height: 24vh;
  overflow: auto;
}
.result-error { color: var(--console-danger-soft); }
.topic-section {
  margin-bottom: 16px;
}
.topic-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.topic-header-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}
.reset-tip {
  margin-top: 8px;
  color: var(--console-danger-bright);
}
</style>
