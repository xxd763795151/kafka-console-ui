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
        <div class="current-cluster">
          当前集群
          <span class="cluster-name" :title="clusterName">{{ clusterName || '—' }}</span>
        </div>
        <a-dropdown v-if="showUsername" :trigger="['hover', 'click']">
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
      <router-view v-if="$route.name === 'Login' || clusterReady" class="content" />
    </div>
  </a-config-provider>
</template>

<script lang="ts">
import { defineComponent } from 'vue';
import { CodeOutlined, SmileOutlined } from '@ant-design/icons-vue';
import { KafkaClusterApi } from '@/utils/api';
import request from '@/utils/request';
import { mapMutations, mapState } from 'vuex';
import {
  deleteToken,
  deleteUsername,
  getClusterInfo,
  getPermissions,
  getToken,
  getUsername,
} from '@/utils/local-cache';
import { notification } from 'ant-design-vue';
import { AUTH, CLUSTER } from '@/store/mutation-types';
import store from '@/store';

const themeConfig = Object.freeze({
  token: {
    colorPrimary: '#0f766e',
    colorInfo: '#0f766e',
  },
});

export default defineComponent({
  name: 'App',
  components: { CodeOutlined, SmileOutlined },
  data() {
    return {
      clusterReady: false,
      themeConfig,
    };
  },
  created() {
    this.beforeLoadFn();
    if (!store.state.auth.enable || getToken()) {
      this.initClusterInfo();
    }
  },
  watch: {
    '$route.path'(path: string, previousPath: string) {
      if (!store.state.auth.enable) {
        return;
      }
      if (path === '/login-page') {
        this.clusterReady = false;
      } else if (previousPath === '/login-page' && getToken()) {
        this.initClusterInfo();
      }
    },
  },
  computed: {
    ...mapState({
      clusterName: (state: any) => state.clusterInfo.clusterName,
      enableSasl: (state: any) => state.clusterInfo.enableSasl,
      showUsername: (state: any) => state.auth.enable && state.auth.username,
      username: (state: any) => state.auth.username,
      showUserMenu: (state: any) => state.auth.enable,
    }),
  },
  methods: {
    ...mapMutations({
      switchCluster: CLUSTER.SWITCH,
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
    async initClusterInfo() {
      const clusterInfo = getClusterInfo();
      try {
        if (clusterInfo) {
          this.switchCluster(clusterInfo);
          return;
        }
        const res: any = await request({
          url: KafkaClusterApi.peekClusterInfo.url,
          method: KafkaClusterApi.peekClusterInfo.method,
        });
        if (res.code == 0) {
          this.switchCluster(res.data);
        } else {
          notification.error({ message: 'error', description: res.msg });
        }
      } catch {
        // The request interceptor displays HTTP and network errors.
      } finally {
        this.clusterReady = true;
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
html,
body,
#app {
  background-color: #fff;
}

.operation-btn.ant-btn-dangerous,
.operation-btn[danger] {
  background-color: #ff4d4f;
  border-color: #ff4d4f;
  color: #fff;
  text-shadow: 0 -1px 0 rgba(0, 0, 0, 0.12);
  box-shadow: 0 2px 0 rgba(0, 0, 0, 0.05);
}
.operation-btn.ant-btn-dangerous:hover,
.operation-btn[danger]:hover {
  background-color: #ff7875;
  border-color: #ff7875;
  color: #fff;
}
.operation-btn.ant-btn-dangerous:active,
.operation-btn[danger]:active {
  background-color: #d9363e;
  border-color: #d9363e;
  color: #fff;
}

#app {
  font-family: Avenir, Helvetica, Arial, sans-serif;
  -webkit-font-smoothing: antialiased;
  -moz-osx-font-smoothing: grayscale;
  color: #2c3e50;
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
  background: #fff;
  border-bottom: 1px solid #dce3e7;
}

.console-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  margin: 0;
  color: #182a38;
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
  background: #0f766e;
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
  color: #425466;
  font-size: 15px;
  font-weight: 400;
  line-height: 22px;
  text-decoration: none;
  white-space: nowrap;
}

.console-nav a:hover,
.user-dropdown-trigger:hover {
  background: #f1f4f5;
}

.console-nav a.router-link-exact-active {
  background: #e1f5f1;
  color: #0f766e;
  font-weight: 600;
}

.console-nav a:focus-visible,
.user-dropdown-trigger:focus-visible {
  outline: 2px solid #0f766e;
  outline-offset: 2px;
}

.header-context {
  min-width: 0;
  justify-content: flex-end;
  gap: 4px 12px;
  color: #526373;
  font-size: 13px;
}

.current-cluster,
.user-dropdown-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  white-space: nowrap;
}

.cluster-name,
.user-name {
  max-width: 16ch;
  overflow: hidden;
  text-overflow: ellipsis;
}

.cluster-name {
  padding: 2px 8px;
  border-radius: 5px;
  background: #f1f4f5;
  color: #263947;
  font-family: ui-monospace, Consolas, monospace;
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
