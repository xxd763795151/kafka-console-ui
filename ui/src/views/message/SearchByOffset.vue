<template>
  <div class="tab-content">
    <a-spin :spinning="loading || resolving">
      <div id="search-offset-form-advanced-search">
        <a-form
          class="ant-advanced-search-form"
          :model="formState"
          :disabled="loading"
          @finish="handleSearch"
        >
          <a-row :gutter="24">
            <a-col :xs="24" :md="9">
              <a-form-item
                label="Topic"
                name="topic"
                :rules="[{ required: true, message: '请选择 Topic' }]"
              >
                <a-select
                  @change="handleTopicChange"
                  show-search
                  :filter-option="true"
                  option-filter-prop="label"
                  v-model:value="formState.topic"
                  placeholder="请选择 Topic"
                >
                  <a-select-option v-for="v in topicList" :key="v" :value="v" :label="String(v)">
                    {{ v }}
                  </a-select-option>
                </a-select>
              </a-form-item>
            </a-col>
            <a-col :xs="24" :md="5">
              <a-form-item label="分区">
                <a-select
                  show-search
                  :filter-option="true"
                  option-filter-prop="label"
                  v-model:value="selectPartition"
                  :options="partitionOptions"
                  placeholder="请选择分区"
                />
              </a-form-item>
            </a-col>
            <a-col :xs="24" :md="6" :xl="7">
              <a-form-item
                label="偏移"
                name="offset"
                :rules="[{ required: true, message: '请输入消息偏移!' }]"
              >
                <a-input
                  v-model:value="formState.offset"
                  placeholder="消息偏移"
                />
              </a-form-item>
            </a-col>
            <a-col :xs="24" :md="4" :xl="3" :style="{ textAlign: 'right' }">
              <a-form-item>
                <a-button type="primary" html-type="submit"> 搜索</a-button>
              </a-form-item>
            </a-col>
          </a-row>
        </a-form>
      </div>
      <a-alert v-if="error" type="error" show-icon :message="error" />
      <MessageList v-if="result" :data="result" :topic-list="topicList" />
    </a-spin>
  </div>
</template>

<script setup lang="ts">
import { reactive, ref } from "vue";
import { KafkaMessageApi } from "@/utils/api";
import MessageList from "./MessageList.vue";
import type { MessageSummary } from "@/utils/message-export";
import { useMessageSearch } from "./useMessageSearch";

defineProps<{ topicList: string[] }>();
const formState = reactive<{ topic?: string; offset?: string }>({});
const selectPartition = ref(-1);
const { result, error, loading, resolving, partitionOptions, loadPartitions, runSearch } =
  useMessageSearch<MessageSummary[]>(KafkaMessageApi.searchByOffset, () => {
    formState.topic = formState.offset = undefined;
    selectPartition.value = -1;
  });

function handleSearch() {
  return runSearch({ ...formState, partition: selectPartition.value });
}

function handleTopicChange(topic: string) {
  selectPartition.value = -1;
  return loadPartitions(topic);
}
</script>

<style scoped>
.tab-content {
  width: 100%;
  height: 100%;
}

.ant-advanced-search-form {
  padding: 24px;
  background: var(--console-bg-search);
  border: 1px solid var(--console-border-control);
  border-radius: 6px;
}

.ant-advanced-search-form .ant-form-item {
  display: flex;
}

.ant-advanced-search-form .ant-form-item-control-wrapper {
  flex: 1;
}

#components-form-topic-advanced-search .ant-form {
  max-width: none;
  margin-bottom: 1%;
}

#search-offset-form-advanced-search .search-result-list {
  margin-top: 16px;
  border: 1px dashed var(--console-border-dashed);
  border-radius: 6px;
  background-color: var(--console-bg-table-head-alt);
  min-height: 200px;
  text-align: center;
  padding-top: 80px;
}
</style>
