# Kafka 4.4.0 升级计划与开发进度

**阶段 1 已完成。下一步是阶段 2，连接 Kafka 4.4.0 KRaft 集群回归现有功能，并从发行包启动验证。**

目标是让管理台直接使用 Kafka 4.4.0 客户端，完成现有功能适配后，再逐步开放 4.4 集群的管理能力。项目采用一套 Kafka 依赖，迁移时直接替换 3.5.0。现有接口与用户数据按原有用途回归验证。每个新增功能可独立交付。

## 基线

- 升级前使用 Java 17、Scala 2.13.6 和 Kafka 3.5.0。阶段 1 完成后，[pom.xml](../../pom.xml) 使用 Java 17、Scala 2.13.18 和 Kafka 4.4.0。
- 目标源码的 `gradle.properties` 声明 `version=4.4.0`。核对 API 时从该源码树的 `clients/src/main/java/org/apache/kafka/clients/admin/Admin.java`、`clients/src/main/resources/common/message/` 和 `docs/getting-started/upgrade.md` 入手。
- 当前已有 Broker API 版本明细、普通消费组成员和位点、Topic/Broker 配置、副本重分配、ACL/SCRAM、配额和消息操作。新增功能应优先扩展对应页面。

## 阶段与验收

| 阶段 | 状态 | 交付和完成条件 |
| --- | --- | --- |
| 0 · 准备 | 已完成 | 核对当前依赖与目标源码，记录迁移入口、功能清单、验收条件，建立仓库协作约定。 |
| 1 · 依赖与编译迁移 | 已完成 | 已核对 Maven 依赖树，完成生产与测试代码的干净编译。构件来源和定向验证结果见下文。 |
| 2 · 原有功能回归与打包 | 待开始 | 在 4.4 KRaft 测试集群验证现有页面和权限，运行适用的后端测试、前端构建及发行包构建。从发行包启动管理台，检查内嵌 Kafka JAR 版本并验证页面到 Broker 的调用。同步更新 README 的版本说明。 |
| 3 · 集群能力与组只读视图 | 待开始 | 展示集群已生效的特性版本和 KRaft 仲裁状态；在组列表区分 Classic、Consumer、Share、Streams，并展示对应成员、分配、任务或位点。用不同类型的组验证结果，区分空组、无权限和特性未启用。 |
| 4 · Share 与 Streams 操作 | 待开始 | 分批交付下方的组管理功能。位点操作核对目标组状态及逐分区结果，DLQ 和拓扑展示分别验证已启用和未配置的情况。 |
| 5 · 其他管理能力 | 待排期 | 从下方清单按实际需求选取。选定单项后记录其验收条件、所需权限和测试环境，再开始实现。 |

### 阶段 1 的迁移入口

| 已发现的调用点 | 适配时要验证的行为 |
| --- | --- |
| [KafkaConsole.scala](../../src/main/scala/kafka/console/KafkaConsole.scala)、[KafkaConfigConsole.scala](../../src/main/scala/kafka/console/KafkaConfigConsole.scala) | 清理旧 ZooKeeper 类型和遗留 SCRAM 路径，核对调用方；使用 KRaft 支持的 Admin 接口回归用户查询、创建、更新和删除。 |
| [TopicConsole.scala](../../src/main/scala/kafka/console/TopicConsole.scala)、[OperationConsole.scala](../../src/main/scala/kafka/console/OperationConsole.scala) | 旧代码依赖 Scala 版 `kafka.admin.ReassignPartitionsCommand`。分别核对方案生成、提交、取消、限流以及带日志目录的副本移动，保留现有重分配 JSON 的语义。 |
| [BrokerApiVersion.scala](../../src/main/scala/kafka/console/BrokerApiVersion.scala)、[BrokerVersion.scala](../../src/main/scala/kafka/console/BrokerVersion.scala) | 当前探测使用底层网络类，版本推测表止于 3.8。适配节点协议范围查询；页面应明确区分协商得到的 API 范围、特性级别和推测的软件版本。 |
| [ConsumerConsole.scala](../../src/main/scala/kafka/console/ConsumerConsole.scala)、[ConfigConsole.scala](../../src/main/scala/kafka/console/ConfigConsole.scala) 及 Java 服务和 VO | 按 4.4 签名核对消费组状态、配置资源、配额常量与 Kafka 内部包引用。先保持现有 HTTP 返回字段，再增加新组类型专属字段。 |

### 阶段 1 验证结果

- Maven 通过配置的仓库解析标准构件。直接依赖为 `kafka-clients`、`kafka-metadata` 和 `kafka-server-common`，分别用于客户端操作、机架感知的副本分配和公共配置及版本定义。`mvn dependency:tree "-Dincludes=org.apache.kafka:*,org.scala-lang:*,org.apache.zookeeper:*"` 显示全部 6 个 Kafka 模块均为 4.4.0，Scala 运行库为 2.13.18，依赖树不含 ZooKeeper。
- JDK 17 下完成干净编译和测试编译。以下命令使用内存 H2，运行 5 个测试类，共 10 项通过。其中 4 项[重分配回归测试](../../src/test/java/kafka/console/ReplicaReassignmentsTest.java)覆盖 Topic 限流与 Broker 速率隔离、取消操作的部分失败、各分区副本数保留，以及部分分区失败时的目录移动。

  ```powershell
  mvn clean test "-Dtest=ReplicaReassignmentsTest,ContextSetFilterTest,GlobalExceptionHandlerTest,DataInitTest,KafkaConsoleUiApplicationTests" "-Dspring.datasource.url=jdbc:h2:mem:kafka44;DB_CLOSE_DELAY=-1"
  ```

- `npm --prefix ui run build` 通过 TypeScript 检查和 Vite 生产构建，Vite 对主 JS 包给出大小提示。实际集群权限、跨 Broker 迁移、跨集群同步和打包后运行列入阶段 2。

阶段 2 回归覆盖集群切换、Topic 创建和配置、消息收发与查询、消费组位点重置、ACL/SCRAM、配额及副本运维。单节点可验证大多数读写流程；跨 Broker 重分配与跨集群位点同步分别使用多 Broker 和两个集群验证，单独记录结果。

## 新功能清单

| 归属 | 功能与关键边界 |
| --- | --- |
| 阶段 3 · 诊断 | 组列表按类型和状态筛选；Consumer 组展示当前与目标分配、成员 epoch；Share 组展示成员和分区起始位点；Streams 组展示活跃、备用及预热任务。 |
| 阶段 4 · Share Group | 组级配置、位点重置、按 Topic 删除位点、删除空组；从普通消费组或文件初始化位点。配置 DLQ、跳转死信消息，检查 `share.version=2`，区分来源元数据与可选的原消息。 |
| 阶段 4 · Streams Group | 查询和变更分区位点、删除组、展示静态成员、设置组级分配器。通过 `describeStreamsGroups` 请求可读拓扑，展示 Broker 插件和客户端上报状态。 |
| 阶段 5 · 集群运维 | Controller API 版本明细、动态仲裁 Voter 增减、退役 Broker 注销、Controller 注销，以及特性级别更新。Controller 注销单独检查 `metadata.version ≥ 4.4-IV2`。 |
| 阶段 5 · 存储与事务 | 磁盘容量和副本目录、目录停止接收新副本的状态、ELR、分层存储上传位点及延迟配置；事务和活跃生产者查询、长事务终止。 |
| 阶段 5 · 配置与安全 | 客户端遥测订阅配置、ACL 主机 CIDR 校验及版本提示（`4.4-IV1` 起）、Delegation Token 管理，以及普通消费组成员移除和指定分区已提交位点删除。 |

## 进度记录

| 日期 | 阶段 | 已完成与验证结果 | 下一步 |
| --- | --- | --- | --- |
| 2026-11-28 | 0 | 已核对 POM、现有打包依赖、前后端调用点及目标源码。当前成果为协作约定与本计划；4.4 编译、打包和集群回归均待执行。 | 从阶段 1 开始，确认 4.4.0 依赖解析结果，按编译错误逐项适配。 |
| 2026-11-29 | 1 | 完成 Kafka 4.4.0 依赖与编译迁移，适配副本重分配、Broker API 探测、普通消费组位点、配额及 SCRAM。依赖树、定向后端测试和前端构建通过。 | 进入阶段 2，先在本机 4.4.0 集群核对节点和 Topic 列表，再回归读写操作和发行包。 |

后续每完成一个可验证的工作项，更新阶段状态并补一行进度，写明实际执行的验证、结果与尚待处理的问题。
