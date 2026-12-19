<template>
  <a-config-provider :theme="themeConfig">
    <div id="app">
      <header class="console-header">
      <h2 class="console-brand">
        <span class="brand-mark" aria-hidden="true"><CodeOutlined /></span>
        Kafka 控制台
      </h2>
      <nav class="console-nav" aria-label="主导航">
        <router-link to="/">主页</router-link>
        <router-link to="/cluster-page">集群</router-link>
        <router-link to="/topic-page">Topic</router-link>
        <router-link to="/group-page">消费组</router-link>
        <router-link to="/message-page">消息</router-link>
        <router-link to="/client-quota-page">限流</router-link>
        <router-link to="/acl-page">Acl</router-link>
        <router-link v-if="showUserMenu" to="/user-page">用户</router-link>
        <router-link to="/op-page">运维</router-link>
      </nav>
      <div class="header-context">
        <ClusterSelector v-if="$route.name && $route.name !== 'Login'" @loaded="onClustersLoaded" />
        <ThemeToggle />
        <a-dropdown v-if="showUsername && $route.name !== 'Login'" :trigger="['hover', 'click']">
          <button type="button" class="user-dropdown-trigger" :title="username" aria-haspopup="menu">
            <SmileOutlined />
            <span class="user-name">{{ username }}</span>
          </button>
          <template #overlay>
            <a-menu>
              <a-menu-item key="logout" @click="logout">退出</a-menu-item>
            </a-menu>
          </template>
        </a-dropdown>
      </div>
    </header>
      <router-view v-if="showPage" :key="clusterId" class="content" />
      <a-empty v-else-if="clusterReady" :description="clusterHint" />
    </div>
  </a-config-provider>
</template>

<script lang="ts">
import { defineComponent } from 'vue';
import { CodeOutlined, SmileOutlined } from '@ant-design/icons-vue';
import ClusterSelector from '@/components/ClusterSelector.vue';
import ThemeToggle from '@/components/ThemeToggle.vue';
import { mapMutations, mapState } from 'vuex';
import {
  deleteToken,
  deleteUsername,
  getPermissions,
  getUsername,
} from '@/utils/local-cache';
import { AUTH, CLUSTER } from '@/store/mutation-types';
import store from '@/store';
import { antdThemeConfig } from '@/utils/theme';

export default defineComponent({
  name: 'App',
  components: { CodeOutlined, SmileOutlined, ClusterSelector, ThemeToggle },
  data() {
    return {
      clusterReady: false,
      clusterHint: '',
    };
  },
  created() {
    this.beforeLoadFn();
  },
  watch: {
    '$route.name'(name) {
      if (name === 'Login') {
        this.clusterReady = false;
        if (store.state.auth.enable) {
          this.deleteClusterInfo();
        }
      }
    },
  },
  computed: {
    themeConfig() {
      return antdThemeConfig.value;
    },
    showPage(): boolean {
      const page = this.$route.name;
      if (page === 'Login') {
        return true;
      }
      // 没有可用集群时仍需允许配置集群和分配角色权限。
      return this.clusterReady && (this.clusterId != null || page === 'Operation' || page === 'UserManage');
    },
    ...mapState({
      clusterId: (state: any) => state.clusterInfo.id,
      showUsername: (state: any) => state.auth.enable && state.auth.username,
      username: (state: any) => state.auth.username,
      showUserMenu: (state: any) => state.auth.enable,
    }),
  },
  methods: {
    onClustersLoaded(hint: string) {
      this.clusterHint = hint;
      this.clusterReady = true;
    },
    ...mapMutations({
      deleteClusterInfo: CLUSTER.DELETE,
      setUsername: AUTH.SET_USERNAME,
      setPermissions: AUTH.SET_PERMISSIONS,
    }),
    beforeLoadFn() {
      const uname = getUsername();
      if (uname) {
        this.setUsername(uname);
      }
      const perms = getPermissions();
      if (perms) {
        this.setPermissions(perms);
      }
    },
    logout() {
      deleteToken();
      deleteUsername();
      this.$router.push('/login-page');
    },
  },
});
</script>

<style>
.operation-btn.ant-btn-dangerous,
.operation-btn[danger] {
  background-color: var(--console-danger-btn-bg);
  border-color: var(--console-danger-btn-bg);
  color: #fff;
  text-shadow: 0 -1px 0 rgba(0, 0, 0, 0.12);
  box-shadow: 0 2px 0 rgba(0, 0, 0, 0.05);
}
.operation-btn.ant-btn-dangerous:hover,
.operation-btn[danger]:hover {
  background-color: var(--console-danger-btn-hover);
  border-color: var(--console-danger-btn-hover);
  color: #fff;
}
.operation-btn.ant-btn-dangerous:active,
.operation-btn[danger]:active {
  background-color: var(--console-danger-btn-active);
  border-color: var(--console-danger-btn-active);
  color: #fff;
}

#app {
  font-family: Avenir, Helvetica, Arial, sans-serif;
  -webkit-font-smoothing: antialiased;
  -moz-osx-font-smoothing: grayscale;
  color: var(--console-text-body);
  width: 100%;
  height: 100%;
}

.content {
  padding-left: 2%;
  padding-right: 2%;
  height: 90%;
  width: 100%;
}
</style>

<style scoped>
.console-header {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px 36px;
  min-height: 56px;
  padding: 8px 24px;
  margin-bottom: 1%;
  background: var(--console-bg-surface);
  border-bottom: 1px solid var(--console-border);
}

.console-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0;
  color: var(--console-text-primary);
  font-size: 18px;
  font-weight: 600;
  white-space: nowrap;
}

.brand-mark {
  display: grid;
  place-items: center;
  width: 28px;
  height: 28px;
  border-radius: 6px;
  background: var(--console-brand-strong);
  color: #fff;
}

.console-nav,
.header-context {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
}

.console-nav {
  gap: 4px;
}

.console-nav a {
  padding: 6px 10px;
  border-radius: 6px;
  color: var(--console-text-nav);
  font-size: 15px;
  font-weight: 400;
  line-height: 22px;
  text-decoration: none;
  white-space: nowrap;
}

.console-nav a:hover,
.user-dropdown-trigger:hover {
  background: var(--console-bg-subtle);
}

.console-nav a.router-link-exact-active {
  background: var(--console-brand-bg);
  color: var(--console-brand);
  font-weight: 600;
}

.console-nav a:focus-visible,
.user-dropdown-trigger:focus-visible {
  outline: 2px solid var(--console-brand);
  outline-offset: 2px;
}

.header-context {
  min-width: 0;
  justify-content: flex-end;
  gap: 4px 12px;
  color: var(--console-text-secondary);
  font-size: 13px;
}

.user-dropdown-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  white-space: nowrap;
}

.user-name {
  max-width: 16ch;
  overflow: hidden;
  text-overflow: ellipsis;
}

.user-dropdown-trigger {
  padding: 4px 6px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: inherit;
  cursor: pointer;
}

@media (max-width: 1000px) {
  .console-header {
    grid-template-columns: auto minmax(0, 1fr);
    gap: 6px 12px;
    padding: 8px 16px;
  }

  .console-nav {
    grid-row: 2;
    grid-column: 1 / -1;
  }
}
</style>
