<template>
  <section class="field">
    <div class="toolbar">
      <h4>{{ label }}</h4>
      <a-select
        :aria-label="label + '反序列化'" :value="format" :options="formats.map(value => ({ value }))"
        style="width: 120px" @change="next => emit('change', next)"
      />
      <a-button v-if="format === 'String' && text != null" type="link" size="small" @click="toggle">
        {{ formatted == null ? "格式化 JSON" : "显示原文" }}
      </a-button>
      <div class="copy">
        <CopyText v-if="formatted != null" :text="formatted">复制格式化结果</CopyText>
        <CopyText :text="text">{{ formatted == null ? "复制" + label : "复制原文" }}</CopyText>
      </div>
    </div>
    <pre v-if="tokens"><span v-for="(part, i) in tokens" :key="i" :class="part.type">{{ part.text }}</span></pre>
    <pre v-else-if="text !== null && text !== ''">{{ text }}</pre>
    <pre v-else class="empty">{{ text === null ? "null（无值）" : "空字符串（0 字节）" }}</pre>
  </section>
</template>

<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { message } from "ant-design-vue";
import { formatMessageJson, jsonTokens } from "@/utils/format-message";
import CopyText from "./CopyText.vue";

const props = defineProps<{ label: string; format: string; formats: string[]; text: string | null }>();
const emit = defineEmits<{ change: [format: string] }>();
const formatted = ref<string>();
const tokens = computed(() => formatted.value == null ? undefined : jsonTokens(formatted.value));
watch(() => [props.format, props.text], () => { formatted.value = undefined; });
function toggle() {
  if (formatted.value != null) {
    formatted.value = undefined;
    return;
  }
  formatted.value = formatMessageJson(props.text);
  if (formatted.value == null) {
    message.info(props.label + "不是有效的 JSON，已保留原文");
  }
}
</script>

<style scoped>
.field { margin: 16px 0; }
.toolbar, .copy {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.copy { margin-left: auto; }
h4 { margin: 0 6px 0 0; }
pre {
  padding: 10px 12px;
  background: var(--console-bg-code);
  color: var(--console-text-primary);
  border-radius: 6px;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
  max-height: 32vh;
  overflow: auto;
  margin: 8px 0 0;
}
.empty { color: var(--console-text-muted); }
.property { color: var(--console-brand-deep); font-weight: 600; }
.string { color: var(--console-success-dark); }
.literal { color: var(--console-warning-alt); }
</style>
