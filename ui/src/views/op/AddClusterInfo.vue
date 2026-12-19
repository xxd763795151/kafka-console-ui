<template>
  <a-modal
    :title="isModify ? '编辑集群配置' : '增加集群配置'"
    :open="show"
    :width="1000"
    :mask="false"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="false"
    @cancel="handleCancel"
  >
    <div>
      <a-spin :spinning="loading">
        <a-form
          :model="formState"
          :label-col="{ span: 5 }"
          :wrapper-col="{ span: 12 }"
          @finish="handleSubmit"
        >
          <a-form-item
            label="集群名称"
            name="clusterName"
            :rules="[{ required: true, message: '输入集群名称!' }]"
          >
            <a-input
              v-model:value="formState.clusterName"
              placeholder="输入集群名称"
            />
          </a-form-item>
          <a-form-item
            label="集群地址"
            name="address"
            :rules="[{ required: true, message: '输入集群地址!' }]"
          >
            <a-input
              v-model:value="formState.address"
              placeholder="broker1:9092,broker2:9092"
            />
          </a-form-item>
          <a-form-item label="属性" name="properties">
            <a-textarea
              v-model:value="formState.properties"
              rows="5"
              placeholder='可选参数，集群其它属性配置：
request.timeout.ms=10000
security.protocol=SASL_PLAINTEXT
sasl.mechanism=SCRAM-SHA-256
sasl.jaas.config=org.apache.kafka.common.security.scram.ScramLoginModule required username="name" password="password";
'
            />
          </a-form-item>
          <a-form-item v-if="result" :wrapper-col="{ span: 17, offset: 5 }">
            <a-alert show-icon :type="result.code === 0 ? 'success' : 'error'" role="status">
              <template #message>
                {{ result.msg }}
                <span v-if="result.data">（{{ result.data.elapsedMs }} ms）</span>
              </template>
              <template v-if="result.data" #description>
                <div class="endpoint">
                  <strong>Broker</strong> · {{ result.data.broker.message }}
                  <template v-if="result.data.broker.connected">
                    <div>集群 ID {{ result.data.broker.clusterId }}</div>
                    在线 {{ result.data.broker.onlineBrokers }} 台 ·
                    已隔离 {{ result.data.broker.fencedBrokers == null ? "未知" : result.data.broker.fencedBrokers + " 台" }}
                  </template>
                </div>
                <div v-if="result.data.controller" class="endpoint">
                  <strong>Controller</strong> · {{ result.data.controller.message }}
                  <div v-if="result.data.controller.connected">集群 ID {{ result.data.controller.clusterId }}</div>
                </div>
              </template>
            </a-alert>
          </a-form-item>
          <a-form-item :wrapper-col="{ span: 17, offset: 5 }">
            <a-space wrap>
              <a-button v-action:[testAction] html-type="button" :loading="testing" @click="testConnection">
                测试连接
              </a-button>
              <a-button type="primary" html-type="submit" :disabled="testing">保存</a-button>
            </a-space>
          </a-form-item>
        </a-form>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { defineComponent, reactive, ref, watch, computed } from "vue";
import { useStore } from "vuex";
import { message } from "ant-design-vue";
import notification from "ant-design-vue/es/notification";
import request from "@/utils/request";
import { KafkaClusterApi } from "@/utils/api";
import { getClusterInfo } from "@/utils/local-cache";
import { CLUSTER } from "@/store/mutation-types";

const defaultInfo = { clusterName: "", address: "", properties: "" };

interface Endpoint {
  connected: boolean;
  clusterId: string | null;
  onlineBrokers: number | null;
  fencedBrokers: number | null;
  message: string;
}

interface TestResult {
  code: number;
  msg: string;
  data?: { broker: Endpoint; controller: Endpoint | null; elapsedMs: number };
}

export default defineComponent({
  name: "AddClusterInfo",
  props: {
    open: {
      type: Boolean,
      default: false,
    },
    visible: {
      type: Boolean,
      default: false,
    },
    isModify: {
      type: Boolean,
      default: false,
    },
    clusterInfo: {
      type: Object,
      default: () => defaultInfo,
    },
    closeDialogEvent: {
      type: String,
      default: "closeAddClusterInfoDialog",
    },
  },
  setup(props, { emit }) {
    const store = useStore();
    const modalOpen = computed(
      () => props.open || props.visible
    );
    const show = ref(modalOpen.value);
    const loading = ref(false);
    const testAction = computed(() => props.isModify ? "op:cluster-switch:edit" : "op:cluster-switch:add");
    const testing = ref(false);
    const result = ref<TestResult>();
    let sequence = 0;

    const parsePropertiesToText = (properties: any): string => {
      if (properties == null) {
        return "";
      }
      if (Array.isArray(properties)) {
        return properties
          .map((p) => String(p).trim())
          .filter((s) => s.length > 0)
          .join("\n");
      }
      if (typeof properties === "string") {
        const str = properties.trim();
        if (!str) {
          return "";
        }
        try {
          if (str.startsWith("[") && str.endsWith("]")) {
            const parsed = JSON.parse(str);
            if (Array.isArray(parsed)) {
              return parsed
                .map((p) =>
                  String(p).trim().replace(/^["']+|["']+$/g, "")
                )
                .filter((s) => s.length > 0)
                .join("\n");
            }
          }
        } catch (e) {}
        return str
          .split(/\r?\n/)
          .map((s) => s.trim())
          .filter((s) => s.length > 0)
          .join("\n");
      }
      return String(properties);
    };

    const formState = reactive({
      clusterName: props.clusterInfo?.clusterName || "",
      address: props.clusterInfo?.address || "",
      properties: parsePropertiesToText(props.clusterInfo?.properties || ""),
    });

    function clearTest() {
      sequence++;
      testing.value = false;
      result.value = undefined;
    }

    watch([modalOpen, () => props.clusterInfo?.id, () => formState.address, () => formState.properties],
      clearTest, { flush: "sync" });

    async function testConnection() {
      if (testing.value || loading.value) {
        return;
      }
      if (!formState.address.trim()) {
        result.value = { code: -1, msg: "请填写 Broker 地址" };
        return;
      }
      const current = ++sequence;
      testing.value = true;
      result.value = undefined;
      try {
        const api = props.isModify
          ? KafkaClusterApi.testUpdateClusterInfo
          : KafkaClusterApi.testAddClusterInfo;
        const response = await request<unknown, TestResult>({
          ...api,
          data: props.isModify
            ? { ...formState, id: props.clusterInfo.id }
            : { ...formState },
        });
        if (current === sequence) {
          result.value = response;
        }
      } catch {
        if (current === sequence) {
          result.value = { code: -1, msg: "测试失败，请检查权限和网络连接" };
        }
      } finally {
        if (current === sequence) {
          testing.value = false;
        }
      }
    }

    watch(modalOpen, (v) => {
      show.value = v;
      if (v) {
        formState.clusterName = props.clusterInfo?.clusterName || "";
        formState.address = props.clusterInfo?.address || "";
        formState.properties = parsePropertiesToText(
          props.clusterInfo?.properties || ""
        );
      } else {
        formState.clusterName = "";
        formState.address = "";
        formState.properties = "";
      }
    });

    const switchCluster = (data: any) => {
      store.commit(CLUSTER.SWITCH, data);
    };

    const handleSubmit = (values: any) => {
      if (testing.value || loading.value) {
        return;
      }
      loading.value = true;
      const api = props.isModify
        ? KafkaClusterApi.updateClusterInfo
        : KafkaClusterApi.addClusterInfo;
      const submitData = props.isModify
        ? Object.assign({}, props.clusterInfo, values)
        : Object.assign({}, values);
      request({
        url: api.url,
        method: api.method,
        data: submitData,
      }).then((res: any) => {
        if (res.code == 0) {
          message.success(res.msg);
          emit(props.closeDialogEvent, { refresh: true });
          if (props.isModify) {
            const clusterInfo = getClusterInfo();
            if (
              clusterInfo &&
              clusterInfo.id &&
              clusterInfo.id == props.clusterInfo?.id
            ) {
              switchCluster(submitData);
            }
          }
        } else {
          notification.error({
            message: "error",
            description: res.msg,
          });
        }
      }).catch(() => {
        // 请求拦截器统一显示网络和权限错误，保留表单供修改。
      }).finally(() => { loading.value = false; });
    };

    const handleCancel = () => {
      clearTest();
      emit(props.closeDialogEvent, { refresh: false });
    };

    return {
      show,
      loading,
      result,
      testing,
      testAction,
      testConnection,
      formState,
      handleSubmit,
      handleCancel,
    };
  },
});
</script>

<style scoped>
.endpoint {
  overflow-wrap: anywhere;
}
.endpoint + .endpoint {
  margin-top: 8px;
}
</style>
