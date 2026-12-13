import { onMounted, ref, shallowRef } from 'vue';
import type { ApiConfig } from './api';
import request from './request';

export function useDiagnostic<T>(api: ApiConfig, params?: Record<string, string>) {
  const data = shallowRef<T>();
  const loading = ref(false);
  const error = ref('');
  async function refresh() {
    loading.value = true;
    error.value = '';
    data.value = undefined;
    try {
      const result = await request<unknown, { code: number; data: T; msg: string }>({ ...api, params });
      if (result.code === 0) {
        data.value = result.data;
      } else {
        error.value = result.msg;
      }
    } catch {
      error.value = '请求失败，请检查连接或访问权限';
    } finally {
      loading.value = false;
    }
  }
  onMounted(refresh);
  return { data, loading, error, refresh };
}
