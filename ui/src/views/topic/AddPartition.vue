<template>
  <a-modal
    title="增加分区"
    :open="show"
    :width="800"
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
          <a-form-item label="Topic名称" name="topic">
            <a-input
              :disabled="true"
              v-model:value="formState.topic"
              placeholder="topic"
            />
          </a-form-item>
          <a-form-item
            label="增加分区数"
            name="addNum"
            :rules="[{ required: true, message: '输入分区数!' }]"
          >
            <a-input-number
              :min="1"
              :max="32"
              v-model:value="formState.addNum"
            />
            <span class="ant-form-text"> 个分区 </span>
          </a-form-item>
          <a-form-item label="副本" name="assignment">
            <a-textarea
              rows="5"
              placeholder="留空由 Kafka 自动分配。手动分配时，新增分区从 1 开始编号，每行填写序号和 Broker ID，例如：
1=1,2
2=2,3"
              v-model:value="formState.assignment"
            />
          </a-form-item>
          <a-form-item :wrapper-col="{ span: 12, offset: 5 }">
            <a-button type="primary" html-type="submit"> 提交 </a-button>
          </a-form-item>
        </a-form>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { defineComponent, reactive, ref, watch } from "vue";
import { message, notification } from "ant-design-vue";
import request from "@/utils/request";
import { KafkaTopicApi } from "@/utils/api";

export default defineComponent({
  name: "AddPartition",
  props: {
    topic: {
      type: String,
      default: "",
    },
    open: {
      type: Boolean,
      default: false,
    },
  },
  emits: ["closeAddPartitionDialog"],
  setup(props, { emit }) {
    const show = ref(props.open);
    const data = ref<any[]>([]);
    const loading = ref(false);

    const formState = reactive({
      topic: props.topic,
      addNum: 1,
      assignment: "",
    });

    watch(
      () => props.open,
      (v) => {
        show.value = v;
        if (show.value) {
          formState.topic = props.topic;
          formState.addNum = 1;
          formState.assignment = "";
          getPartitionInfo();
        }
      }
    );

    watch(
      () => props.topic,
      (v) => {
        formState.topic = v;
      }
    );

    function getPartitionInfo() {
      loading.value = false;
    }

    function handleSubmit() {
      const assignment: Record<number, number[]> = {};
      const lines = formState.assignment.split("\n").map(line => line.trim()).filter(Boolean);
      if (lines.length && lines.length !== formState.addNum) {
        message.error("请为每个新增分区各填写一行副本分配");
        return;
      }
      for (const line of lines) {
        const match = /^(\d+)\s*=\s*(\d+(?:\s*,\s*\d+)*)$/.exec(line);
        if (!match) {
          message.error("副本分配格式应为“序号=Broker ID 列表”，例如 1=0,2");
          return;
        }
        const index = Number(match[1]);
        if (index < 1 || index > formState.addNum || assignment[index]) {
          message.error(`新增分区序号须在 1 至 ${formState.addNum} 范围内，且不能重复`);
          return;
        }
        const brokerIds = match[2].split(",").map(Number);
        if (brokerIds.some(id => id > 2147483647)) {
          message.error("Broker ID 超出 32 位整数范围");
          return;
        }
        assignment[index] = brokerIds;
      }
      loading.value = true;
      request({
        url: KafkaTopicApi.addPartition.url,
        method: KafkaTopicApi.addPartition.method,
        data: { ...formState, assignment },
      }).then((res: any) => {
        loading.value = false;
        if (res.code == 0) {
          message.success(res.msg);
          emit("closeAddPartitionDialog", { refresh: true });
        } else {
          notification.error({
            message: "error",
            description: res.msg,
          });
        }
      });
    }

    function handleCancel() {
      data.value = [];
      emit("closeAddPartitionDialog", { refresh: false });
    }

    return {
      show,
      data,
      loading,
      formState,
      getPartitionInfo,
      handleSubmit,
      handleCancel,
    };
  },
});
</script>

<style scoped></style>
