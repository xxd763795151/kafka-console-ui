import { onBeforeUnmount, watch } from "vue";
import { message } from "ant-design-vue";
import store from "@/store";
import { Cache } from "@/utils/constants";
import { getClusterInfo } from "@/utils/local-cache";

// 请求拦截器从 localStorage 取集群，其他标签页也可能切换连接。
export function useMessageCluster(reset: () => void) {
  function storageChanged(event: StorageEvent) {
    if (event.key === Cache.clusterInfo || event.key === null) {
      reset();
    }
  }
  watch(() => store.state.clusterInfo.id, reset);
  window.addEventListener("storage", storageChanged);
  onBeforeUnmount(() => window.removeEventListener("storage", storageChanged));
  return () => {
    if (store.state.clusterInfo.id !== getClusterInfo()?.id) {
      reset();
      message.warning("其他标签页已切换集群，请刷新页面后重试");
      return false;
    }
    return true;
  };
}
