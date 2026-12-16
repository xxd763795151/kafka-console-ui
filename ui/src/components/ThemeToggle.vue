<template>
  <a-tooltip :title="label" placement="bottomRight">
    <button
      type="button"
      class="theme-toggle"
      :aria-label="label"
      :aria-pressed="isDarkTheme"
      @click="toggleThemeMode"
    >
      <svg
        v-if="isDarkTheme"
        class="theme-icon"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
      >
        <circle cx="12" cy="12" r="4" />
        <path d="M12 2v2" />
        <path d="M12 20v2" />
        <path d="m4.93 4.93 1.41 1.41" />
        <path d="m17.66 17.66 1.41 1.41" />
        <path d="M2 12h2" />
        <path d="M20 12h2" />
        <path d="m6.34 17.66-1.41 1.41" />
        <path d="m19.07 4.93-1.41 1.41" />
      </svg>
      <svg
        v-else
        class="theme-icon"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="1.8"
        stroke-linecap="round"
        stroke-linejoin="round"
        aria-hidden="true"
      >
        <path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z" />
      </svg>
    </button>
  </a-tooltip>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { isDarkTheme, toggleThemeMode } from '@/utils/theme';

const label = computed(() => (isDarkTheme.value ? '切换到浅色主题' : '切换到深色主题'));
</script>

<style scoped>
.theme-toggle {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border: 0;
  border-radius: 6px;
  background: var(--console-bg-subtle);
  color: var(--console-text-strong);
  cursor: pointer;
  transition:
    background-color 0.15s ease,
    color 0.15s ease;
}

.theme-toggle:hover {
  background: var(--console-brand-bg);
  color: var(--console-brand);
}

.theme-toggle:focus-visible {
  outline: 2px solid var(--console-brand);
  outline-offset: 2px;
}

.theme-icon {
  width: 15px;
  height: 15px;
  display: block;
}
</style>
