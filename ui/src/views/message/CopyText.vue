<template>
  <a-button type="link" size="small" :disabled="text == null" @click="copy">
    <template #icon><CopyOutlined /></template>
    <slot>复制</slot>
  </a-button>
</template>

<script setup lang="ts">
import { CopyOutlined } from "@ant-design/icons-vue";
import { message } from "ant-design-vue";

const props = defineProps<{ text: string | null }>();

async function copy(event: MouseEvent) {
  if (props.text == null) {
    return;
  }
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(props.text);
    } else {
      // HTTP 内网部署时浏览器可能不提供 Clipboard API。
      const field = document.createElement("textarea");
      field.value = props.text;
      field.style.position = "fixed";
      field.style.opacity = "0";
      const button = event.currentTarget as HTMLElement;
      button.parentElement.appendChild(field);
      try {
        field.select();
        if (!document.execCommand("copy")) {
          throw new Error();
        }
      } finally {
        field.remove();
        button.focus();
      }
    }
    message.success("已复制");
  } catch {
    message.warning("复制失败，请手动选择文本复制");
  }
}
</script>
