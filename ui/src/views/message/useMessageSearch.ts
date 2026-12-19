import { computed, onBeforeUnmount, ref, shallowRef } from "vue";
import { KafkaTopicApi, type ApiConfig } from "@/utils/api";
import { isAuthorized } from "@/utils/auth";
import request from "@/utils/request";
import { useMessageCluster } from "./useMessageCluster";

interface Response<T> { code: number; msg: string; data: T }

// 两种查询共用分区选择和结果生命周期。旧请求返回时不能恢复已失效的可导出摘要。
export function useMessageSearch<T>(api: ApiConfig, resetForm: () => void) {
  const result = shallowRef<T>();
  const error = ref("");
  const loading = ref(false);
  const resolving = ref(false);
  const partitions = ref<number[]>([]);
  const partitionOptions = computed(() => [
    { label: "全部分区", value: -1 },
    ...partitions.value.map(value => ({ value, label: String(value) })),
  ]);
  let version = 0;

  function clearResult() {
    result.value = undefined;
    error.value = "";
  }

  const sameCluster = useMessageCluster(() => {
    version++;
    loading.value = resolving.value = false;
    partitions.value = [];
    clearResult();
    resetForm();
  });
  onBeforeUnmount(() => version++);

  async function loadPartitions(topic: string) {
    const current = ++version;
    clearResult();
    partitions.value = [];
    loading.value = resolving.value = false;
    if (!sameCluster() || !isAuthorized("topic:partition-detail")) {
      return;
    }
    resolving.value = true;
    try {
      const res = await request<unknown, Response<{ partition: number }[]>>({
        ...KafkaTopicApi.getPartitionInfo, params: { topic },
      });
      if (current !== version) {
        return;
      }
      if (res.code === 0) {
        partitions.value = res.data.map(p => p.partition);
      } else {
        error.value = res.msg;
      }
    } catch {
      // HTTP 错误由拦截器提示。
    } finally {
      if (current === version) {
        resolving.value = false;
      }
    }
  }

  async function runSearch(data: object) {
    if (loading.value || resolving.value || !sameCluster()) {
      return;
    }
    const current = ++version;
    clearResult();
    loading.value = true;
    try {
      const res = await request<unknown, Response<T>>({ ...api, data });
      if (current !== version) {
        return;
      }
      if (res.code === 0) {
        result.value = res.data;
      } else {
        error.value = res.msg;
      }
    } catch {
      if (current === version) {
        error.value = "查询失败，请检查权限和网络连接";
      }
    } finally {
      if (current === version) {
        loading.value = false;
      }
    }
  }

  return { result, error, loading, resolving, partitionOptions, loadPartitions, clearResult, runSearch };
}
