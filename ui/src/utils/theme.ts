import { computed, ref } from 'vue';
import { theme } from 'ant-design-vue';
import type { ThemeConfig } from 'ant-design-vue/es/config-provider/context';
import { Cache } from '@/utils/constants';

export type ThemeMode = 'light' | 'dark';

const DEFAULT_THEME: ThemeMode = 'light';

const lightThemeConfig: ThemeConfig = Object.freeze({
  algorithm: theme.defaultAlgorithm,
  token: {
    colorPrimary: '#0f766e',
    colorInfo: '#0f766e',
  },
});

// 冷深岩青（Cool Slate + Luminous Teal）
const darkThemeConfig: ThemeConfig = Object.freeze({
  algorithm: theme.darkAlgorithm,
  token: {
    colorPrimary: '#14b8a6',
    colorInfo: '#2dd4bf',
    colorLink: '#2dd4bf',
    colorLinkHover: '#5eead4',
    colorLinkActive: '#14b8a6',
    colorBgBase: '#0f1419',
    colorBgLayout: '#0f1419',
    colorBgContainer: '#161d24',
    colorBgElevated: '#1e2833',
    colorBgSpotlight: '#273442',
    colorBorder: '#2a3642',
    colorBorderSecondary: '#212c37',
    colorTextBase: '#e6edf3',
    colorText: '#e6edf3',
    colorTextSecondary: '#9aaab8',
    colorTextTertiary: '#768796',
    colorTextQuaternary: '#526373',
    colorFillSecondary: 'rgba(148, 163, 184, 0.14)',
    colorFillTertiary: 'rgba(148, 163, 184, 0.08)',
    colorFillQuaternary: 'rgba(148, 163, 184, 0.05)',
    colorSuccess: '#34d399',
    colorWarning: '#fbbf24',
    colorError: '#e5484d',
  },
  components: {
    Button: {
      colorPrimary: '#0f867c',
      colorPrimaryHover: '#149e91',
      colorPrimaryActive: '#0d7068',
    },
  },
});

function readStoredTheme(): ThemeMode {
  try {
    return localStorage.getItem(Cache.theme) === 'dark' ? 'dark' : DEFAULT_THEME;
  } catch {
    return DEFAULT_THEME;
  }
}

function applyThemeToDocument(mode: ThemeMode): void {
  if (typeof document === 'undefined') {
    return;
  }
  const root = document.documentElement;
  root.dataset.theme = mode;
  root.style.colorScheme = mode;
  root.style.backgroundColor = '';
}

const initialMode = readStoredTheme();
applyThemeToDocument(initialMode);

export const themeMode = ref<ThemeMode>(initialMode);
export const isDarkTheme = computed(() => themeMode.value === 'dark');
export const antdThemeConfig = computed<ThemeConfig>(() =>
  isDarkTheme.value ? darkThemeConfig : lightThemeConfig,
);

export function setThemeMode(mode: ThemeMode): void {
  themeMode.value = mode;
  applyThemeToDocument(mode);
  try {
    localStorage.setItem(Cache.theme, mode);
  } catch {
    // 隐私模式或禁写存储时仍保持当前会话主题切换有效。
  }
}

export function toggleThemeMode(): void {
  setThemeMode(isDarkTheme.value ? 'light' : 'dark');
}
