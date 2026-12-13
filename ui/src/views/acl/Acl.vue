<template>
  <div class="content">
    <a-tabs size="large" tab-position="top">
      <a-tab-pane key="1" tab="资源授权" v-if="isAuthorized('acl:authority')">
        <acl-list></acl-list>
      </a-tab-pane>
      <a-tab-pane
        key="2"
        tab="SaslScram用户管理"
        v-if="isAuthorized('acl:sasl-scram')"
      >
        <sasl-scram></sasl-scram>
      </a-tab-pane>
      <a-tab-pane key="3" tab="Delegation Token" v-if="isAuthorized('acl:delegation-token')">
        <DelegationTokens />
      </a-tab-pane>
    </a-tabs>
  </div>
</template>

<script lang="ts">
import { defineComponent } from 'vue'
import AclList from "@/views/acl/AclList.vue";
import SaslScram from "@/views/acl/SaslScram.vue";
import DelegationTokens from "./DelegationTokens.vue";
import { isAuthorized } from "@/utils/auth";

export default defineComponent({
  name: "Acl",
  methods: { isAuthorized },
  components: {
    AclList,
    SaslScram,
    DelegationTokens,
  },
});
</script>
