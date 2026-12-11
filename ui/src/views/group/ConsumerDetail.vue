<template>
  <a-modal
    :title="'消费组: ' + group"
    v-model:open="show"
    width="min(1100px, 92vw)"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="true"
    @cancel="handleCancel"
  >
    <div>
      <a-spin :spinning="loading">
        <div v-if="!loading && Object.keys(data).length === 0" class="empty-detail">
          <a-empty description="该消费组暂无已订阅 Topic 或消费位点信息" />
          <a-button type="primary" size="small" @click="getConsumerDetail">
            <template #icon><ReloadOutlined /></template>
            刷新
          </a-button>
        </div>
        <div v-for="(v, k) in data" :key="k as string" class="topic-section">
          <div class="topic-header">
            <div class="topic-header-main">
              <span><strong>Topic: </strong><span class="color-font">{{ k as string }}</span></span>
              <span><strong>积压: </strong><span class="color-font">{{ v.lag }}</span></span>
              <span><strong>重置消费位点: </strong></span>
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
            <a-button
              type="primary"
              size="small"
              @click="getConsumerDetail"
            >
              <template #icon><ReloadOutlined /></template>
              刷新
            </a-button>
          </div>
          <hr />
          <a-table
            :columns="columns"
            :data-source="v.data"
            :scroll="{ x: 'max-content' }"
            bordered
            :rowKey="(record: any) => record.topic + record.partition"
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
          <p class="reset-tip">
            <strong>注意：重置位点时，要求当前没有正在运行的消费端，否则重置的时候会报错，返回失败信息</strong>
          </p>
        </div>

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
import { notification } from 'ant-design-vue';
import ResetOffsetByTime from '@/views/group/ResetOffsetByTime.vue';

export default defineComponent({
  name: 'ConsumerDetail',
  components: { ReloadOutlined, ResetOffsetByTime },
  props: {
    group: {
      type: String,
      default: '',
    },
    visible: {
      type: Boolean,
      default: false,
    },
  },
  emits: ['closeConsumerDetailDialog', 'update:visible'],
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
      columns,
      show: this.visible,
      data: {} as Record<string, any>,
      loading: false,
      showResetPartitionOffsetDialog: false,
      select: {
        topic: '',
        partition: 0,
      },
      showResetOffsetByTimeDialog: false,
    };
  },
  watch: {
    visible(v: boolean) {
      this.show = v;
      if (this.show) {
        this.getConsumerDetail();
      }
    },
  },
  methods: {
    getConsumerDetail() {
      this.loading = true;
      request({
        url: KafkaConsumerApi.getConsumerDetail.url + '?groupId=' + this.group,
        method: KafkaConsumerApi.getConsumerDetail.method,
      })
        .then((res: any) => {
          if (res.code != 0) {
            notification.error({
              message: 'error',
              description: res.msg,
            });
          } else {
            this.data = res.data;
          }
        })
        .catch(() => {
          // The request interceptor reports HTTP and network errors.
        })
        .finally(() => {
          this.loading = false;
        });
    },
    handleCancel() {
      this.data = {};
      this.$emit('update:visible', false);
      this.$emit('closeConsumerDetailDialog', {});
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
    dataIndex: 'consumerOffset',
    key: 'consumerOffset',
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
  color: dodgerblue;
}
.empty-detail {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 24px 0;
}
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
  color: #ff4d4f;
}
</style>
