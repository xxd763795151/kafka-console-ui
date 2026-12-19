<template>
  <a-modal
    :open="true"
    width="min(1280px, 94vw)"
    :footer="null"
    :closable="!removing"
    :keyboard="!removing"
    :mask-closable="!removing"
    @cancel="$emit('closeConsumerMemberDialog')"
  >
    <template #title>
      <div class="member-title">{{ group }} · {{ type }} {{ type === 'Streams' ? '成员与拓扑' : '成员' }}</div>
    </template>
    <div class="member-actions">
      <span v-if="canRemove && data?.length">静态成员可按实例 ID 单独移除。动态成员仅支持整组移除。</span>
      <a-button :loading="loading" :disabled="removing" @click="refresh">刷新成员</a-button>
      <a-button v-if="canRemove && data?.length" v-action:group:member:remove danger
        :disabled="loading || removing" @click="confirmAll">移除全部成员</a-button>
    </div>
    <a-alert v-if="notice" :type="notice.type" :message="notice.message" show-icon class="member-notice" />
    <a-alert v-if="error" type="warning" :message="error" />
    <a-table
      v-else
      :columns="columns"
      :data-source="data ?? []"
      :loading="loading"
      row-key="memberId"
      size="middle"
      table-layout="fixed"
      :locale="{ emptyText: '组内没有成员' }"
      :pagination="{ hideOnSinglePage: true }"
      :scroll="{ x: tableWidth }"
    >
      <template #bodyCell="{ column, text, record }">
        <template v-if="column.dataIndex === 'remove'">
          <a-button v-if="record.instanceId" v-action:group:member:remove danger size="small"
            :disabled="loading || removing" @click="confirmStatic(record)">移除</a-button>
          <span v-else>动态成员</span>
        </template>
        <template v-else-if="column.dataIndex === 'tasks' || column.dataIndex === 'targetTasks'">
          <div v-for="task in taskKinds" :key="task.key" class="task">
            {{ task.label }}：
            <MemberAssignment :items="text?.[task.key]" tasks />
          </div>
        </template>
        <MemberAssignment v-else-if="Array.isArray(text)" :items="text" />
        <a-typography-text
          v-else-if="typeof text === 'string' && text"
          class="identifier"
          :copyable="{ text }"
        >
          <a-tooltip :title="text" :overlay-style="{ maxWidth: 'min(540px, 90vw)' }">
            <span class="identifier-value">
              <span class="identifier-prefix">{{ text.slice(0, -8) }}</span>
              <span>{{ text.slice(-8) }}</span>
            </span>
          </a-tooltip>
          <template #copyableTooltip="{ copied }">{{ copied ? '已复制' : '复制' }}</template>
        </a-typography-text>
        <template v-else>{{ text ?? '—' }}</template>
      </template>
    </a-table>
    <a-collapse v-if="type === 'Streams'" class="topology-panel">
      <a-collapse-panel key="topology" header="可读拓扑">
        <StreamsTopology :group="group" />
      </a-collapse-panel>
    </a-collapse>
    <a-modal v-if="pending" :open="true" width="min(560px, 94vw)" centered
      :title="pending.scope === 'ALL' ? '移除全部成员' : '移除静态成员'"
      :mask-closable="false" :closable="!removing" :keyboard="!removing"
      :confirm-loading="removing" :ok-button-props="{ danger: true, disabled: !confirmed }"
      :cancel-button-props="{ disabled: removing }" ok-text="确认移除" cancel-text="取消"
      @ok="remove" @cancel="pending = undefined">
      <div class="removal">
        <div>{{ cluster?.clusterName }} · {{ type }} 组 <strong>{{ group }}</strong></div>
        <a-alert type="warning" show-icon message="移除可能触发分区重分配，已提交位点会保留。仍在运行的客户端可能重新加入。" />
        <template v-if="pending.scope === 'ALL'">
          <div>将移除全组成员，含其他页。Kafka 执行时会重新获取名单，刚加入的成员也可能被移除。</div>
          <strong>当前共 {{ pending.members.length }} 个成员</strong>
        </template>
        <div v-else>Kafka 按实例 ID 移除成员。请先暂停该实例，避免影响使用同一 ID 重新加入的客户端。</div>
        <ul>
          <li v-for="member in pending.members" :key="member.memberId">
            <strong>{{ member.instanceId ? '实例 ' + member.instanceId : '动态成员' }}</strong>
            <div>{{ member.memberId }}</div>
            <div>{{ member.clientId }} · {{ member.host }}</div>
          </li>
        </ul>
        <label for="removal-confirmation">请输入{{ pending.scope === 'ALL' ? '组' : '实例' }} ID
          <strong>{{ pending.expected }}</strong> 确认移除</label>
        <a-input id="removal-confirmation" v-model:value="confirmation" :disabled="removing" autocomplete="off" />
      </div>
    </a-modal>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { DiagnosticsApi, KafkaConsumerApi } from '@/utils/api';
import { isAuthorized } from '@/utils/auth';
import { getClusterInfo } from '@/utils/local-cache';
import request from '@/utils/request';
import { useDiagnostic } from '@/utils/use-diagnostic';
import MemberAssignment from './MemberAssignment.vue';
import StreamsTopology from './StreamsTopology.vue';

const props = defineProps<{ group: string; type: string }>();
const emit = defineEmits<{ closeConsumerMemberDialog: []; membersChanged: [] }>();
type Member = { memberId: string; instanceId?: string; clientId: string; host: string; epoch?: number };
const { data, loading, error, refresh } = useDiagnostic<Member[]>(DiagnosticsApi.members, {
  groupId: props.group,
  type: props.type,
});
const cluster = getClusterInfo();
const canRemove = computed(() => ['Classic', 'Consumer'].includes(props.type) && isAuthorized('group:member:remove'));
const pending = ref<{ scope: 'STATIC' | 'ALL'; members: Member[]; expected: string }>();
const confirmation = ref('');
const confirmed = computed(() => !!confirmation.value && confirmation.value === pending.value?.expected);
const removing = ref(false);
const notice = ref<{ type: 'success' | 'warning'; message: string }>();

function confirmStatic(member: Member) {
  if (!member.instanceId) {
    return;
  }
  confirmation.value = '';
  pending.value = { scope: 'STATIC', members: [member], expected: member.instanceId };
}

function confirmAll() {
  if (!data.value?.length) {
    return;
  }
  confirmation.value = '';
  pending.value = { scope: 'ALL', members: data.value, expected: props.group };
}

async function remove() {
  if (!pending.value || !confirmed.value || removing.value || !canRemove.value) {
    return;
  }
  removing.value = true;
  notice.value = undefined;
  const members = pending.value.members.map(({ memberId, instanceId, clientId, host, epoch }) =>
    ({ memberId, instanceId, clientId, host, epoch }));
  try {
    const res = await request<unknown, { code: number; msg: string }>({
      ...KafkaConsumerApi.removeMembers,
      data: {
        connectionId: String(cluster?.id ?? ''), groupId: props.group, type: props.type,
        scope: pending.value.scope, members, confirmation: confirmation.value,
      },
    });
    notice.value = { type: res.code === 0 ? 'success' : 'warning', message: res.msg };
  } catch {
    notice.value = { type: 'warning', message: '未收到移除结果，请先核对最新成员列表。' };
  } finally {
    pending.value = undefined;
    emit('membersChanged');
    await refresh();
    removing.value = false;
  }
}

const taskKinds = [
  { key: 'active', label: '活跃' },
  { key: 'standby', label: '备用' },
  { key: 'warmup', label: '预热' },
];
const columns = computed(() => {
  const result = [
    { title: '成员 ID', dataIndex: 'memberId', width: 182 },
    { title: '客户端 ID', dataIndex: 'clientId', width: 166 },
    { title: '主机', dataIndex: 'host', width: 142 },
  ];
  if (props.type !== 'Share' && data.value?.some((m) => m.instanceId != null)) {
    result.push({ title: '实例 ID', dataIndex: 'instanceId', width: 136 });
  }
  if (props.type !== 'Classic' && data.value?.some((m) => m.epoch != null)) {
    result.push({ title: '成员 Epoch', dataIndex: 'epoch', width: 104 });
  }
  if (props.type === 'Streams') {
    result.push(
      { title: '当前任务', dataIndex: 'tasks', width: 175 },
      { title: '目标任务', dataIndex: 'targetTasks', width: 175 },
    );
  } else {
    result.push({ title: '当前分区', dataIndex: 'partitions', width: 175 });
    if (props.type === 'Consumer') {
      result.push({ title: '目标分区', dataIndex: 'targetPartitions', width: 175 });
    }
  }
  if (canRemove.value && data.value?.some(m => m.instanceId)) {
    result.push({ title: '操作', dataIndex: 'remove', width: 100 });
  }
  return result;
});
const tableWidth = computed(() => columns.value.reduce((sum, column) => sum + column.width, 0));
</script>

<style scoped>
.member-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  margin-bottom: 12px;
}
.member-actions span { margin-right: auto; }
.member-notice { margin-bottom: 12px; }
.removal {
  display: grid;
  gap: 12px;
  overflow-wrap: anywhere;
}
.removal ul {
  margin: 0;
  padding-left: 20px;
  max-height: 24vh;
  overflow: auto;
}
.removal li + li { margin-top: 8px; }
.topology-panel {
  margin-top: 16px;
}

.member-title {
  padding-right: 28px;
  overflow-wrap: anywhere;
}

.identifier,
.identifier-value,
.task {
  display: flex;
  align-items: center;
  white-space: nowrap;
}

.identifier-value {
  min-width: 0;
}

.identifier-prefix {
  overflow: hidden;
  text-overflow: ellipsis;
}
</style>
