<template>
  <a-modal :open="true" title="分层存储上传延迟" width="min(660px, 96vw)" centered
    :mask-closable="false" :closable="!saving" :keyboard="!saving" @cancel="emit('close')">
    <div class="settings">
      <strong>{{ topic }}</strong>
      <a-alert v-if="!supported" type="warning" show-icon message="当前集群未返回完整的上传延迟配置，请确认 Kafka 版本。" />
      <template v-else>
        <a-alert v-if="!enabled" type="warning" show-icon message="此 Topic 未启用分层存储。保存配置不会开启上传。" />
        <a-alert v-else-if="entries.get('remote.log.copy.disable')?.value === 'true'" type="warning" show-icon
          message="此 Topic 已暂停远端复制。保存配置不会恢复上传。" />
        <p>日志段关闭后，从段内最新消息算起的时间，或该段之后新增的本地数据量，任一达到阈值即可上传。</p>
        <div v-for="field in fields" :key="field.key" class="threshold">
          <label :for="field.key">{{ field.label }} <code>{{ field.name }}</code></label>
          <a-input :id="field.key" v-model:value="draft[field.key]" :addon-after="field.unit"
            :status="field.error ? 'error' : ''" :disabled="saving || field.entry.readOnly" />
          <div v-if="field.error" role="alert" class="error">{{ field.error }}</div>
          <div class="detail">
            <span>{{ field.entry.source === 'DYNAMIC_TOPIC_CONFIG' ? 'Topic 覆盖' : '集群默认' }} {{ field.entry.value }}
              · 本地保留{{ field.limit === '-1' ? '不限' : '上限 ' + (field.limit ?? '未知') }}</span>
            <a-popconfirm v-if="field.entry.source === 'DYNAMIC_TOPIC_CONFIG' && !field.entry.readOnly"
              :title="resetPrompt(field.entry)" ok-text="恢复默认" cancel-text="取消"
              @confirm="submit(field.entry)">
              <a-button v-action:topic:property-config:del type="link" size="small"
                :disabled="saving || dirty">恢复默认</a-button>
            </a-popconfirm>
          </div>
        </div>
        <p>填 0 可立即满足上传条件。填 -1 使用对应的本地保留上限，若保留不限则停用该条件。</p>
        <a-alert v-if="notice" type="warning" show-icon :message="notice" />
        <a-alert v-if="failure" type="error" show-icon :message="failure" />
      </template>
    </div>
    <template #footer>
      <a-button :disabled="saving" @click="emit('close')">取消</a-button>
      <a-button v-if="supported" v-action:topic:property-config:edit type="primary" :loading="saving"
        :disabled="!dirty || invalid" @click="submit()">保存更改</a-button>
    </template>
  </a-modal>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { message } from 'ant-design-vue';
import { KafkaConfigApi } from '@/utils/api';
import request from '@/utils/request';
import { lagError, localLimit, resetPrompt, thresholds, type TopicConfigEntry } from './remoteCopyLag';

const props = defineProps<{ topic: string; configs: TopicConfigEntry[] }>();
const emit = defineEmits<{ close: []; changed: [] }>();
const entries = new Map(props.configs.map(entry => [entry.name, entry]));
const enabled = entries.get('remote.storage.enable')?.value === 'true';
const supported = thresholds.every(field => entries.get(field.name)?.value != null);
const draft = reactive(Object.fromEntries(thresholds.map(field => [field.key, entries.get(field.name)?.value ?? ''])));
const failure = ref('');
const saving = ref(false);

const fields = computed(() => supported ? thresholds.map(field => {
  const entry = entries.get(field.name)!;
  const limit = localLimit(entries, field.unit);
  const value = draft[field.key].trim();
  const error = lagError(value, enabled ? limit : undefined);
  return { ...field, entry, value, limit, error, effective: value === '-1' ? limit : value };
}) : []);
const changes = computed(() => fields.value.filter(f => f.value !== f.entry.value && !f.entry.readOnly));
const dirty = computed(() => changes.value.length > 0);
const invalid = computed(() => fields.value.some(f => f.error));
const notice = computed(() => {
  if (!supported || invalid.value) {
    return '';
  }
  if (fields.value.every(f => f.effective === '-1')) {
    return '两个条件均已停用，日志段将无法触发上传。';
  }
  if (fields.value.some(f => f.effective != null && BigInt(f.effective) === BigInt(0))) {
    return '有一项生效值为 0，另一项不会延迟上传。';
  }
  return '';
});

async function submit(reset?: TopicConfigEntry) {
  if (saving.value || (reset ? dirty.value : (!dirty.value || invalid.value))) {
    return;
  }
  saving.value = true;
  failure.value = '';
  try {
    const api = reset ? KafkaConfigApi.deleteTopicConfig : KafkaConfigApi.setRemoteCopyLag;
    const data = reset ? { entity: props.topic, name: reset.name } :
      { topic: props.topic, ...Object.fromEntries(changes.value.map(f => [f.key, f.value])) };
    const res = await request<unknown, { code: number; msg: string }>({ ...api, data });
    if (res.code !== 0) {
      failure.value = res.msg;
      return;
    }
    message.success(reset ? '已恢复集群默认值' : '上传延迟已保存');
    emit('changed');
  } catch {
    // The request interceptor reports transport errors.
  } finally {
    saving.value = false;
  }
}
</script>

<style scoped>
.settings, .threshold { display: grid; gap: 14px; min-width: 0; overflow-wrap: anywhere; }
.threshold { gap: 5px; }
.settings p { margin: 0; }
.settings code, .detail { color: var(--console-text-subtle); font-size: 13px; }
.detail { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; }
.error { color: var(--console-danger); }
</style>
