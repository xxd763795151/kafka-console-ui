<template>
  <div class="content">
    <a-spin :spinning="loading">
      <div class="topic">
        <div id="form-consumer-group-advanced-search">
          <a-form
            class="ant-advanced-search-form"
            :model="formState"
            @finish="getConsumerGroupList"
          >
            <a-row :gutter="16">
              <a-col :xs="24" :sm="12" :lg="7">
                <a-form-item label="消费组" name="groupId">
                  <a-input
                    allow-clear
                    placeholder="groupId"
                    v-model:value="formState.groupId"
                  />
                </a-form-item>
              </a-col>
              <a-col :xs="24" :sm="12" :lg="5">
                <a-form-item label="类型">
                  <a-select
                    v-model:value="formState.type"
                    allow-clear
                    placeholder="全部类型"
                    :options="types.map(value => ({ value, label: value }))"
                  />
                </a-form-item>
              </a-col>
              <a-col :xs="24" :sm="12" :lg="7">
                <a-form-item label="状态">
                  <a-select
                    mode="multiple"
                    max-tag-count="responsive"
                    allow-clear
                    v-model:value="formState.states"
                    placeholder="全部状态"
                    :options="states.map(value => ({ value, label: value }))"
                  />
                </a-form-item>
              </a-col>

              <a-col :xs="24" :sm="12" :lg="5">
                <a-form-item class="search-actions-item">
                  <div class="search-actions">
                    <a-button type="primary" html-type="submit">搜索</a-button>
                    <a-button @click="handleReset">重置</a-button>
                  </div>
                </a-form-item>
              </a-col>
            </a-row>
            <hr class="hr" />
            <a-row :gutter="16">
              <a-col :span="24">
                <a-form-item label="过滤消费组" name="filterGroupId" class="filter-form-item">
                  <div class="filter-group-row">
                    <a-input
                      allow-clear
                      placeholder="groupId 模糊过滤"
                      class="filter-input"
                      v-model:value="formState.filterGroupId"
                      @change="onFilterGroupIdUpdate"
                    />
                    <span class="filter-hint">
                      仅过滤当前已查出来的消费组，如果要查询服务端最新消费组，请点击搜索按钮
                    </span>
                  </div>
                </a-form-item>
              </a-col>
            </a-row>
          </a-form>
        </div>
        <div v-if="warnings.length" class="warnings-list">
          <a-alert v-for="warning in warnings" :key="warning" type="warning" :message="warning" show-icon />
        </div>
        <div class="operation-row-button">
          <a-button
            type="primary"
            @click="openAddSubscriptionDialog"
            v-action:group:add
            >新增订阅</a-button
          >
          <a-button v-action:group:share-offset:initialize @click="showInitialize = true">初始化 Share 位点</a-button>
        </div>
        <a-table
          :columns="columns"
          :data-source="filteredData"
          :locale="{ emptyText: '没有可见的匹配组' }"
          :scroll="{ x: 1310 }"
          bordered
          row-key="groupId"
        >
          <template #bodyCell="{ column, text, record }">
            <template v-if="column.key === 'members'">
              <span v-if="record.error" class="cell-error">{{ record.error }}</span>
              <span v-else-if="record.members == null || !isAuthorized('group:client')">{{ record.members ?? '—' }}</span>
              <a v-else href="#" @click.prevent="openConsumerMemberDialog(record)"
                >{{ text }}
              </a>
            </template>
            <template v-else-if="column.key === 'state'">
              {{ text }}
            </template>
            <template v-else-if="column.key === 'partitionAssignor' || column.key === 'coordinator'">
              {{ text || '—' }}
            </template>
            <template v-else-if="column.key === 'operation'">
              <div v-if="record.consumer" class="operation-actions">
                <a-popconfirm
                  :title="'删除消费组: ' + record.groupId + '？'"
                  ok-text="确认"
                  cancel-text="取消"
                  @confirm="deleteGroup(record.groupId)"
                >
                  <a-button
                    size="small"
                    type="primary"
                    danger
                    v-action:group:del
                    >删除
                  </a-button>
                </a-popconfirm>
                <a-button
                  size="small"
                  @click="openConsumerMemberDialog(record)"
                  v-action:group:client
                  >消费端
                </a-button>
                <a-button
                  size="small"
                  @click="openConsumerDetailDialog(record)"
                  v-action:group:consumer-detail
                  >消费详情
                </a-button>
                <a-button
                  size="small"
                  @click="openOffsetPartitionDialog(record.groupId)"
                  v-action:group:offset-partition
                  >位移分区
                </a-button>
              </div>
              <div v-else-if="record.type === 'Share' || record.type === 'Streams'" class="operation-actions">
                <a-button size="small" v-action:group:client @click="openConsumerMemberDialog(record)">{{ record.type === 'Streams' ? '成员与拓扑' : '成员详情' }}</a-button>
                <a-button size="small" v-action:group:consumer-detail
                  @click="offsetGroup = { id: record.groupId, state: record.state, type: record.type }">{{ record.type === 'Share' ? '分区起始位点' : '分区已提交位点' }}</a-button>
                <a-button v-if="record.type === 'Share'" size="small" v-action:group:share-config
                  @click="configGroup = record.groupId">组配置</a-button>
                <a-button v-if="record.type === 'Streams'" size="small" v-action:group:streams-config
                  @click="assignorGroup = record.groupId">分配器配置</a-button>
                <a-popconfirm v-if="record.state === 'Empty'"
                  :title="'确认删除 ' + record.type + ' 组 ' + record.groupId + ' 及其全部位点？'"
                  ok-text="删除组" cancel-text="取消" @confirm="deleteGroup(record.groupId, record.type)">
                  <a-button size="small" type="primary" danger v-action:group:del>删除空组</a-button>
                </a-popconfirm>
              </div>
              <span v-else>—</span>
            </template>
          </template>
        </a-table>
        <Member
          v-if="showConsumerGroupDialog"
          :type="selectDetail.resourceType"
          :group="selectDetail.resourceName"
          @closeConsumerMemberDialog="closeConsumerDialog"
          @members-changed="getConsumerGroupList"
        ></Member>
        <ShareOffsetInitialize v-if="showInitialize" :source-group-ids="sourceGroupIds"
          @close="showInitialize = false" @submitted="getConsumerGroupList" />
        <GroupOffsets v-if="offsetGroup" :group="offsetGroup.id" :state="offsetGroup.state" :type="offsetGroup.type" @close="offsetGroup = null" />
        <ShareGroupConfig v-if="configGroup" :group="configGroup" @close="configGroup = ''" />
        <StreamsAssignor v-if="assignorGroup" :group="assignorGroup" @close="assignorGroup = ''" @changed="getConsumerGroupList" />
        <ConsumerDetail
          v-if="showConsumerDetailDialog"
          :type="selectDetail.resourceType"
          :group="selectDetail.resourceName"
          @closeConsumerDetailDialog="closeConsumerDetailDialog"
          @offsets-changed="getConsumerGroupList"
        >
        </ConsumerDetail>
        <AddSupscription
          :visible="showAddSubscriptionDialog"
          @closeAddSubscriptionDialog="closeAddSubscriptionDialog"
        >
        </AddSupscription>
        <OffsetTopicPartition
          :visible="showOffsetPartitionDialog"
          :group="selectDetail.resourceName"
          @closeOffsetPartitionDialog="closeOffsetPartitionDialog"
        ></OffsetTopicPartition>
      </div>
    </a-spin>
  </div>
</template>

<script lang="ts">
import { defineComponent, reactive } from 'vue';
import request from '@/utils/request';
import GroupOffsets from './GroupOffsets.vue';
import ShareOffsetInitialize from './ShareOffsetInitialize.vue';
import ShareGroupConfig from './ShareGroupConfig.vue';
import StreamsAssignor from './StreamsAssignor.vue';
import { DiagnosticsApi, KafkaConsumerApi, ShareGroupApi, StreamsGroupApi } from '@/utils/api';
import { notification } from 'ant-design-vue';
import Member from '@/views/group/Member.vue';
import ConsumerDetail from '@/views/group/ConsumerDetail.vue';
import AddSupscription from '@/views/group/AddSupscription.vue';
import OffsetTopicPartition from '@/views/group/OffsetTopicPartition.vue';
import { isAuthorized } from '@/utils/auth';

export default defineComponent({
  name: 'ConsumerGroup',
  components: { Member, GroupOffsets, ShareOffsetInitialize, ShareGroupConfig, StreamsAssignor, ConsumerDetail, AddSupscription, OffsetTopicPartition },
  setup() {
    const formState = reactive({
      groupId: '',
      states: [] as string[],
      type: undefined as string | undefined,
      filterGroupId: '',
    });
    return {
      formState,
    };
  },
  data() {
    return {
      types: ['Classic', 'Consumer', 'Share', 'Streams'],
      states: ['Empty', 'Stable', 'Dead', 'PreparingRebalance', 'CompletingRebalance', 'Assigning', 'Reconciling', 'NotReady', 'Unknown'],
      warnings: [] as string[],
      offsetGroup: null as { id: string; state: string; type: 'Streams' | 'Share' } | null,
      configGroup: '',
      assignorGroup: '',
      showInitialize: false,
      data: [] as any[],
      filteredData: [] as any[],
      columns,
      selectRow: {} as Record<string, any>,
      showUpdateUser: false,
      deleteUserConfirm: false,
      selectDetail: {
        resourceName: '',
        resourceType: '',
        username: '',
      },
      loading: false,
      showConsumerGroupDialog: false,
      showConsumerDetailDialog: false,
      showAddSubscriptionDialog: false,
      showOffsetPartitionDialog: false,
    };
  },
  computed: {
    sourceGroupIds(): string[] {
      return this.data.filter(group => group.consumer).map(group => group.groupId);
    },
  },
  methods: {
    isAuthorized,

    handleReset() {
      Object.assign(this.formState, {
        groupId: '',
        states: [],
        type: undefined,
        filterGroupId: '',
      });
      this.filter();
    },

    async getConsumerGroupList() {
      this.loading = true;
      this.warnings = [];
      try {
        const { groupId, type, states } = this.formState;
        const res = await request<any, any>({ ...DiagnosticsApi.groups, data: { groupId, type, states } });
        this.data = res.code === 0 ? res.data.list : [];
        this.warnings = res.code === 0 ? res.data.warnings : [res.msg];
      } catch {
        this.data = [];
        this.warnings = ['无法读取组列表'];
      } finally {
        this.filter();
        this.loading = false;
      }
    },
    async deleteGroup(groupId: string, type: 'Consumer' | 'Share' | 'Streams' = 'Consumer') {
      this.loading = true;
      try {
        const api = { Consumer: KafkaConsumerApi.deleteConsumerGroup, Share: ShareGroupApi.deleteGroup,
          Streams: StreamsGroupApi.deleteGroup }[type];
        const res = await request<unknown, { code: number; msg: string }>({ ...api, params: { groupId } });
        if (res.code === 0) {
          this.$message.success(res.msg);
        } else {
          notification.error({ message: '删除组失败', description: res.msg });
        }
      } catch {
        // The request interceptor reports HTTP and network errors.
      } finally {
        await this.getConsumerGroupList();
      }
    },
    openConsumerMemberDialog(record: { groupId: string; type: string }) {
      if (!isAuthorized('group:client')) {
        return;
      }
      this.selectDetail.resourceType = record.type;
      this.selectDetail.resourceName = record.groupId;
      this.showConsumerGroupDialog = true;
    },
    closeConsumerDialog() {
      this.showConsumerGroupDialog = false;
    },
    openConsumerDetailDialog(record: { groupId: string; type: string }) {
      this.selectDetail.resourceName = record.groupId;
      this.selectDetail.resourceType = record.type;
      this.showConsumerDetailDialog = true;
    },
    closeConsumerDetailDialog() {
      this.showConsumerDetailDialog = false;
    },
    openAddSubscriptionDialog() {
      this.showAddSubscriptionDialog = true;
    },
    closeAddSubscriptionDialog(res: any) {
      this.showAddSubscriptionDialog = false;
      if (res.refresh) {
        this.getConsumerGroupList();
      }
    },
    openOffsetPartitionDialog(groupId: string) {
      this.showOffsetPartitionDialog = true;
      this.selectDetail.resourceName = groupId;
    },
    closeOffsetPartitionDialog() {
      this.showOffsetPartitionDialog = false;
    },
    onFilterGroupIdUpdate(input?: Event) {
      this.formState.filterGroupId = (input?.target as HTMLInputElement | null)?.value ?? '';
      this.filter();
    },
    filter() {
      if (this.formState.filterGroupId) {
        this.filteredData = this.data.filter(
          (e: any) => e.groupId.indexOf(this.formState.filterGroupId) != -1
        );
      } else {
        this.filteredData = this.data;
      }
    },
  },
  created() {
    this.getConsumerGroupList();
  },
});

const columns = [
  {
    title: '消费组',
    dataIndex: 'groupId',
    key: 'groupId',
    width: 240,
  },
  {
    title: '类型',
    dataIndex: 'type',
    key: 'type',
    width: 90,
  },
  {
    title: '消费端数量',
    dataIndex: 'members',
    key: 'members',
    width: 120,
  },
  {
    title: '当前状态',
    dataIndex: 'state',
    key: 'state',
    width: 150,
  },
  {
    title: '分区分配器',
    dataIndex: 'partitionAssignor',
    key: 'partitionAssignor',
    width: 140,
  },
  {
    title: '协调者节点',
    dataIndex: 'coordinator',
    key: 'coordinator',
    width: 220,
  },
  {
    title: '操作',
    key: 'operation',
    width: 350,
  },
];
</script>

<style scoped>
.topic {
  width: 100%;
  height: 100%;
}

.ant-advanced-search-form {
  padding: 20px 24px 16px;
  background: var(--console-bg-search);
  border: 1px solid var(--console-border-control);
  border-radius: 6px;
}

#form-consumer-group-advanced-search .ant-form {
  max-width: none;
  margin-bottom: 16px;
}

.search-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: nowrap;
}

.filter-form-item {
  margin-bottom: 0;
}

.filter-group-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.filter-input {
  width: 320px;
  max-width: 100%;
}

.filter-hint {
  color: var(--console-text-alpha-low);
  font-size: 13px;
}

.warnings-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 12px;
}

.operation-row-button {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.operation-actions {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.cell-error {
  color: var(--console-danger-bright);
  word-break: break-word;
}

.hr {
  height: 1px;
  border: none;
  border-top: 1px dashed var(--console-border);
  margin: 4px 0 16px;
}
</style>
