export interface ApiConfig {
  url: string;
  method: 'get' | 'post' | 'put' | 'delete' | 'patch';
}

export const KafkaAclApi: Record<string, ApiConfig> = {
  delegationTokens: { url: '/acl/delegation-tokens', method: 'get' },
  createDelegationToken: { url: '/acl/delegation-tokens', method: 'post' },
  renewDelegationToken: { url: '/acl/delegation-tokens/renew', method: 'post' },
  expireDelegationToken: { url: '/acl/delegation-tokens/expire', method: 'post' },
  validateHost: {
    url: '/acl/validate-host',
    method: 'post',
  },
  addKafkaUser: {
    url: '/user',
    method: 'post',
  },
  getKafkaUserDetail: {
    url: '/user/detail',
    method: 'get',
  },
  deleteKafkaUser: {
    url: '/user/auth',
    method: 'delete',
  },
  getAclList: {
    url: '/acl/list',
    method: 'post',
  },
  addProducerAuth: {
    url: '/acl/producer',
    method: 'post',
  },
  deleteProducerAuth: {
    url: '/acl/producer',
    method: 'delete',
  },
  addConsumerAuth: {
    url: '/acl/consumer',
    method: 'post',
  },
  deleteConsumerAuth: {
    url: '/acl/consumer',
    method: 'delete',
  },
  getOperationList: {
    url: '/acl/operation/list',
    method: 'get',
  },
  addAclAuth: {
    url: '/acl',
    method: 'post',
  },
  getAclDetailList: {
    url: '/acl/detail',
    method: 'post',
  },
  deleteAcl: {
    url: '/acl',
    method: 'delete',
  },
  clearAcl: {
    url: '/acl/clear',
    method: 'delete',
  },
  getSaslScramUserList: {
    url: '/user/scram',
    method: 'get',
  },
  deleteSaslScramUser: {
    url: '/user',
    method: 'delete',
  },
};

export const KafkaConfigApi: Record<string, ApiConfig> = {
  clientMetrics: { url: '/config/client-metrics', method: 'get' },
  saveClientMetrics: { url: '/config/client-metrics', method: 'post' },
  deleteClientMetrics: { url: '/config/client-metrics', method: 'delete' },
  getConfig: {
    url: '/config/console',
    method: 'get',
  },
  getTopicConfig: {
    url: '/config/topic',
    method: 'get',
  },
  getBrokerConfig: {
    url: '/config/broker',
    method: 'get',
  },
  getBrokerLoggerConfig: {
    url: '/config/broker/logger',
    method: 'get',
  },
  setBrokerConfig: {
    url: '/config/broker',
    method: 'post',
  },
  deleteBrokerConfig: {
    url: '/config/broker',
    method: 'delete',
  },
  setBrokerLoggerConfig: {
    url: '/config/broker/logger',
    method: 'post',
  },
  deleteBrokerLoggerConfig: {
    url: '/config/broker/logger',
    method: 'delete',
  },
  setTopicConfig: {
    url: '/config/topic',
    method: 'post',
  },
  setRemoteCopyLag: {
    url: '/config/topic/remote-copy-lag',
    method: 'post',
  },
  deleteTopicConfig: {
    url: '/config/topic',
    method: 'delete',
  },
};

export const KafkaTopicApi: Record<string, ApiConfig> = {
  getTopicNameList: {
    url: '/topic',
    method: 'get',
  },
  getTopicList: {
    url: '/topic/list',
    method: 'get',
  },
  deleteTopic: {
    url: '/topic',
    method: 'delete',
  },
  getPartitionInfo: {
    url: '/topic/partition',
    method: 'get',
  },
  creatTopic: {
    url: '/topic/new',
    method: 'post',
  },
  addPartition: {
    url: '/topic/partition/new',
    method: 'post',
  },
  getCurrentReplicaAssignment: {
    url: '/topic/replica/assignment',
    method: 'get',
  },
  updateReplicaAssignment: {
    url: '/topic/replica/assignment',
    method: 'post',
  },
  configThrottle: {
    url: '/topic/replica/throttle',
    method: 'post',
  },
  sendStats: {
    url: '/topic/send/stats',
    method: 'get',
  },
};

export const DiagnosticsApi = {
  features: { url: '/diagnostics/features', method: 'get' },
  validateFeatures: { url: '/diagnostics/features/validate', method: 'post' },
  upgradeFeatures: { url: '/diagnostics/features/upgrade', method: 'post' },
  verifyFeatureUpgrade: { url: '/diagnostics/features/upgrade', method: 'get' },
  quorum: { url: '/diagnostics/quorum', method: 'get' },
  previewAddVoter: { url: '/diagnostics/quorum/voters/preview', method: 'post' },
  addVoter: { url: '/diagnostics/quorum/voters', method: 'post' },
  previewRemoveVoter: { url: '/diagnostics/quorum/voters/remove/preview', method: 'post' },
  removeVoter: { url: '/diagnostics/quorum/voters/remove', method: 'post' },
  verifyQuorum: { url: '/diagnostics/quorum/verify', method: 'get' },
  previewUnregisterBroker: { url: '/diagnostics/brokers/unregister/preview', method: 'post' },
  unregisterBroker: { url: '/diagnostics/brokers/unregister', method: 'post' },
  verifyBrokers: { url: '/diagnostics/brokers/verify', method: 'get' },
  registeredControllers: { url: '/diagnostics/controllers/registered', method: 'get' },
  previewUnregisterController: { url: '/diagnostics/controllers/unregister/preview', method: 'post' },
  unregisterController: { url: '/diagnostics/controllers/unregister', method: 'post' },
  verifyControllers: { url: '/diagnostics/controllers/verify', method: 'get' },
  brokerLogDirs: { url: '/diagnostics/broker-log-dirs', method: 'get' },
  transactions: { url: '/diagnostics/transactions', method: 'get' },
  runningTransactions: { url: '/diagnostics/transactions/running', method: 'get' },
  previewTermination: { url: '/diagnostics/transactions/preview', method: 'post' },
  terminateTransaction: { url: '/diagnostics/transactions/terminate', method: 'post' },
  transaction: { url: '/diagnostics/transaction', method: 'get' },
  producers: { url: '/diagnostics/producers', method: 'get' },
  tieredOffsets: { url: '/diagnostics/tiered-offsets', method: 'get' },
  controllerApiVersions: { url: '/diagnostics/controller-api-versions', method: 'get' },
  groups: { url: '/diagnostics/groups', method: 'post' },
  members: { url: '/diagnostics/members', method: 'get' },
  streamsTopology: { url: '/diagnostics/streams-topology', method: 'get' },
  shareOffsets: { url: '/diagnostics/share-offsets', method: 'get' },
} satisfies Record<string, ApiConfig>;

export const StreamsGroupApi = {
  assignor: { url: '/consumer/streams/assignor', method: 'get' },
  updateAssignor: { url: '/consumer/streams/assignor', method: 'put' },
  restoreAssignor: { url: '/consumer/streams/assignor', method: 'delete' },
  deleteGroup: { url: '/consumer/streams/group', method: 'delete' },
  offsets: { url: '/consumer/streams/offsets', method: 'get' },
  resetOffsets: { url: '/consumer/streams/offsets', method: 'put' },
} satisfies Record<string, ApiConfig>;

export const ShareGroupApi = {
  dlqConfig: { url: '/consumer/share/config/dlq', method: 'get' },
  committedOffsets: { url: '/consumer/share/offsets/committed', method: 'get' },
  csvPreview: { url: '/consumer/share/offsets/csv-preview', method: 'post' },
  initialize: { url: '/consumer/share/offsets/initialize', method: 'put' },
  config: { url: '/consumer/share/config', method: 'get' },
  updateConfig: { url: '/consumer/share/config', method: 'put' },
  restoreConfig: { url: '/consumer/share/config', method: 'delete' },
  resetOffsets: { url: '/consumer/share/offsets', method: 'put' },
  deleteOffsets: { url: '/consumer/share/offsets', method: 'delete' },
  deleteGroup: { url: '/consumer/share/group', method: 'delete' },
} satisfies Record<string, ApiConfig>;

export const KafkaConsumerApi: Record<string, ApiConfig> = {
  deleteOffsets: { url: '/consumer/offsets', method: 'delete' },
  removeMembers: { url: '/consumer/members', method: 'delete' },
  getConsumerGroupList: {
    url: '/consumer/group/list',
    method: 'post',
  },
  deleteConsumerGroup: {
    url: '/consumer/group',
    method: 'delete',
  },
  getConsumerMembers: {
    url: '/consumer/member',
    method: 'get',
  },
  getConsumerDetail: {
    url: '/consumer/detail',
    method: 'get',
  },
  addSubscription: {
    url: '/consumer/subscription',
    method: 'post',
  },
  resetOffset: {
    url: '/consumer/reset/offset',
    method: 'post',
  },
  getGroupIdList: {
    url: '/consumer/group/id/list',
    method: 'get',
  },
  getSubscribeTopicList: {
    url: '/consumer/topic/list',
    method: 'get',
  },
  getTopicSubscribedByGroups: {
    url: '/consumer/topic/subscribed',
    method: 'get',
  },
  getOffsetPartition: {
    url: '/consumer/offset/partition',
    method: 'get',
  },
};

export const KafkaClusterApi: Record<string, ApiConfig> = {
  getClusterInfo: {
    url: '/cluster',
    method: 'get',
  },
  getClusterInfoList: {
    url: '/cluster/info',
    method: 'get',
  },
  getClusterOptions: {
    url: '/cluster/info/options',
    method: 'get',
  },
  getClusterInfoListForSelect: {
    url: '/cluster/info/select',
    method: 'get',
  },
  addClusterInfo: {
    url: '/cluster/info',
    method: 'post',
  },
  deleteClusterInfo: {
    url: '/cluster/info',
    method: 'delete',
  },
  updateClusterInfo: {
    url: '/cluster/info',
    method: 'put',
  },
  peekClusterInfo: {
    url: '/cluster/info/peek',
    method: 'get',
  },
  getBrokerApiVersionInfo: {
    url: '/cluster/info/api/version',
    method: 'get',
  },
};

export const KafkaOpApi: Record<string, ApiConfig> = {
  syncConsumerOffset: {
    url: '/op/sync/consumer/offset',
    method: 'post',
  },
  minOffsetAlignment: {
    url: '/op/sync/min/offset/alignment',
    method: 'post',
  },
  getOffsetAlignmentList: {
    url: '/op/sync/alignment/list',
    method: 'get',
  },
  deleteAlignment: {
    url: '/op/sync/alignment',
    method: 'delete',
  },
  electPreferredLeader: {
    url: '/op/replication/preferred',
    method: 'post',
  },
  configThrottle: {
    url: '/op/broker/throttle',
    method: 'post',
  },
  removeThrottle: {
    url: '/op/broker/throttle',
    method: 'delete',
  },
  currentReassignments: {
    url: '/op/replication/reassignments',
    method: 'get',
  },
  cancelReassignment: {
    url: '/op/replication/reassignments',
    method: 'delete',
  },
  proposedAssignment: {
    url: '/op/replication/reassignments/proposed',
    method: 'post',
  },
  consoleExport: {
    url: '/op/console/export',
    method: 'get',
  },
  consoleImport: {
    url: '/op/console/import',
    method: 'post',
  },
};

export const KafkaMessageApi: Record<string, ApiConfig> = {
  searchByTime: {
    url: '/message/search/time',
    method: 'post',
  },
  searchByOffset: {
    url: '/message/search/offset',
    method: 'post',
  },
  searchDetail: {
    url: '/message/search/detail',
    method: 'post',
  },
  deserializerList: {
    url: '/message/deserializer/list',
    method: 'get',
  },
  send: {
    url: '/message/send',
    method: 'post',
  },
  resend: {
    url: '/message/resend',
    method: 'post',
  },
  delete: {
    url: '/message',
    method: 'delete',
  },
  sendStatistics: {
    url: '/message/send/statistics',
    method: 'post',
  },
  forward: {
    url: '/message/forward',
    method: 'post',
  },
};

export const KafkaClientQuotaApi: Record<string, ApiConfig> = {
  getClientQuotaConfigs: {
    url: '/client/quota/list',
    method: 'post',
  },
  alterClientQuotaConfigs: {
    url: '/client/quota',
    method: 'post',
  },
  deleteClientQuotaConfigs: {
    url: '/client/quota',
    method: 'delete',
  },
};

export const UserManageApi: Record<string, ApiConfig> = {
  getPermissions: {
    url: '/sys/user/manage/permission',
    method: 'get',
  },
  addPermission: {
    url: '/sys/user/manage/permission',
    method: 'post',
  },
  getRole: {
    url: '/sys/user/manage/role',
    method: 'get',
  },
  addOrUpdateRole: {
    url: '/sys/user/manage/role',
    method: 'post',
  },
  deleteRole: {
    url: '/sys/user/manage/role',
    method: 'delete',
  },
  getUsers: {
    url: '/sys/user/manage/user',
    method: 'get',
  },
  addOrUpdateUser: {
    url: '/sys/user/manage/user',
    method: 'post',
  },
  deleteUser: {
    url: '/sys/user/manage/user',
    method: 'delete',
  },
  updatePassword: {
    url: '/sys/user/manage/user/password',
    method: 'post',
  },
};

export const AuthApi: Record<string, ApiConfig> = {
  enable: {
    url: '/auth/enable',
    method: 'get',
  },
  login: {
    url: '/auth/login',
    method: 'post',
  },
};

export const ClusterRoleRelationApi: Record<string, ApiConfig> = {
  select: {
    url: '/cluster-role/relation',
    method: 'get',
  },
  add: {
    url: '/cluster-role/relation',
    method: 'post',
  },
  delete: {
    url: '/cluster-role/relation',
    method: 'delete',
  },
};
