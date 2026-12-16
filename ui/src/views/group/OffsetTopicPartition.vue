<template>
  <a-modal
    title="位移主题分区"
    v-model:open="show"
    width="min(600px, 92vw)"
    :destroyOnClose="true"
    :footer="null"
    :maskClosable="true"
    @cancel="handleCancel"
  >
    <div>
      <a-spin :spinning="loading">
        <template v-if="data !== null">
          {{ group }} 提交位移到位移主题的 [{{ data }}] 分区
        </template>
        <span v-else-if="!loading" class="empty-tip">暂无位移主题分区信息</span>
      </a-spin>
    </div>
  </a-modal>
</template>

<script lang="ts">
import { defineComponent } from 'vue';
import request from '@/utils/request';
import { KafkaConsumerApi } from '@/utils/api';
import { notification } from 'ant-design-vue';

export default defineComponent({
  name: 'OffsetTopicPartition',
  props: {
    group: {
      type: String,
      default: '',
    },
    visible: {
      type: Boolean,
      default: false,
    },
  },
  emits: ['closeOffsetPartitionDialog', 'update:visible'],
  data() {
    return {
      show: this.visible,
      data: null as number | null,
      loading: false,
    };
  },
  watch: {
    visible(v: boolean) {
      this.show = v;
      if (this.show) {
        this.getOffsetPartition();
      }
    },
  },
  methods: {
    getOffsetPartition() {
      this.loading = true;
      this.data = null;
      request({
        url: KafkaConsumerApi.getOffsetPartition.url + '?groupId=' + this.group,
        method: KafkaConsumerApi.getOffsetPartition.method,
      })
        .then((res: any) => {
          if (res.code != 0) {
            notification.error({
              message: 'error',
              description: res.msg,
            });
          } else {
            this.data = res.data;
          }
        })
        .catch(() => {
          // The request interceptor reports HTTP and network errors.
        })
        .finally(() => {
          this.loading = false;
        });
    },
    handleCancel() {
      this.data = null;
      this.$emit('update:visible', false);
      this.$emit('closeOffsetPartitionDialog', {});
    },
  },
});
</script>

<style scoped>
.empty-tip {
  color: var(--console-text-alpha-low);
}
</style>
