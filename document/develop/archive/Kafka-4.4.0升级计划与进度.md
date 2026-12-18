# Kafka 4.4.0 升级计划与开发进度

> **历史归档**　Kafka 4.4.0 升级（阶段 0 至 5）与 1.3.0 发布前回归已完成。后续迭代请见[演进规划与进度](../演进规划与进度.md)。

**阶段 0 至 5 的开发计划项已完成。** [1.3.0 发布前回归](#130-发布前回归)仍有一项环境限制，Windows 原生 Kafka Broker 删除 Topic 后可能退出。

阶段 5 已完成 Controller API 版本明细、Broker 磁盘容量与副本日志目录、事务与活跃生产者查询、长事务排查与终止、Topic 分区 ELR 展示、分层存储上传位点查询与上传延迟配置、ACL 主机 CIDR 校验及版本提示、普通消费组成员移除、按分区删除已提交位点、客户端遥测订阅配置、Delegation Token 查询、申请、续期与主动失效、集群特性级别更新预检与确认升级、动态仲裁 Voter 增减、退役 Broker 注销，以及 Controller 注销。

目标是让管理台直接使用 Kafka 4.4.0 客户端，完成现有功能适配后，再逐步开放 4.4 集群的管理能力。项目采用一套 Kafka 依赖，迁移时直接替换 3.5.0。现有接口与用户数据按原有用途回归验证。每个新增功能可独立交付。

## 基线

- 升级前使用 Java 17、Scala 2.13.6 和 Kafka 3.5.0。阶段 1 完成后，[pom.xml](../../../pom.xml) 使用 Java 17、Scala 2.13.18 和 Kafka 4.4.0。
- 目标源码的 `gradle.properties` 声明 `version=4.4.0`。核对 API 时从该源码树的 `clients/src/main/java/org/apache/kafka/clients/admin/Admin.java`、`clients/src/main/resources/common/message/` 和 `docs/getting-started/upgrade.md` 入手。
- 当前已有 Broker API 版本明细、普通消费组成员和位点、Topic/Broker 配置、副本重分配、ACL/SCRAM、配额和消息操作。新增功能应优先扩展对应页面。

## 阶段与验收

| 阶段 | 状态 | 交付和完成条件 |
| --- | --- | --- |
| 0 · 准备 | 已完成 | 核对当前依赖与目标源码，记录迁移入口、功能清单、验收条件，建立仓库协作约定。 |
| 1 · 依赖与编译迁移 | 已完成 | 已核对 Maven 依赖树，完成生产与测试代码的干净编译。构件来源和定向验证结果见下文。 |
| 2 · 原有功能回归与打包 | 已完成回归，有一项环境限制 | 在 4.4.0 KRaft 集群验证现有读写流程、权限、多 Broker 重分配与跨集群位点同步。从 ZIP 启动并验证页面与内嵌依赖。Windows 删除 Topic 的限制见下文。 |
| 3 · 集群能力与组只读视图 | 已完成 | 已从发行包验证集群特性与仲裁、四类组的查询与详情，以及空组、Kafka 权限不足和特性关闭时的结果。 |
| 4 · Share 与 Streams 操作 | 已完成 | Share 组配置、位点初始化与重置、按 Topic 删除位点、空组删除和 DLQ 已验收。Streams 组已验收分区位点查询与重置、空组删除、静态成员、组级分配器及可读拓扑。 |
| 5 · 其他管理能力 | 已完成 | 集群页可预检特性级别更新，预检通过后确认升级并回读生效级别，在 Broker 节点列表查看在线与已隔离（离线）状态并核对副本后注销退役 Broker，在 KRaft 仲裁面板查看成员目录 ID 与监听地址、在线增减动态仲裁 Voter 并注销退役 Controller（要求 `metadata.version ≥ 4.4-IV2`），按 Controller 查看 API 兼容性，按 Broker 查询磁盘容量、日志目录和本地副本，也可查看事务、排查和终止长事务、管理客户端遥测订阅。从事务详情或 Topic 分区详情可查询活跃生产者。Topic 分区详情可查看 ISR、ELR、最近已知 ELR 和分层存储上传位点，属性配置可设置上传延迟。ACL 授权支持 IPv4 和 IPv6 网段，按集群生效版本校验。Acl 页支持查询、申请和续期 Delegation Token，也可使令牌立即失效或在指定时长后失效。Classic 和 Consumer 组支持单独移除静态成员、移除全部成员和按分区删除已提交位点。 |

### 阶段 1 的迁移入口

| 已发现的调用点 | 适配时要验证的行为 |
| --- | --- |
| [KafkaConsole.scala](../../../src/main/scala/kafka/console/KafkaConsole.scala)、[KafkaConfigConsole.scala](../../../src/main/scala/kafka/console/KafkaConfigConsole.scala) | 清理旧 ZooKeeper 类型和遗留 SCRAM 路径，核对调用方；使用 KRaft 支持的 Admin 接口回归用户查询、创建、更新和删除。 |
| [TopicConsole.scala](../../../src/main/scala/kafka/console/TopicConsole.scala)、[OperationConsole.scala](../../../src/main/scala/kafka/console/OperationConsole.scala) | 旧代码依赖 Scala 版 `kafka.admin.ReassignPartitionsCommand`。分别核对方案生成、提交、取消、限流以及带日志目录的副本移动，保留现有重分配 JSON 的语义。 |
| [BrokerApiVersion.scala](../../../src/main/scala/kafka/console/BrokerApiVersion.scala)、[BrokerVersion.scala](../../../src/main/scala/kafka/console/BrokerVersion.scala) | 当前探测使用底层网络类，版本推测表止于 3.8。适配节点协议范围查询；页面应明确区分协商得到的 API 范围、特性级别和推测的软件版本。 |
| [ConsumerConsole.scala](../../../src/main/scala/kafka/console/ConsumerConsole.scala)、[ConfigConsole.scala](../../../src/main/scala/kafka/console/ConfigConsole.scala) 及 Java 服务和 VO | 按 4.4 签名核对消费组状态、配置资源、配额常量与 Kafka 内部包引用。先保持现有 HTTP 返回字段，再增加新组类型专属字段。 |

### 阶段 1 验证结果

- Maven 通过配置的仓库解析标准构件。直接依赖为 `kafka-clients`、`kafka-metadata` 和 `kafka-server-common`，分别用于客户端操作、机架感知的副本分配和公共配置及版本定义。`mvn dependency:tree "-Dincludes=org.apache.kafka:*,org.scala-lang:*,org.apache.zookeeper:*"` 显示全部 6 个 Kafka 模块均为 4.4.0，Scala 运行库为 2.13.18，依赖树不含 ZooKeeper。
- JDK 17 下完成干净编译和测试编译。以下命令使用内存 H2，运行 5 个测试类，共 10 项通过。其中 4 项[重分配回归测试](../../../src/test/java/kafka/console/ReplicaReassignmentsTest.java)覆盖 Topic 限流与 Broker 速率隔离、取消操作的部分失败、各分区副本数保留，以及部分分区失败时的目录移动。

  ```powershell
  mvn clean test "-Dtest=ReplicaReassignmentsTest,ContextSetFilterTest,GlobalExceptionHandlerTest,DataInitTest,KafkaConsoleUiApplicationTests" "-Dspring.datasource.url=jdbc:h2:mem:kafka44;DB_CLOSE_DELAY=-1"
  ```

- `npm --prefix ui run build` 通过 TypeScript 检查和 Vite 生产构建，Vite 对主 JS 包给出大小提示。实际集群权限、跨 Broker 迁移、跨集群同步和打包后运行列入阶段 2。

### 阶段 2 验证结果

| 环境 | 已核对的结果 |
| --- | --- |
| JDK 17 和内存 H2 | 下方命令运行 6 个测试类，12 项通过。前端通过 TypeScript 检查和 Vite 构建，生成可执行 JAR、ZIP 和 tar.gz。解开 ZIP，确认 JAR 内有首页及 6 个版本为 4.4.0 的 Kafka 模块。 |
| 单 Broker KRaft | 集群接口返回一个节点，首页根据协议范围推测版本为 4.4。创建并列出 Topic，设置、查询、移除配置覆盖项，发送消息并按分区位点读回 key、正文和 header。普通组位点先重置到末尾 1，再重置到开头 0。查询和删除组、查看副本分配及生成方案均成功。 |
| 双 Broker KRaft、SCRAM 和 ACL | 创建、查询和移除配额、SCRAM 凭据及 ACL，提交跨 Broker 重分配，将分区从单副本扩至双副本，核对实际副本顺序和进行中任务清空。同一地址改用错误凭据后访问失败，恢复正确凭据后重新读到两个节点。 |
| 两个独立 KRaft 集群 | 在源和目标设置同名 Topic 和消费组，执行起始位点对齐检查。源组提交到 1，目标组保持在 0。通过管理台同步后重新查询目标组，已提交位点为 1。 |
| 发行包登录和权限 | 使用 ZIP 的启动脚本和独立测试 H2。从新浏览器登录，首页显示实际 Broker 数据，九个业务路由均可加载。关闭认证后，首次进入首页及从登录页返回均能看到 Broker 数据。未登录访问集群接口返回 401，无用户管理权限的账号访问角色管理接口返回 403。开启集群数据权限后，无集群分配的角色无法取得默认集群，仅分配一个集群的角色获得该集群，且连接属性已隐藏。 |

```powershell
mvn -B -Pdeploy package "-Dtest=ClientCacheKeyTest,ReplicaReassignmentsTest,ContextSetFilterTest,GlobalExceptionHandlerTest,DataInitTest,KafkaConsoleUiApplicationTests" "-Dspring.datasource.url=jdbc:h2:mem:stage2;DB_CLOSE_DELAY=-1"
```

**回归中修复的问题。** 客户端缓存原先只按 Broker 地址复用连接。现在使用管理台集群 ID、连接参数及本次操作的配置快照区分连接，认证信息变更后会创建新客户端。首次登录时，页面会等认证和默认集群选择完成后再加载业务数据。默认集群选择与集群列表共用角色范围和连接属性可见性规则。

### 1.3.0 发布前回归

2026-12-13 从独立构建目录验收。本次重跑全量自动化测试，并从发行包抽查以下流程。多 Broker 重分配、跨集群同步、SASL/ACL 和实际仲裁变更沿用各阶段的专项记录。

| 范围 | 结果 |
| --- | --- |
| 构建与发行包 | Node.js 24.13.0 下执行 `npm ci` 和 `npm run build`，类型检查和生产构建通过。Vite 提示主 JS 包约 1.65 MB。JDK 17.0.12 和内存 H2 下，27 个测试类共 185 项通过，0 失败、0 错误、0 跳过。ZIP 与 tar.gz 内文件逐一比对一致，JAR 内 6 个 Kafka 模块均为 4.4.0，26 个前端文件与本次构建一致。 |
| ZIP 启动与权限 | 用 `bin/start.ps1` 启动。浏览器登录后九个业务页面可加载，首页显示 Broker 的 77 项可用 API 和 2 项不可用 API。未登录访问集群返回 401，普通管理员查询注销操作所需的 Controller 列表返回 403。在线 Broker 注销、活跃 Controller 注销和移除最后一个 Voter 均在预览时被拦截。 |
| 消息与消费组 | 页面留空属性创建 Topic。另一个 Topic 通过接口从 1 个分区扩至 2 个，核对副本、ISR、ELR、目录和消息 Key、中文正文及 Header。创建 Classic 与 Consumer 组，重置 Consumer 位点，核对 CSV 预览后初始化 Share 组。批量重置时有效分区成功、缺失 Topic 单独失败，源组位点保持不变。已核对事务空列表、活跃生产者以及遥测订阅创建、回读和删除。 |
| Linux 启动脚本 | 按 README 执行 `sh bin/start.sh` 时，`dash` 将 Bash 的算术比较解析为重定向，报 `cannot open 17`，导致最低版本检查失效。改用 POSIX 整数比较后重新组装发行包，只有 [bin/start.sh](../../../bin/start.sh) 变化。在 `sh` 和 Bash 下模拟 Java 8、11、16 以及无法解析的版本，均被拦截。 |

**删除 Topic 的对照结果。** 每次使用独立的 Kafka 4.4.0 单节点 KRaft 集群。先在单分区单副本 Topic 写入一条消息，再提交删除并观察 Broker 是否持续可用。

- **Windows 11 原生 Broker 未通过。** 管理台 `DELETE /topic` 返回 HTTP 200、业务码 0。随后 Broker 将分区目录重命名为 `*-delete` 时抛出 `AccessDeniedException`，唯一日志目录被标记为故障，进程退出。原样重启时重命名为 `*-stray` 再次失败。另一套集群仅使用 Kafka 原生命令行，`TopicCommand --delete` 退出码为 0，Broker 同样报错并以 1 退出。该现象可独立于管理台复现。
- **恢复核对。** 在第一个临时 Broker 停机后，仅隔离本轮已删除 Topic 的测试分区目录。重启后，原集群 ID、保留 Topic 的两个分区、原消息及 Consumer 和 Share 位点均可读回，新消息也能写入和读取。
- **Linux 对照通过。** 在隔离的 Linux 容器内使用 JRE 17、tar.gz 发行包和独立文件 H2。删除后管理台和 Kafka 命令行均只能查到保留的业务 Topic，Broker 持续可读，待删除分区目录约一分钟后清理完成。重启 Broker 和管理台，取消启动时注入的集群地址后仍可登录并从 H2 读取原集群，保留的消息可读，新消息可写入并读回。

**发布注意事项。** 在原生 Windows Broker 上避免对重要数据执行 Topic 删除。收到成功答复后仍需核对 Broker 日志、剩余 Topic 的读写和重启结果。待 Broker 版本或运行环境变化后，再用独立数据目录复测。

### 阶段 3 实现与验证

| 入口 | 可读取的信息 |
| --- | --- |
| 集群页 · 集群特性版本 | `describeFeatures` 返回的集群生效级别、生效 Epoch 和响应节点支持范围。缺失的范围显示为“未报告”。 |
| 集群页 · KRaft 元数据仲裁 | `describeMetadataQuorum` 返回的 Leader ID、Leader Epoch、高水位，以及 Voter 和 Observer 的日志末端、最近拉取与追平时间。两个面板可以独立刷新和报告错误。 |
| 消费组页 · 查询与成员 | 按组 ID、类型、状态查询。Classic、Consumer、Share、Streams 按类型批量描述。组内没有成员时数量为 0，个别组读取失败时在该行显示原因。 |
| Consumer、Share 与 Streams 详情 | Consumer 显示成员 Epoch 和当前、目标分区。Share 显示成员分配与分区起始位点。Streams 按当前、目标分配分别展示活跃、备用、预热任务。成员与位点查询沿用 `group:client` 和 `group:consumer-detail` 权限。 |

使用独立数据目录和 Kafka 4.4.0 客户端创建四种活跃组及一个空组。已读回 Consumer 的当前与目标分配、Share 的分区起始位点、Streams 的活跃任务，并验证精确组 ID、类型及状态组合筛选。在受限 Kafka 账号下，仲裁、组成员和 Share 位点查询返回授权失败。Kafka 可能按 ACL 过滤组列表，页面的空结果表示没有可见的匹配组。

在第二个集群上关闭 `group.version`、`share.version` 和 `streams.version`，按对应类型筛选时均显示特性未启用。浏览器验证了仲裁和特性面板、消费组搜索、Consumer 成员弹窗、Share 位点和 Streams 任务。实测 Streams 拓扑产生了活跃任务，非空备用和预热任务的映射由[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/DiagnosticsServiceTest.java)覆盖。

以下命令通过前端类型检查、Vite 构建、15 项定向后端测试和发行包构建。

```powershell
mvn -B -Pdeploy package "-Dtest=DiagnosticsServiceTest,ClientCacheKeyTest,ReplicaReassignmentsTest,ContextSetFilterTest,GlobalExceptionHandlerTest,DataInitTest,KafkaConsoleUiApplicationTests" "-Dspring.datasource.url=jdbc:h2:mem:stage3;DB_CLOSE_DELAY=-1"
```

### 阶段 4 第一批 · Share 组配置与位点重置

- 在消费组列表的 Share 行打开“组配置”，可查看 Broker 返回的 `share.*` 配置、有效值和来源。编辑单项使用增量 SET，恢复默认使用 DELETE 移除该项的组级覆盖。
- 在“分区起始位点”填写需要重置的已有分区及目标值，确认后提交。后端在写入前重新查询组状态，只允许 Empty 组。目标位点以十进制字符串传输，支持从 0 到 64 位有符号整数最大值。页面逐分区显示结果并重新读取实际位点。
- 启用认证时，新建库的两个内置管理员角色包含本批权限。已有库可通过 `auth.reload-permission=true` 加载新权限定义，再在角色管理中显式分配。查看配置需要 `group:share-config`，修改和恢复配置另需 `group:share-config:edit`。打开位点页面沿用 `group:consumer-detail`，提交重置另需 `group:share-offset:reset`。
- 使用阶段 3 的 H2 表结构、用户与角色种子数据及一条既有集群记录启动发行 JAR。验证原账号登录和读取原集群，未授权读取或修改配置、重置位点均返回 403。授权后在独立 Kafka 4.4.0 KRaft 集群设置并恢复 `share.auto.offset.reset`，验证活跃组拒绝重置、空组双分区成功，以及同批有效和无效 Topic 的逐分区结果。通过浏览器实际保存、恢复配置、确认重置并读回位点。
- `mvn -B -Pdeploy package` 配合内存 H2 和阶段 3 的定向测试集合，增加 [ShareGroupServiceTest](../../../src/test/java/com/xuxd/kafka/console/service/ShareGroupServiceTest.java) 后共 18 项通过。前端类型检查、Vite 构建、ZIP 与 tar.gz 打包通过。

### 阶段 4 第二批 · 按 Topic 删除 Share 位点与删除空组

- 在 Share 组的“分区起始位点”中可选择多个 Topic。确认框列出组名和选中的 Topic，删除范围是这些 Topic 在该组的全部分区位点。页面逐 Topic 显示 Kafka 返回的结果，并重新查询实际位点。组列表的“删除空组”另行确认，删除范围是整个组及其全部位点。
- 两个操作提交前均通过当前集群的 Admin 重新查询 Share 组并检查 Empty 状态。删除位点需要新增的 `group:share-offset:delete` 权限，打开位点页面沿用 `group:consumer-detail`。删除空组沿用已有的 `group:del`。已有库可设置 `auth.reload-permission=true` 加载新定义，再在角色管理中分配位点删除权限。
- 在独立 Kafka 4.4.0 KRaft 实例和内存 H2 上，以第一批的权限定义、既有账号、角色和集群记录启动发行 JAR。原账号可以查询该集群，缺少对应权限时两个删除接口均返回 403。授权后，两项操作均拒绝活跃组。成员退出后，在同一批中提交一个含两个分区的 Topic 和一个不存在的 Topic，分别返回成功和失败。重新查询仅剩另一个 Topic 的位点 3。删除空组后按组 ID 再查，结果为空。
- 浏览器核对了 Topic 多选、删除范围提示和两个确认框的取消操作。实际删除及回读通过发行 JAR 的 HTTP 接口验证。前端通过 TypeScript 检查与 Vite 生产构建，Maven 生成可执行 JAR、ZIP 和 tar.gz。8 个测试类共 22 项通过，其中 [ShareGroupServiceTest](../../../src/test/java/com/xuxd/kafka/console/service/ShareGroupServiceTest.java) 新增 4 项，覆盖无效或重复 Topic、活跃组、部分成功和空组检查后有成员加入时的 Broker 拒绝。

### 阶段 4 第三批 · 从普通消费组或 CSV 初始化 Share 位点

- 在消费组页打开“初始化 Share 位点”，输入新组或已有空 Share 组的 ID。可直接输入源消费组 ID，也可从页面已加载的普通消费组中选择。本地匹配最多显示 20 个候选，点击“预览位点”后读取指定组的已提交位点。预览和写入之间源组可继续提交，确认时写入页面显示的快照。
- 选择“CSV 文件”后可下载三列模板，弹窗同时展示两种格式的示例。CSV 使用 UTF-8 编码且无表头，同一文件不能混用两种格式。三列格式为 `topic,partition,offset`。四列格式为 `group,topic,partition,offset`，仅导入组 ID 与目标匹配的记录。预览校验列数、重复分区和数字范围，位点以十进制字符串传输。
- 确认后，Kafka 可创建新的目标组。已有 Share 组须处于 Empty 状态，写入范围是预览中的分区。页面逐分区展示结果。从普通组读取需要 `group:consumer-detail`，初始化需要 `group:share-offset:initialize`。已有库可用 `auth.reload-permission=true` 加载权限定义，再给角色分配新权限。
- 在独立 Kafka 4.4.0 单节点和内存 H2 上，以前一批的用户、角色、权限和一条既有集群记录启动发行 JAR。旧角色调用 CSV 预览和写入均返回 403。授权后，从普通组复制两个分区位点 2、4 到新 Share 组并读回。再导入含其他组、有效分区和缺失 Topic 的四列 CSV，有效分区写入 3，缺失 Topic 返回失败。回读目标组得到 2、3，源组仍为 2、4。目标组有活跃成员后，初始化请求被拒绝。
- 浏览器验证了两种来源的预览、取消确认，以及从 CSV 写入新组。写入后页面显示成功，接口读回该分区位点为 2。JDK 17 下 8 个测试类共 26 项通过。前端 TypeScript 检查、Vite 构建及 JAR、ZIP、tar.gz 打包通过。

### 阶段 4 第四批 · Share 死信队列

- 在消费组页打开 Share 组的“组配置”，可设置死信 Topic 和是否复制原消息的 Key 与消息体，也可恢复默认。读取、修改和恢复 DLQ 配置都会检查当前集群已生效的 `share.version`，要求级别至少为 2。集群未报告生效级别时会给出提示。常规 Share 配置仍可独立读取。
- 死信 Topic 名称须符合集群设置的前缀，默认是 `dlq.`。手动创建的 Topic 须设置 `errors.deadletterqueue.group.enable=true`。也可使用集群已开启的 `errors.deadletterqueue.auto.create.topics.enable` 自动创建。组配置操作仅更新该组。
- “查看死信消息”打开时间查询，预填死信 Topic 和来源组的 `__dlq.errors.group` 消息头，默认检索最近一小时。可调整时间范围和检索条数。详情从该条记录读取来源组、Topic、分区、位点及可选的投递次数和错误信息。原消息内容按死信实际携带的 Key 和消息体展示。
- 配置读写沿用 `group:share-config` 和 `group:share-config:edit`，消息查询与详情沿用 `message:search-time` 和 `message:detail`。在内存 H2 上验证了只读角色可读配置，修改配置及查询消息详情均返回 403。
- 使用两个独立 Kafka 4.4.0 单节点实例验证。级别 1 可读常规 Share 配置，拒绝 DLQ 查询、设置和恢复。级别 2 上让两个组拒绝同一条源消息并共用一个死信 Topic。按来源组检索各返回一条记录，其中一条只有来源元数据，另一条包含原 Key 和消息体。JDK 17 下 8 个定向测试类共 27 项通过，前端类型检查、Vite 构建和 JAR、ZIP、tar.gz 打包通过。
- 在发行 JAR 的页面上保存死信 Topic，分别从两个组跳转到消息查询，打开详情核对来源和消息内容。浏览器账号未分配 Topic 分区详情权限，仍可按全部分区查询。通过 HTTP 移除 Topic 和复制选项的组级覆盖。

### 阶段 4 第五批 · Streams 组分区已提交位点

- 消费组页中，Streams 行的“分区已提交位点”按 Topic 和分区展示稳定提交的位点。查询沿用 `group:consumer-detail`。具有 `group:streams-offset:reset` 权限的用户可填写目标位点，确认后仅重置填写的分区。位点以十进制字符串传输。
- 读取和写入均先通过当前集群的 `describeStreamsGroups` 确认组类型。写入前检查 Empty 状态，按分区读取 `alterStreamsGroupOffsets` 的结果，页面随后回读已提交位点。新建库的内置管理员角色包含写入权限，已有库可用 `auth.reload-permission=true` 加载定义，再在角色管理中授权。
- 使用发行 JAR、独立 Kafka 4.4.0 单节点、Streams 应用和内存 H2 验证。保留上一批的用户、角色及测试集群记录，旧角色可读取活跃组两个分区的位点 5、5，写入返回 403。授权后，写入仍被活跃组状态检查拒绝。停止应用后将位点改为 2、4，再提交一个有效分区和一个缺失 Topic，两者分别成功和失败，回读为 3、4。
- 在浏览器中填写分区 0 的目标位点 5，取消确认后仍读到 3、4。再次提交并确认后，页面显示分区 0 成功，表格和接口均读回 5、4。仅有查询权限的账号可查看相同位点，页面隐藏重置按钮。
- JDK 17 下 9 个定向测试类共 31 项通过。[StreamsGroupServiceTest](../../../src/test/java/com/xuxd/kafka/console/service/StreamsGroupServiceTest.java) 覆盖组类型检查、活跃组读写、64 位位点精度和部分成功。前端类型检查、Vite 生产构建和 JAR、ZIP、tar.gz 打包通过。

### 阶段 4 第六批 · Streams 空组删除与静态成员

- 消费组列表仅在 Streams 组处于 `Empty` 且用户有 `group:del` 权限时显示“删除空组”。确认框列出组 ID，并提示会删除该组的全部位点。提交后刷新列表。
- 后端使用当前集群的 `describeStreamsGroups` 再次检查组类型和状态，再调用 `deleteStreamsGroups` 并等候该组的删除结果。若在两次请求之间有成员加入，页面显示 Broker 返回的失败原因。沿用已有删除权限及成员详情的 `group:client` 权限。
- 在独立 Kafka 4.4.0 单节点、内存 H2 和发行 JAR 上，将单线程 Streams 应用的 `group.instance.id` 设为 `static-check`。组稳定后，成员接口和浏览器均显示 Kafka 上报的实例 ID `static-check-1`。应用正常关闭后一度为 `Reconciling`，仍有 1 个成员，此时删除请求被拒绝。会话过期后读到 `Empty`，成员列表为空，两个分区的已提交位点均为 5。
- 无删除权限的账号调用删除接口返回 403，在空组页面也看不到删除按钮。授权账号在确认框取消后仍读到两个位点，再次确认后列表自动刷新，按组 ID 回查为空，位点查询也返回组不存在。JDK 17 下 9 个定向测试类共 32 项通过，包括空组检查后成员重新加入时的 Broker 拒绝。前端类型检查、Vite 构建和 JAR、ZIP、tar.gz 打包通过。

### 阶段 4 第七批 · Streams 组级分配器

- 消费组页中，Streams 行的“分配器配置”显示 `describeConfigs` 返回的 `streams.assignor.name` 值和来源，以及 `describeStreamsGroups` 返回的下次分配使用的短名。后者由协调者报告，缺失时显示“协调者未报告”。
- 可以为活跃组设置 Broker 已注册的分配器短名。保存使用增量 SET，恢复默认使用 DELETE 移除当前组的覆盖值。两者都只操作 `streams.assignor.name`。Broker 从 `group.streams.assignors` 的第一项取得默认分配器。修改配置后，组在下一次任务分配时使用新的选择。
- 查看需要 `group:streams-config`，保存和恢复默认另需 `group:streams-config:edit`。新建库的两个内置管理员角色均包含这两项权限。已有库可通过 `auth.reload-permission=true` 载入权限定义，再在角色管理中授权。
- 在独立 Kafka 4.4.0 单节点注册两个可记录实际调用的测试分配器。首次分配调用 `fixture-default`。在浏览器保存 `fixture-second` 后，配置来源变为 `DYNAMIC_GROUP_CONFIG`，协调者报告下次使用新短名，此时没有新增分配调用。第二个成员加入后实际调用 `fixture-second`。在页面取消恢复后仍有组级覆盖，确认恢复后回读默认值；第二个成员退出时实际调用 `fixture-default`。两个分区的已提交位点均保持为 5。
- 使用上一批的用户、角色、权限和一条集群记录，在内存 H2 上启动发行 JAR。原账号可登录并访问原集群，未授权时三个接口均返回 403。只读角色可以查看配置，页面隐藏编辑表单，直接保存和恢复均返回 403。授权后在页面提交未注册的短名，页面显示 Broker 返回的原因及已注册名称，回读仍为原值。
- JDK 17 下 9 个定向测试类共 34 项通过。前端通过 TypeScript 检查和 Vite 生产构建，已生成可执行 JAR、ZIP 和 tar.gz。
- 全量打包回归中修复了 Topic 和消费组服务测试对 HTTP 集群上下文的依赖。配额测试使用模拟 Admin 核对查询条件、变更对象和速率值。使用 JDK 17 和内存 H2 执行 `mvn clean package`，13 个测试类共 40 项全部通过，耗时 26.4 秒。

### 阶段 4 第八批 · Streams 可读拓扑

- 在消费组页打开 Streams 组的“成员与拓扑”，展开“可读拓扑”时才调用 `describeStreamsGroups` 并设置 `includeTopologyDescription(true)`。可以单独刷新拓扑。查询沿用成员详情的 `group:client` 权限和当前集群连接。
- 页面按子拓扑和全局状态存储展示 Source、Processor、Sink、关联 Topic、状态存储及上下游节点。Broker 返回 `NOT_STORED` 时，页面提示核对 Broker 插件和客户端上报配置。返回 `ERROR` 时提示查看 Broker 日志。两种情况下均可继续查看成员和任务。
- 在独立 Kafka 4.4.0 KRaft 集群使用三个活跃 Streams 组验证发行 JAR。浏览器能看到已上报拓扑的输入 Topic、过滤节点和输出 Topic。关闭第二组的客户端上报后，页面显示未存储。让测试插件读取第三组时返回失败，页面显示读取失败。三个组均可查看活跃任务。已核对展开前的拓扑请求数为零、展开时查询及手动刷新。内存 H2 中缺少 `group:client` 的角色直接调用拓扑接口返回 403。
- 在另一独立实例上保留 Broker 默认配置，不安装拓扑插件。开启上报的客户端取得活跃任务，发行 JAR 的拓扑接口返回 `NOT_STORED`。
- JDK 17 和内存 H2 下全量 45 项测试通过。[诊断服务测试](../../../src/test/java/com/xuxd/kafka/console/service/DiagnosticsServiceTest.java)覆盖全局状态存储、动态输出 Topic、节点连接和拓扑状态映射。前端类型检查、Vite 生产构建及 JAR、ZIP、tar.gz 打包通过。

### 阶段 5 第一批 · Controller API 版本明细

- 使用当前集群的连接和认证配置。通过 Broker 查询 KRaft 仲裁端点，也可在此集群的连接属性中指定 `bootstrap.controllers`。Controller 连接需与所选集群 ID 一致。
- 在集群页展开“Controller API 版本明细”后才发起请求。按 ID 列出 Controller 的监听地址、可用 API 数及明细。详情可按名称或编号搜索、筛选不可用 API。单个节点读取失败时，其所在行显示错误。
- 沿用集群诊断的管理台访问范围。在 Kafka 层，自动发现调用的 `DescribeQuorum` 需要集群级 `DESCRIBE`，直连 Controller 的 `DescribeCluster` 需要集群级 `ALTER`。两个监听器均使用所选集群的客户端认证配置。
- 使用发行 JAR、内存 H2、三个启用 SASL/ACL 的 Kafka 4.4.0 KRaft 节点验证。每个 Controller 端口报告 42 项 API，同节点的 Broker 端口报告 77 项，逐个 API 的编号和版本范围均与 Kafka 自带工具一致。已验证自动发现、显式指定 Controller 地址、页面按需加载、搜索、筛选和刷新。仅有集群 `DESCRIBE` 的账号可以查看仲裁，查询 Controller 列表时收到缺少 `ALTER` 的提示。停掉一个非 Leader 节点后，其所在行返回超时，其他两行仍读到完整范围。
- 另起单节点静态仲裁集群，自动发现和显式指定地址均读到该节点的 API 范围。将三节点集群的 `bootstrap.controllers` 指向这个独立集群时，管理台提示集群 ID 不匹配并终止查询。
- JDK 17 和内存 H2 下 51 项后端测试通过。前端通过 TypeScript 检查和 Vite 生产构建，已生成 JAR、ZIP 和 tar.gz。

### 阶段 5 第二批 · Broker 磁盘容量和副本日志目录

- 在“集群 → Broker 节点”点击“磁盘与副本”后，管理台通过 `GET /diagnostics/broker-log-dirs?brokerId=…` 调用当前集群的 `Admin.describeLogDirs`。仅查询所选 Broker，沿用其认证、超时和连接缓存。目录筛选、Topic 搜索和按本地大小排序在浏览器中完成。
- 每个目录列出所在磁盘的总容量、可用空间和可用比例。多个目录可共用一个卷，容量按卷展示，副本大小按目录内的本地日志统计。副本明细显示 Topic、分区、路径、大小、位点差和当前副本或迁移目标。容量和位点差缺失时显示“未报告”。单个目录离线时其他目录仍可查询。
- 管理台权限为 `cluster:log-dirs`，Kafka 需要集群级 `DESCRIBE`。新建库的两个管理员角色均有此权限。已有库通过 `auth.reload-permission=true` 加载新定义，在角色管理中勾选“集群 → 磁盘与副本”并重新登录。
- 用上一版权限及角色、既有用户和集群记录初始化独立内存 H2。原用户可登录并读取集群，授权前页面隐藏入口且直接请求返回 403。给角色授权后可查看空目录和已有副本。切换到缺少 Kafka 权限的连接时提示需要 `DESCRIBE`。
- 发行 JAR 连接启用 SASL 和 ACL 的 Kafka 4.4.0 临时集群。两个日志目录的磁盘总容量与系统读数一致，可用空间与同期读数相符。12 个分区的路径、大小、位点差和迁移标记均与 Kafka `LogDirsCommand` 一致。通过 Kafka 工具将其中一个目录设为停收新副本，接口和页面均仅标记该目录。
- 浏览器已验证分页、目录筛选、分区搜索和刷新。以模拟响应验证窄屏下的目录离线、旧版本容量缺失和迁移目标展示。单元测试覆盖部分目录离线、未报告容量及位点差、当前副本和迁移目标共存、64 位精度。

### 阶段 5 第三批 · 事务与活跃生产者查询

- “集群 → 事务查询”按需调用 `Admin.listTransactions`，在浏览器按事务 ID、生产者 ID 和状态筛选。单个协调器查询失败时保留其他协调器的结果并提示失败节点。打开详情后才调用 `Admin.describeTransactions`，显示状态、生产者、协调器、开始时间、超时时间和可见分区。
- 从事务详情或“Topic → 分区详情”点击“活跃生产者”，通过 `Admin.describeProducers` 查询指定分区 Leader 保留的生产者状态。生产者可能已断开连接。生产者 ID 和事务起始位点以十进制字符串返回，保留 64 位精度，位点 0 与无进行中事务分别显示。
- 管理台权限分别为 `cluster:transactions` 和 `topic:producers`。新建库的两个管理员角色均有这两项权限。已有库通过 `auth.reload-permission=true` 加载定义，在角色管理中按需勾选“集群 → 事务查询”和“Topic → 分区详情 → 活跃生产者”后重新登录。
- Kafka 根据事务 ID 的 `DESCRIBE` 权限过滤事务列表，根据 Topic 的 `DESCRIBE` 权限过滤详情中的分区。查询活跃生产者需要该 Topic 的 `READ` 权限。空列表仅表示当前账号没有可见结果。
- 修复分区详情读取末尾事务控制记录时持续等待的问题。消费者跳过目标位点或达到请求超时时间后结束等待，保留其他分区的结果。按位点查询、重发和转发只使用与目标位点一致的消息。
- 发行 JAR 连接启用 SASL 和 ACL 的 Kafka 4.4.0 单节点临时集群。用上一版本的角色和权限以及测试用户、集群记录初始化内存 H2。已有用户可登录并读取集群，授权前三个查询接口均返回 403。仅授予事务权限时可查看事务，活跃生产者入口隐藏。受限 Kafka 账号仅能列出已授权的事务，直接请求未授权的详情和生产者时分别提示缺少 `DESCRIBE` 和 `READ`。
- 在三个分区上验证进行中的事务、已提交的事务和空分区，核对 Kafka 自带工具的事务详情和生产者信息。浏览器验证带空格、加号和 `&` 的事务 ID、搜索和状态筛选、两个生产者查询入口，以及提交事务后刷新起始位点。单元测试覆盖单个协调器超时、全部协调器失败、64 位数值和事务控制记录。
- 已在 320、390、768 和 1320 像素宽度下检查事务列表、详情、分区及活跃生产者弹窗。Topic 筛选栏在窄屏下换行，宽表格可在表格内部横向滚动。

### 阶段 5 第四批 · 长事务排查与终止

- “集群 → 事务查询 → 长事务排查”按需查询 `Ongoing` 事务，批量读取事务详情并按运行时长降序排列。默认显示运行至少 60 秒的事务，设为 0 可查看全部。勾选“仅看已达超时”时改用每笔事务自己的超时时间。时长按查询时的管理台时间减去协调器报告的开始时间估算，存在时钟偏差。筛选只在浏览器执行，达到阈值不会触发自动终止。
- 排查沿用 `cluster:transactions`。预览和执行均单独校验 `cluster:transactions:terminate`，新库仅授予超级管理员。已有库使用 `auth.reload-permission=true` 加载新权限，按需在角色管理勾选“集群 → 事务查询 → 终止事务”并重新登录。Kafka 连接需要集群和事务 ID 的 `DESCRIBE`、相关 Topic 的 `READ` 以及事务 ID 的 `WRITE` 权限。
- 预览列出目标集群名称及 ID、可见分区和事务起始位点。用户输入完整事务 ID 后，管理台复核集群连接、Kafka 集群 ID、事务状态、协调器、开始时间、生产者 ID 和 Epoch、可见分区及各分区的起始位点。没有可见分区、任一分区无法核实或与预览不符时阻止执行。请求完成后回读状态并刷新列表，结果未确认时应先核查，避免重复提交。
- `Admin.forceTerminateTransaction` 按事务 ID 终止整笔事务，影响范围包括被 Kafka ACL 隐藏的分区。原生产者会被隔离。执行前应暂停使用该 ID 的生产者并核对外部协调器状态，避免在最后一次复核与 Kafka 执行之间开启同 ID 的新事务。此处不对孤立分区写入事务标记。
- 发行 JAR 连接启用 SASL 和 ACL 的 Kafka 4.4.0 单节点临时集群。内存 H2 保留上批角色、用户和两条集群连接。原角色可排查，终止入口隐藏，预览和执行均返回 403。授权后验证切换连接、确认文字不符、起始位点变化、事务已提交及 Kafka 缺少 `WRITE` 权限均会阻止操作。
- 浏览器在 320、390、768 和 1320 像素宽度下验证列表和确认弹窗，覆盖时间筛选、已达超时、搜索、取消和提交后刷新。终止跨两个分区的事务后回读为 `Empty`，原生产者提交收到 `ProducerFencedException`，两分区均无进行中事务起始位点，`read_committed` 消费者读不到这笔事务的数据，其他事务保持进行中。

### 阶段 5 第五批 · Topic 分区 ELR

- “Topic → 分区详情”并排列出 ISR、ELR 和最近已知 ELR 的 Broker ID，可手动刷新。沿用 `topic:partition-detail` 权限和 `GET /topic/partition` 的 `Admin.describeTopics` 结果，新增 `elr`、`lastKnownElr` 两个字符串列表。空列表显示“无”，客户端未提供的字段显示“未报告”。空列表不能用来判断集群是否启用了 ELR。
- 无 Leader 的分区仍显示副本和选举信息，跳过该分区的位点及消息时间查询，并禁用该行的“活跃生产者”。无法取得的位点和消息总数返回 `null`，显示“不可用”。其他分区仍可展开查看消息时间。
- 在独立的 Kafka 4.4.0 三 Broker 集群创建三个双副本分区，设置 `min.insync.replicas=2`，分别写入 1、2、3 条消息。依次正常停止 Broker 3 和 2 后，分区 1 无 Leader，ISR 为空，ELR 为 2、3，最近已知 ELR 为 2。其余两分区仍能读取位点和时间。各分区的副本状态与 Kafka `TopicCommand` 一致。恢复两节点后，从 ZIP 解出的 JAR 页面刷新，三个分区的 ISR 均恢复为两个副本，两列 ELR 均为空，末端位点依次为 1、2、3。
- [Topic 服务测试](../../../src/test/java/com/xuxd/kafka/console/service/impl/TopicServiceImplTest.java)覆盖旧版元数据未提供 ELR、部分和全部分区无 Leader、位点缺失与零位点。浏览器使用模拟响应验证缺失字段、`null`、空列表和 Broker ID 0，并在 320、390、768、1280 和 1440 像素宽度核对表格布局。

### 阶段 5 第六批 · 分层存储上传位点

- 在“Topic → 分区详情”点击“分层存储位点”才调用 `GET /diagnostics/tiered-offsets?topic=…`。刷新时重新读取分区列表和两种位点。精确查找分区号、分页和仅看查询失败的分区都在浏览器完成。
- 复用当前集群的 Admin 和请求超时。通过 `Admin.listOffsets` 分两批查询 `OffsetSpec.latestTiered()` 和 `OffsetSpec.earliestPendingUpload()`，分别得到最高已上传位点和最早待上传位点。两次请求的读数可能来自不同时刻。每个分区的两项结果独立显示，位点用十进制字符串传输。Kafka 返回的未知值显示“未知”，位点 0 显示为 0。未启用分层存储、尚无上传记录或 Leader 暂时没有足够信息时都可能出现未知值。
- 沿用管理台 `topic:partition-detail` 权限。内存 H2 中只有 Topic 列表权限的角色访问新接口返回 403，增加分区详情权限的角色可查询。受限 Kafka 连接最初收到授权提示，仅授予一个 Topic 的 `DESCRIBE` 后可查询该 Topic，其他 Topic 仍被拒绝。
- 在两个 Kafka 4.4.0 Broker 上使用 Kafka 的 `LocalTieredStorage` 测试插件，以独立本地目录模拟远端存储。普通 Topic 的两列均为未知。分层存储 Topic 的 12 个分区与 Kafka `GetOffsetShell` 的 `latest-tiered` 和 `earliest-pending-upload` 结果一致。分区 0 的两列分别为 0、1，分区 2 最初为未知、0，追加消息并上传日志段后为 1、2。
- 停止一个 Broker 后仅分区 1 和 11 提示无 Leader，其他分区仍可查询。恢复后刷新，失败提示消失。浏览器已验证按需加载、分页、两种筛选、切换 Topic 和 320 至 1440 像素宽度下的布局。[诊断服务测试](../../../src/test/java/com/xuxd/kafka/console/service/DiagnosticsServiceTest.java)另覆盖 64 位精度、超时、单列不支持、单分区授权失败和全部分区无 Leader。

### 阶段 5 第七批 · 分层存储上传延迟

- 在“Topic → 属性配置 → 分层存储上传延迟”查看和编辑 `remote.copy.lag.ms` 与 `remote.copy.lag.bytes`。点击任一属性的“编辑”也会打开[同一窗口](../../../ui/src/views/topic/RemoteCopyLag.vue)。页面提示分层存储未启用、远端复制已暂停或集群未提供配置的情况。保存延迟不会改变复制开关。
- Kafka 4.4.0 内置默认值分别为 `0` 和 `-1`。已关闭且满足提交条件的日志段，按段内最大消息时间戳计算的时长或该段之后的本地数据量任一达标即可上传。任一生效值为 `0` 就无需等待。配置为 `-1` 时采用对应本地保留上限，若上限为无限则停用该条件。`local.retention.ms/bytes` 为 `-2` 时继承 `retention.ms/bytes`。启用分层存储时，正数阈值不能超过对应的有限上限。
- `GET /config/topic` 使用 Kafka 返回的配置来源和按优先级排列的同义配置。新接口 `POST /config/topic/remote-copy-lag` 只提交变更的字段，数值使用十进制字符串。两项同时修改时，[配置服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/ConfigServiceImpl.java)通过一次 `Admin.incrementalAlterConfigs` 更新同一 Topic。恢复默认沿用 `DELETE /config/topic`，仅删除选中项的 Topic 覆盖值。读写使用当前集群的 Admin 和请求超时，变更后重新读取。
- 复用 `topic:property-config` 及其 `:edit`、`:del` 权限。内存 H2 中只读角色提交修改、仅有编辑权限的角色恢复默认均返回 403。Kafka 连接缺少 `DESCRIBE_CONFIGS` 时页面显示拒绝授权并禁用编辑，授权后可直接重试。只有读取权限时保存失败，输入内容保留。
- Kafka 4.4.0 单节点使用 `LocalTieredStorage` 测试插件和独立本地目录模拟远端存储。时间阈值设为 10 秒，约 10.8 秒后观察到首段上传。字节阈值设为 1000000，写入两条各 600000 字节的消息后首段仍待上传，追加第三条后首段上传。两项均继承无限保留时未观察到上传，时间改为 0 后最高已上传位点从未知变为 0，最早待上传位点从 0 变为 1。
- 两个阈值分别越限时，Kafka 拒绝整批修改，原值均保留。将集群默认值改为 17000 毫秒和 1500000 字节后，逐项恢复并回读，来源均为 `DYNAMIC_DEFAULT_BROKER_CONFIG`。浏览器另验证了 320 像素窄屏、属性搜索、切换 Topic、上限等值、64 位整数精度和溢出提示。[配置服务测试](../../../src/test/java/com/xuxd/kafka/console/service/ConfigServiceImplTest.java)覆盖请求参数、继承值、错误处理及普通属性回归。

### 阶段 5 第八批 · ACL 主机 CIDR 校验及版本提示

- “资源授权”的新增主体、已有主体和 “SaslScram 用户管理”的增加权限共用[授权表单](../../../ui/src/views/acl/AddAuth.vue)。输入含 `/` 的主机时，`POST /acl/validate-host` 校验格式并读取当前集群的生效版本。提交 `POST /acl` 时再次校验。两接口沿用 `acl:authority:add-principal`、`acl:authority:add` 或 `acl:sasl-scram:add-auth` 权限。权限明细和删除确认显示主机原值。
- [ACL 服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/AclServiceImpl.java)使用 Kafka 4.4 控制器所用的 CIDR 解析器。IPv4 前缀长度为 0 至 32，IPv6 为 0 至 128。仅网段规则需要 `Admin.describeFeatures` 返回的 `metadata.version` 生效级别至少为 `4.4-IV1`（32）。版本过低、未报告或查询失败时不提交网段。普通地址、主机字面值和 `*` 不查版本。旧请求省略主机时仍默认 `*`，显式传入空白或 `null` 时拒绝授权。
- 在启用 SCRAM 和 ACL 的两个独立 Kafka 4.4.0 单节点上，从 ZIP 内的 JAR 验证 `4.4-IV0` 拒绝网段、可写入并读回普通主机和 `*`，`4.4-IV1` 可写入 IPv4 和 IPv6 网段。为受限账号授予回环网段的 Topic 描述权限后，Kafka 命令行可见该 Topic。精确删除回环网段后该 Topic 再次不可见，IPv6 规则保留。
- 在内存 H2 上验证只读角色访问校验和新增接口均返回 403，三种授权权限均能单独校验，受限 Kafka 连接写入被拒绝。浏览器验证了三个入口、非法前缀、重新打开表单，以及新增 IPv6 拒绝规则后回读明细。[ACL 服务测试](../../../src/test/java/com/xuxd/kafka/console/service/AclServiceImplTest.java)另覆盖版本变化、未知级别、缺失生效信息、请求超时及快捷授权。

### 阶段 5 第九批 · 普通消费组成员移除

- 在“消费组 → 消费端”或点击成员数量打开[成员列表](../../../ui/src/views/group/Member.vue)。Classic 和 Consumer 组可按实例 ID 单独移除静态成员，确认时输入实例 ID。移除全部成员覆盖所有页，确认框列出当前成员并要求输入完整组 ID。Kafka 4.4.0 的公开 Admin 接口仅支持按实例 ID 指定成员，动态成员只能随整组移除。Share 和 Streams 组保留原有只读成员视图。
- 查看成员沿用 `group:client`，`DELETE /consumer/members` 另需 `group:member:remove`。新库默认只给超级管理员分配移除权限。已有库可用 `auth.reload-permission=true` 加载新权限定义，再到角色管理的“消费组 → 消费端”分配。Kafka 连接需有该组的 `READ` 权限。
- [成员服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/ConsumerMemberServiceImpl.java)核对当前连接和确认文字，再用同一 Admin 查询组类型及成员，核对成员 ID、实例 ID、客户端 ID、主机和成员 Epoch。整组移除要求当前名单与确认时一致。空名单、重复成员或无效操作范围不会触发整组移除。操作后重新查询成员和组列表，若请求超时或部分成员失败，应先核实实际结果。
- 移除会影响分区分配，运行中的客户端可能重新加入。建议先暂停相关客户端。最后一次复核后，单独移除仍可能命中复用同一实例 ID 的新成员。整组移除时 Kafka 客户端会再次获取成员名单，在此期间新加入的成员也可能被移除。移除成员不删除组和已提交位点。
- 使用内存 H2、上一批权限数据及既有测试账号和集群连接启动 ZIP 内的 JAR。只有成员查看权限的角色提交返回 403，Kafka 仅有组 `DESCRIBE` 的连接可以查看成员，提交时提示缺少 `READ`。切换连接、确认文字不匹配、成员身份变化、名单不全和重复提交均被拦截。
- 在 Kafka 4.4.0 单节点上验证 Classic 和 Consumer 两种协议。Classic 组移除静态实例后动态成员仍在，再按整组移除。两个 Consumer 组分别验证单个静态成员移除、静态和动态成员一起移除。三个组的成员数最终均为 0，Kafka 直接回读三个组的已提交位点均保持为 3。浏览器另验证了取消、错误输入和提交后自动刷新，测试组从 2 人变为 1 人，再变为 0 人和 `Empty`。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/ConsumerMemberServiceTest.java)及[接口测试](../../../src/test/java/com/xuxd/kafka/console/controller/ConsumerControllerTest.java)覆盖成员替换、Epoch 变化、请求超时参数和成员级错误提示。

### 阶段 5 第十批 · 按分区删除普通消费组已提交位点

- 在“消费组 → [消费详情](../../../ui/src/views/group/ConsumerDetail.vue)”中跨 Topic、跨页勾选分区，点击“删除所选位点”。核对集群、组、分区和原位点，输入完整组 ID 后确认。页面逐分区显示结果，重新读取消费详情和组列表。删除位点保留 Topic 消息，下次消费可能根据客户端的 `auto.offset.reset` 配置重复消费、跳过消息或报错。
- 查看沿用 `group:consumer-detail`，`DELETE /consumer/offsets` 另需 `group:consumer-detail:delete`。新库默认只给超级管理员分配删除权限。已有库可用 `auth.reload-permission=true` 加载定义，再到角色管理的“消费组 → 消费详情”分配。Kafka 连接需有组的 `DELETE` 和对应 Topic 的 `READ` 权限。
- [位点服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/ConsumerOffsetServiceImpl.java)核对连接 ID、确认文字和实际组类型。用同一 Admin 复查选中分区的稳定已提交位点，跳过缺失或已变化的分区。对其余分区调用 `deleteConsumerGroupOffsets`，逐个读取 `partitionResult`。Kafka 按 Topic 检查订阅，组仍在订阅某个 Topic 时，其他 Topic 的位点仍可删除。复核和删除是两次独立请求，期间新提交的位点也可能被删除。建议先停止相关消费端，遇到超时先核对实际位点。
- 在独立 Kafka 4.4.0 单节点和内存 H2 中，用上一批权限数据、既有角色、账号与集群连接启动 ZIP 内的 JAR。未授权提交返回 403，分配权限后可操作。受限 Kafka 连接分别验证缺少组 `DELETE` 和 Topic `READ` 的提示。Classic 和 Consumer 活跃组同批删除时，正在订阅的 Topic 被拒绝，旧 Topic 的指定分区成功。Kafka Admin 独立回读确认未选分区保持原值。另验证了删除最后一个位点、位点 0、`9007199254740993`、重复提交和位点变化。
- 浏览器验证了只读角色、跨页勾选、取消、组 ID 确认和特殊字符组名。使用模拟响应核对部分成功提示、清空选择与自动刷新，实际删除通过发行包 HTTP 接口验证。[接口测试](../../../src/test/java/com/xuxd/kafka/console/controller/ConsumerControllerTest.java)和[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/ConsumerOffsetServiceTest.java)覆盖小数分区号误截断、重复分区、请求超时及逐分区错误。发行包复测中，小数、越界或缺失分区号均阻止整批提交。

### 阶段 5 第十一批 · 客户端遥测订阅配置

- 在“集群 → [客户端遥测订阅](../../../ui/src/views/cluster/ClientMetrics.vue)”按名称、匹配条件或指标前缀搜索，新增或编辑订阅。匹配条件采用 `字段=正则表达式`，多个条件用逗号分隔，必须同时匹配。条件留空匹配全部客户端。指标前缀留空表示不订阅指标，`*` 表示全部指标。上报间隔可设为 100 至 3600000 毫秒，留空恢复默认 300000 毫秒。Kafka 4.4.0 合并命中订阅的指标，并取默认间隔和命中订阅间隔的最小值。
- `/config/client-metrics` 的 GET、POST、DELETE 分别需要 `cluster:client-metrics`、`cluster:client-metrics:edit`、`cluster:client-metrics:delete`。新库普通管理员可以查看，超级管理员还可新增、编辑和删除。已有库使用 `auth.reload-permission=true` 加载定义，再到角色管理的“集群 → 客户端遥测订阅”分配权限。Kafka 连接查询需要集群级 `DESCRIBE_CONFIGS`，写入还需 `ALTER_CONFIGS`。
- [订阅服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/ClientMetricsServiceImpl.java)用 `listConfigResources` 枚举 `CLIENT_METRICS` 资源，批量读取配置，单条查询失败时保留其他结果。保存和删除前复核连接 ID 与原有覆盖项，仅对变动项执行增量 SET 或 DELETE。移除全部覆盖项须走删除流程并确认订阅名称。复核和写入是独立请求，同时修改仍可能互相覆盖，超时后应刷新核实。
- 在独立 Kafka 4.4.0 单节点配置测试用遥测接收器，两个 Admin 客户端开启指标推送。订阅 `client_id=orders-.*` 且指标为 `*` 时，仅匹配的客户端约每 500 毫秒上报。改用另一客户端 ID 正则和软件版本条件，指标前缀设为 `org.apache.kafka.admin.client.network.` 后，仅另一客户端约每 900 毫秒上报两项网络指标。删除指定订阅后另一条配置保留，全部删除后两个客户端重新连接均未上报。
- 从 ZIP 内的 JAR 连接内存 H2，沿用上一批的账号、角色、权限与预置测试集群。未授权查询和只读角色写入均返回 403。Kafka 账号缺少配置查询权限时无法列出订阅，授予只读权限后可以查看，保存和删除仍被拒绝。浏览器验证新增、条件校验、间隔下限、恢复默认、自动刷新和取消删除，实际删除通过 HTTP 接口验证。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/ClientMetricsServiceTest.java)另覆盖单条超时、同名新增、配置变化、空操作和删除保护。

### 阶段 5 第十二批 · Delegation Token 只读查询

- 在“Acl → [Delegation Token](../../../ui/src/views/acl/DelegationTokens.vue)”查看令牌 ID、所有者、申请人、续期人、签发时间、当前到期时间和最晚到期时间。按当前到期时间升序排列，使用浏览器本地时区。可按令牌 ID 或上述三类主体搜索，刷新后保留搜索条件。
- `GET /acl/delegation-tokens` 需要 `acl:delegation-token`。新库默认只给超级管理员分配。已有库使用 `auth.reload-permission=true` 加载定义，再到角色管理的“Acl → Delegation Token 查询”分配权限。启用集群授权时，查询前还会检查角色能否访问所选集群。
- [KafkaAclConsole](../../../src/main/scala/kafka/console/KafkaAclConsole.scala) 复用当前连接和请求超时，调用 `describeDelegationToken` 时不指定所有者。Kafka 连接账号可以看到自己拥有、申请或有权续期的令牌，也可以凭令牌的 `DESCRIBE` 或所有者的 `DESCRIBE_TOKENS` 权限查看。空列表仅表示当前账号没有可见令牌。页面分别提示集群未启用令牌、认证方式不支持和 Kafka 明确拒绝授权。
- Kafka 调用层只传递令牌元数据，接口禁用缓存。用两个隔离的 Kafka 4.4.0 节点验证启用、未启用和明文未认证连接。受限账号起初可见 0 条，分别成为所有者和续期人后可见 2 条，获得指定所有者的 `DESCRIBE_TOKENS` 权限后可见 3 条。对照测试令牌核查响应与管理台日志，均未发现 HMAC 密钥。
- 用 ZIP 内的 JAR 分别验证新建 H2 库和上一批的账号、角色及集群配置。未登录返回 401，未分配查询权限或无权访问所选集群返回 403。浏览器验证了多名续期人、三个时间字段、搜索、无匹配提示和刷新。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/AclServiceImplTest.java)另覆盖旧版响应缺少申请人、字段序列化、超时和异常信息脱敏。

### 阶段 5 第十三批 · 申请 Delegation Token

- 在“Acl → Delegation Token → [申请令牌](../../../ui/src/views/acl/CreateDelegationToken.vue)”填写所有者、续期人和最大有效期，核对目标集群与申请内容后确认。所有者留空使用当前 Kafka 连接账号。代其他主体申请需要对指定所有者的 `CREATE_TOKENS` 权限。续期人每行一个 `User:名称`，不能重复。续期人可通过 Kafka API 获取密钥，请只指定可信主体。
- 查询沿用 `acl:delegation-token`，`POST /acl/delegation-tokens` 单独需要 `acl:delegation-token:create`。新库默认仅超级管理员可申请。已有库使用 `auth.reload-permission=true` 加载定义，再到角色管理的“Acl → Delegation Token 查询 → 申请 Delegation Token”分配权限。请限制申请权限，启用管理台认证并通过 HTTPS 访问。
- [服务层](../../../src/main/java/com/xuxd/kafka/console/service/impl/AclServiceImpl.java)核对集群访问权限和连接 ID，校验主体和有效期后，使用当前连接及超时调用 `createDelegationToken`。最大有效期按十进制正整数毫秒传递，留空使用集群默认值。Kafka 取申请值和集群上限的较小值，首次到期时间还受续期间隔限制。超时后先刷新列表核对，避免重复签发。
- 签发成功时，[专用响应](../../../src/main/java/com/xuxd/kafka/console/beans/vo/CreatedDelegationTokenVO.java)返回令牌元数据和 Base64 格式的 HMAC，禁用 HTTP 缓存。密钥默认遮罩，只能在本次成功弹窗中查看或复制，关闭后清除。管理台不把密钥写入数据库、浏览器存储或应用日志，查询接口只返回元数据。
- 从 ZIP 内的 JAR 连接隔离 Kafka 4.4.0 节点，验证新建 H2 库、上一批账号和角色、跨集群拒绝、功能未启用和明文未认证连接。受限账号可为自己申请，获得指定所有者的授权后可代其申请并指定两名续期人。集群上限设为 1 小时，默认首次到期为 30 分钟。申请 10 分钟时两个期限均为 10 分钟，超出上限时分别为 30 分钟和 1 小时。三次 HTTP 申请的 ID 和密钥均与 Kafka 直接回读一致。
- 浏览器验证重复续期人、无效期限、返回修改、取消、实际签发、列表刷新、密钥遮罩和关闭后重开。对照 7 条测试令牌检查查询响应和管理台日志，未发现密钥。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/AclServiceImplTest.java)另覆盖连接变化、缺失字段、长整数精度、错误脱敏和超时提示。

### 阶段 5 第十四批 · Delegation Token 续期

- 在“Acl → Delegation Token”选择令牌，点击[续期](../../../ui/src/views/acl/RenewDelegationToken.vue)。核对目标集群、令牌 ID、所有者、续期人、当前与最晚到期时间。续期时长填写十进制正整数毫秒，留空使用集群默认值。Kafka 从提交时刻重新计算有效期，受集群续期间隔和令牌最晚到期时间限制。时长短于剩余有效期可能导致提前到期，确认页会提示这一风险。
- 列表沿用 `acl:delegation-token`，`POST /acl/delegation-tokens/renew` 单独需要 `acl:delegation-token:renew`。新库默认仅超级管理员可续期。已有库使用 `auth.reload-permission=true` 加载权限定义，再到角色管理的“Acl → Delegation Token 查询 → 续期 Delegation Token”分配权限。Kafka 连接账号必须是所有者或指定续期人，仅能查看或代为申请的账号不能续期。
- [服务层](../../../src/main/java/com/xuxd/kafka/console/service/impl/AclServiceImpl.java)检查集群访问权限和连接 ID。[KafkaAclConsole](../../../src/main/scala/kafka/console/KafkaAclConsole.scala) 在同一连接上按所有者重新查询，核对令牌 ID、所有者、签发时间和两个到期时间。匹配后才把 HMAC 传给 `renewDelegationToken`。续期接口禁用缓存，仅返回 Kafka 确认的实际到期时间。页面随后刷新列表并保留搜索条件。复核和写入是两次 Kafka 请求，并发变更或超时后应先刷新核对。
- 从 ZIP 内的 JAR 连接两个隔离的 Kafka 4.4.0 节点，验证新库及上一批的账号、角色与集群配置。旧角色原有申请权限不能用于续期。给另一角色单独分配查询和续期后，可为授权集群上的令牌续期，申请令牌和跨集群续期均返回 403。验证了所有者、指定续期人、仅为申请人、令牌过期、信息变化、功能关闭和明文未认证连接。
- 集群续期间隔设为 30 分钟。实测指定 3 分钟后到期时间提前，再用默认值续期时受令牌 15 分钟最大有效期限制。超长时长按 30 分钟生效。浏览器验证了时长越界、提前到期和已达上限提示、返回修改、取消、实际续期、列表刷新和无权续期。Kafka 客户端直接回读的 4 条令牌到期时间与页面及接口一致。对照 5 条测试令牌检查 29 份查询及续期响应和管理台日志，未发现密钥。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/AclServiceImplTest.java)另覆盖超时、异常信息脱敏和长整数精度。

### 阶段 5 第十五批 · 主动使 Delegation Token 失效

- 在“Acl → Delegation Token”选择令牌，点击[失效](../../../ui/src/views/acl/ExpireDelegationToken.vue)。默认选择“指定时长后失效”，填写十进制正整数毫秒。Kafka 从处理请求时起算，最多到令牌的最晚到期时间。为避免意外延长有效期，页面和服务端均要求时长短于当前剩余有效期。实际时间以 Kafka 返回值为准。
- “立即失效”会直接移除令牌，无法撤销。确认页需输入完整的令牌 ID。[服务层](../../../src/main/java/com/xuxd/kafka/console/service/impl/AclServiceImpl.java)仅在明确选择立即失效、时长为空字符串且确认 ID 匹配时传入 `-1`。缺失模式、无效时长或确认不符均不会触发移除。
- `POST /acl/delegation-tokens/expire` 需要 `acl:delegation-token:expire`，查看列表仍需要 `acl:delegation-token`。新库默认仅超级管理员有失效权限。已有库用 `auth.reload-permission=true` 加载权限定义，再在角色管理的“Acl → Delegation Token 查询 → 使 Delegation Token 失效”分配权限。Kafka 连接账号须为所有者或指定续期人。
- [KafkaAclConsole](../../../src/main/scala/kafka/console/KafkaAclConsole.scala) 复用续期的令牌复核逻辑。在同一连接上重新查询并匹配所有者、令牌 ID、签发时间和两个到期时间，随后用 HMAC 调用 `expireDelegationToken`。复核和写入是两次请求。页面分别展示 Kafka 操作结果和列表回读结果，核对立即失效后令牌是否消失，或延迟失效后的到期时间是否一致。遇到超时或元数据尚未同步时，“再次核对”只刷新列表。
- 从 ZIP 内的 JAR 连接两个隔离 Kafka 4.4.0 节点。新库及上一批账号、角色和集群配置均可用。已有申请和续期权限的角色调用失效接口返回 403。仅增加查询和失效权限的另一角色可在授权集群执行失效，续期和跨集群失效仍返回 403。验证了指定续期人设置 5 分钟后失效、所有者立即移除、设置 2 秒后失效并在到期后尝试续期，以及仅为申请人、旧快照、重复移除、未启用和明文未认证连接的拒绝结果。
- 浏览器验证了无效时长、确认 ID 不符、返回修改、取消和无权操作。对同一条测试令牌先设置 8 分钟后失效，核对到期时间后再立即移除。通过 Kafka 客户端直接核对两次移除、延迟失效、续期和未选令牌。对照 7 条测试令牌检查 44 份查询与操作响应及管理台日志，未发现密钥。[服务测试](../../../src/test/java/com/xuxd/kafka/console/service/AclServiceImplTest.java)另覆盖超时和异常信息脱敏。

### 阶段 5 第十六批 · 集群特性级别更新预检

- 在“集群 → 集群特性版本 → [更新预检](../../../ui/src/views/cluster/FeatureValidation.vue)”填写一项或多项目标级别，留空的特性不参与预检。页面按当前生效级别区分升级、安全降级和停用（目标为 0）。有生效快照但未列出的特性按 0 判断方向。响应节点未报告支持范围时不能选择该特性。
- `POST /diagnostics/features/validate` 需要 `cluster:features:validate`，新库默认仅超级管理员拥有此权限。已有库使用 `auth.reload-permission=true` 加载权限定义后，在角色管理的“集群 → 特性级别更新预检”分配。Kafka 连接账号需要集群级 `ALTER` 权限。
- [诊断服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/DiagnosticsServiceImpl.java)核对集群访问权限、连接 ID、当前级别和响应节点支持范围。使用同一个 Admin 将全部目标一次提交给 `updateFeatures`，固定 `validateOnly(true)`，不执行实际变更。Controller 按整批目标检查特性依赖。页面保留逐项结果，Kafka 4.4 返回相同的整批错误时集中展示原因。
- 预检后再次调用 `describeFeatures`，比较全部特性的生效范围。Epoch 随其他元数据推进时仍按级别判断。回读失败、Epoch 缺失或倒退时保留预检结果，提示重新核对。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/FeatureValidationTest.java)覆盖这些情况以及部分失败、结果缺项和未选特性变化。
- 从 ZIP 内的 JAR 连接隔离的 Kafka 4.4.0 单节点，初始 `metadata.version=21`（3.9-IV0）。单独预检 `eligible.leader.replicas.version=1` 时提示依赖级别 23，加入 `metadata.version=23` 后两项均通过。尝试预检 `kraft.version` 从 1 降到 0 时整批被拒绝。各次回读与初始级别一致。浏览器验证越界、相同级别、返回修改、联合预检、整批错误、取消与重新打开。
- 新库及按上一批初始化的内存 H2 均已验证。原账号、角色和集群配置可用，未登录返回 401，原角色未授权返回 403。为另一角色分配预检权限后可在获准集群预检，跨集群仍返回 403。受限 Kafka 账号可查询级别，预检提示缺少 `ALTER` 权限。

### 阶段 5 第十七批 · 特性级别升级

- 预检结果中的“核对升级”仅在整批通过、回读级别未变且全部为升级时出现。降级和停用仍只提供预检。[确认页](../../../ui/src/views/cluster/FeatureUpgrade.vue)展示目标集群、连接 ID、Kafka 集群 ID 和逐项目标级别，提示特性升级可能无法回退。包含 `eligible.leader.replicas.version` 时另行提示：启用 ELR 时 Kafka 会移除 Broker 级的 `min.insync.replicas` 动态配置，缺失时补充集群级配置。
- `POST /diagnostics/features/upgrade` 和只读核对 `GET /diagnostics/features/upgrade` 需要 `cluster:features:upgrade`，与预检权限分开。新库默认仅超级管理员拥有此权限。已有库使用 `auth.reload-permission=true` 加载权限定义后，在角色管理的“集群 → 特性级别更新预检 → 升级特性级别”分配。Kafka 连接账号需要集群级 `ALTER` 权限。
- 预检通过的目标由[诊断服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/DiagnosticsServiceImpl.java)保存，按方案 ID、管理台账号、连接 ID 和 Kafka 集群 ID 索引，最多保留 10 分钟，只能使用一次。升级接口不接受新的目标级别，确认时须输入完整的 Kafka 集群 ID。同一集群同时只处理一个升级请求。
- 提交前依次核对 Kafka 集群 ID、生效级别与预检快照一致，再以 `validateOnly(true)` 重新预检。通过后再次读取级别，未变才以同一批目标提交实际升级。Kafka 没有按 Epoch 条件写入的参数，复核和写入之间仍有短暂窗口。
- 页面分开展示 Kafka 对请求的答复和实际回读级别。超时或其他未确认的结果提示先核对、勿重复提交。元数据尚未同步时，“再次核对”只调用只读接口，并校验集群 ID 和连接未变化。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/FeatureValidationTest.java)覆盖方案与账号、连接、集群 ID 的绑定，确认不符、方案复用、集群访问权限、级别或快照变化、重新预检失败、结果不明确的部分写入和回读失败。
- 从 ZIP 内的 JAR 连接隔离的 Kafka 4.4.0 单节点，初始 `metadata.version=21`。新库及按上一批初始化的内存 H2 均可用。未登录返回 401，未授权账号和仅有预检权限的旧角色调用升级返回 403。为旧角色分配升级权限后，跨集群仍返回 403。确认 ID 不符、缺失、方案未知或连接变化均被拒绝，提交前各级别未变。
- 单独将 `group.version` 从 0 升到 1 后，重复提交同一方案和升级前生成的旧方案均被拒绝，混合降级的批次不生成升级方案。随后联合升级 `eligible.leader.replicas.version=1` 和 `metadata.version=23`，Kafka 接受请求，首次回读仍为旧值。未重发请求，经只读核对接口和 Kafka 命令行确认两项均已生效，未选特性保持不变。
- 浏览器依次将 `share.version` 升到 1 和 2。另以 `streams.version` 验证确认页：确认框为空或填写错误时不能提交，可返回预检结果，取消后刷新级别未变。将 `transaction.version` 从 0 升到 1 时，结果页显示 Kafka 已接受请求、回读级别 1 及全部生效，面板随之刷新，管理台日志中只有一次升级请求。各次回读即时一致，“再次核对”的页面按钮未出现，其只读接口已通过接口调用验证。

### 阶段 5 第十八批 · 动态仲裁增加 Voter

- “集群 → KRaft 元数据仲裁”新增展示各成员的目录 ID 和 Voter 监听地址（静态仲裁或未报告目录 ID 时显示“—”），并支持打开[增加 Voter 弹窗](../../../ui/src/views/cluster/AddRaftVoter.vue)。可手动填写目标 Controller 的节点 ID、22 位 Kafka UUID 目录 ID 与一个或多个监听地址，也可从当前 Observer 快速填入节点 ID 和目录 ID，页面提示 Broker 同样显示为 Observer，监听地址须人工核对。监听器名称须全部大写，IPv6 主机无需方括号，拒绝通配地址与端口冲突。
- 核对接口 `POST /diagnostics/quorum/voters/preview`、执行接口 `POST /diagnostics/quorum/voters` 和只读核对 `GET /diagnostics/quorum/verify` 均需要 `cluster:quorum:add-voter` 权限，新库默认仅超级管理员拥有。已有库使用 `auth.reload-permission=true` 加载定义后，在角色管理的“集群 → 动态仲裁增加 Voter”分配。Kafka 连接查询仲裁需要集群级 `DESCRIBE` 权限，提交增加 Voter 需要集群级 `ALTER` 权限。
- [仲裁服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/QuorumVoterServiceImpl.java)核对集群数据权限、连接 ID、Kafka 集群 ID、生效的 `kraft.version ≥ 1`、存在活跃 Leader、节点 ID 与目录 ID 未被现有 Voter 占用、主机端口不与现有 Voter 冲突，并检查 Observer 同步状态、Leader 监听器匹配和加入后偶数 Voter 提示。核对通过后生成与操作账号、连接 ID 和集群 ID 绑定的一次性方案，保留 10 分钟；同一集群同时只处理一个变更请求。
- 提交前须输入完整的 Kafka 集群 ID。服务层复核集群 ID、`kraft.version ≥ 1` 和当前仲裁状态后，调用 `Admin.addRaftVoter` 并通过 `AddRaftVoterOptions.setClusterId` 携带集群 ID。结果页分开展示 Kafka 答复与实际回读状态，逐项核对目标节点是否进入 Voter 列表、目录 ID 与监听地址是否一致，并在超时或未完全匹配时提供只读“再次核对”。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/QuorumVoterServiceTest.java)覆盖静态仲裁拦截、输入与地址冲突校验、方案绑定与单次消费、Kafka 权限与超时错误映射、旧快照拒绝及只读核对。
- 从 ZIP 内的 JAR 连接隔离的 Kafka 4.4.0 动态仲裁（SASL/SCRAM + ACL、`kraft.version=1`）和静态仲裁（`kraft.version=0`）实例。验证新库与按上一批初始化的内存 H2：未登录返回 401，未授权账号、普通管理员与未分配新权限的存量角色返回 403，开启集群数据权限后跨集群操作返回 403。受限 Kafka 账号缺少 `DESCRIBE` 时核对被拒绝，仅有 `DESCRIBE` 时核对通过、提交返回缺少 `ALTER` 且回读未新增；静态仲裁核对直接提示需 `kraft.version ≥ 1`。
- 在动态仲裁中，初始节点 1 为单 Voter，节点 2、3 以 `--no-initial-controllers` 格式化并作为 Observer 追平。先通过 HTTP 接口完成节点 2 的核对、错误确认与跨账号方案拦截、正式加入、重复提交与重复核对拦截及只读核对；再通过浏览器验证只读角色隐藏入口、静态仲裁提示、表单校验、Observer 快速填入、返回修改、取消，以及将节点 3 实际加入仲裁。结果页确认三项一致并刷新仲裁表格，Kafka 自带 `MetadataQuorumCommand` 独立回读确认节点 1、2、3 均为活跃 Voter 且目录 ID 与监听地址完全匹配。浏览器在 320、768 和 1320 像素宽度核对表格与弹窗布局，调优列宽后目录 ID 与监听地址单行清晰展示。

### 阶段 5 第十九批 · 动态仲裁移除 Voter

- 在“集群 → KRaft 元数据仲裁”中，具有移除权限的账号可看到“操作”列并在 Voter 行点击“移除”，打开[移除 Voter 弹窗](../../../ui/src/views/cluster/RemoveRaftVoter.vue)。仅剩 1 个 Voter 时禁用按钮；Observer 行显示“—”。弹窗打开后先向后端实时核对目标节点、目录 ID 与仲裁状态。
- 核对接口 `POST /diagnostics/quorum/voters/remove/preview` 与执行接口 `POST /diagnostics/quorum/voters/remove` 需要独立的 `cluster:quorum:remove-voter` 权限，与增加 Voter 的 `cluster:quorum:add-voter` 分离；只读核对 `GET /diagnostics/quorum/verify` 接受上述任一权限。新库默认仅超级管理员拥有移除权限。已有库使用 `auth.reload-permission=true` 加载定义后，在角色管理的“集群 → 动态仲裁移除 Voter”分配。Kafka 连接查询仲裁需要集群级 `DESCRIBE` 权限，执行移除需要集群级 `ALTER` 权限。
- [仲裁服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/QuorumVoterServiceImpl.java)核对集群数据权限、连接 ID、Kafka 集群 ID、生效的 `kraft.version ≥ 1`、存在活跃 Leader、目标节点在当前 Voter 列表且目录 ID 一致，并拦截移除最后一个 Voter。核对结果展示 Voter 数量与容错能力变化，按实际状态提示移除当前 Leader 引发辞职与重选、剩余单点或偶数 Voter 风险、保留 Voter 未追平导致多数派提交超时风险，以及开启 `controller.quorum.auto.join.enable=true` 时须先停机再移除的注意事项；移除 Voter 不自动注销 Controller。
- 核对通过后生成与操作账号、连接 ID 和目标目录 ID 绑定的一次性方案（保留 10 分钟，并与增加 Voter 共用集群级变更互斥）。确认页要求输入完整的目标目录 ID。提交前复核集群 ID、`kraft.version ≥ 1` 与当前 Voter 集合，通过 `Admin.removeRaftVoter` 携带 `RemoveRaftVoterOptions.setClusterId` 提交。结果页分开展示 Kafka 答复与实际回读结果，标出是否移出 Voter 以及运行中节点是否已降级为 Observer；若遇超时或 Leader 切换导致回读延迟，可通过“再次核对”只读复核。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/QuorumVoterServiceTest.java)覆盖容错与 Leader/未追平提示、静态仲裁与末节点拦截、目录 ID 确认绑定、权限与超时错误脱敏、Leader 切换回读失败及旧快照拒绝。
- 从 ZIP 内的 JAR 连接隔离的 Kafka 4.4.0 三 Voter 动态仲裁（`--initial-controllers`、SASL/SCRAM + ACL、`kraft.version=1`）和静态仲裁（`kraft.version=0`）实例。验证新库与按上一批初始化的内存 H2：未登录返回 401，普通管理员、未授权存量角色及仅有增加权限的角色均返回 403；仅授移除权限的角色可移除及只读核对，不能调用增加接口，开启集群数据权限后跨集群返回 403。受限 Kafka 账号缺少 `DESCRIBE` 拒绝核对，仅有 `DESCRIBE` 时核对通过、提交返回缺少 `ALTER` 且回读未移除；静态仲裁直接提示需 `kraft.version ≥ 1`。
- 三节点动态仲裁初始 Leader 为节点 1。先经 HTTP 接口验证目录 ID 不符、误填集群 ID、跨账号消费方案被拦截，随后移除节点 2（`3 → 2`、容错 `1 → 0`），回读确认节点 2 移出 Voter 并降级为 Observer，重复提交和再次核对同一节点均被拒绝。再经浏览器验证只读账号隐藏“操作”列、点击 Leader 节点 1 时展示“当前 Leader”标记与辞职/单点风险提示并取消，随后移除节点 3（`2 → 1`），结果页确认“Voter 已移除”及“已降级为 Observer”，关闭后表格更新为 1 Voter + 2 Observer 且节点 1 的“移除”按钮自动禁用；直接调用接口尝试核对移除最后 1 个 Voter 被后端拦截。Kafka `MetadataQuorumCommand` 独立回读确认仅剩节点 1 为 Voter、节点 2 和 3 均为 Observer。浏览器在 320、768 和 1320 像素宽度验证了弹窗与表格布局。

### 阶段 5 第二十批 · 退役 Broker 注销

- “集群 → [Broker 节点](../../../ui/src/views/cluster/Cluster.vue)”调用 `GET /cluster?includeFenced=true` 展示在线与已隔离（离线）Broker 的状态标签，并提供手动刷新；默认不带参数的 `GET /cluster` 仍仅返回在线 Broker，保持副本重分配与变更副本页面的兼容性。已隔离 Broker 行禁用“磁盘与副本”和“日志配置”，并向具备注销权限的账号显示行内“注销”按钮；标题栏同时提供“注销退役 Broker”入口，支持从已隔离列表快速选择或手动输入 Broker ID（兼容不支持 `DescribeCluster` v2 的旧版集群）。
- 核对接口 `POST /diagnostics/brokers/unregister/preview`、执行接口 `POST /diagnostics/brokers/unregister` 与只读核对 `GET /diagnostics/brokers/verify` 均需要独立的 `cluster:broker:unregister` 权限。新库默认仅超级管理员拥有。已有库使用 `auth.reload-permission=true` 加载定义后，在角色管理的“集群 → 注销退役 Broker”分配。Kafka 连接查询集群与副本核查需要对应的 `DESCRIBE` 权限，提交注销需要集群级 `ALTER` 权限。
- [Broker 管理服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/BrokerAdminServiceImpl.java)在核对时检查集群数据权限、连接 ID、Kafka 集群 ID 与节点状态，拦截在线或未注册的 Broker；随后扫描全部可见 Topic（含内部 Topic）及进行中的副本重分配，统计受影响分区、ISR、ELR、单副本、仅存 ISR/ELR 候选和重分配任务，并结合仲裁信息提示混合节点不会自动移除 Voter 或注销 Controller。核对通过后生成与操作账号、连接 ID 和集群 ID 绑定的一次性方案（保留 10 分钟，同集群变更互斥）。
- [注销弹窗](../../../ui/src/views/cluster/UnregisterBroker.vue)要求输入完整的 Kafka 集群 ID 确认；若目标 Broker 仍承载副本、处于 ELR/重分配中、部分 Topic 无法核查或集群不支持查询已隔离列表，须额外勾选风险确认后方可提交。提交前复核集群 ID、目标仍处于已隔离状态且风险未扩大，再调用 `Admin.unregisterBroker` 并回读注册列表；结果页分开展示 Kafka 答复与实际回读状态，遇超时或元数据同步延迟时可通过“再次核对”只读复核。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/BrokerAdminServiceTest.java)覆盖 Broker ID 0、在线与未注册拦截、ELR/单副本/仅存候选/隐藏重分配检测、部分与全部核查失败、旧版协议回退、重连与风险扩大拦截、权限与超时映射及 `ClusterConsole` 回退。
- 从 ZIP 内的 JAR 连接隔离的 Kafka 4.4.0 四节点集群（SASL/SCRAM + ACL、`eligible.leader.replicas.version=1`），停机节点 3（无副本）与节点 4（承载双副本 ELR Topic `b4-replicated` 和单副本 Topic `b4-single`）使其进入 `fenced`。分别验证全新内存 H2 库及按上一批初始化的存量 H2 库（启用集群数据权限与 `auth.reload-permission=true`）：未登录返回 401，普通管理员与未授权存量角色返回 403，加载权限并授权后跨集群请求返回 403；仅有 `DESCRIBE` 权限的受限 Kafka 账号核对通过、提交返回缺少 `ALTER` 且回读未注销。
- 先经 HTTP 接口核实默认 `GET /cluster` 仅返回 2 台在线节点、`includeFenced=true` 返回 2 台在线与 2 台已隔离节点，拦截在线节点 1、未注册节点 99、误填集群 ID、跨账号消费方案与未勾选风险确认的节点 4 注销，并成功注销无副本节点 3，回读及重复提交拦截均符合预期。再经浏览器验证普通管理员隐藏注销入口且已隔离行禁用磁盘与日志按钮、超级管理员经标题栏弹窗验证在线节点拦截、返回修改与取消，随后从节点 4 行打开自动核对并展示 3 个受影响分区（含 `ELR`、`单副本`、`仅存候选`），核实未勾选风险确认或集群 ID 不符时提交禁用，勾选并确认后完成注销，结果页确认移除并自动更新 Broker 表格。Kafka `ClusterTool list-endpoints --include-fenced-brokers` 独立回读确认节点 3、4 均已注销，仅剩在线节点 1、2；`TopicCommand` 核实注销不会修改副本分配，也不会自动清理 ELR 候选记录。浏览器在 320、768 和 1320 像素宽度验证了弹窗与表格布局。

### 阶段 5 第二十一批 · Controller 注销

- 在“集群 → KRaft 元数据仲裁”标题栏新增“注销 Controller”入口（仅对具备权限的账号展示），点击后打开[注销 Controller 弹窗](../../../ui/src/views/cluster/UnregisterController.vue)并按需调用 `GET /diagnostics/controllers/registered` 读取 `metadata.version`、活跃 Leader 和已注册 Controller 列表。未达 `4.4-IV2`（级别 33）时给出明确提示并禁用核对；直连 Controller 端点可用时列出全部已注册 Controller（标注活跃 Leader、仲裁 Voter、Observer 或已移出仲裁，并禁用活跃 Leader 的选择按钮）；直连端点受限或不可达时允许手动输入目标 ID，提交时由 Broker 转发至活跃 Controller 执行。
- 列表接口 `GET /diagnostics/controllers/registered`、核对接口 `POST /diagnostics/controllers/unregister/preview`、执行接口 `POST /diagnostics/controllers/unregister` 与只读核对 `GET /diagnostics/controllers/verify` 均需要独立的 `cluster:controller:unregister` 权限。新库默认仅超级管理员拥有。已有库使用 `auth.reload-permission=true` 加载定义后，在角色管理的“集群 → 注销 Controller”分配。Kafka 层读取仲裁需要集群级 `DESCRIBE` 权限，直连查询已注册 Controller 与执行 `unregisterController` 均需要集群级 `ALTER` 权限。
- [Controller 管理服务](../../../src/main/java/com/xuxd/kafka/console/service/impl/ControllerAdminServiceImpl.java)单独校验生效 `metadata.version ≥ 4.4-IV2`（级别 33）、仲裁存在活跃 Leader 且目标不是当前活跃 Controller；若集群连接配置了 `bootstrap.controllers` 或自动发现 Controller 端点，核对 Controller 集群 ID 与所选集群一致并确认目标在已注册列表中（直连遇权限或网络限制时降级提醒而不阻塞经 Broker 转发的注销）。同时结合仲裁状态和 Broker 列表检查目标是否仍在 Voter 中、最近是否有仲裁拉取活动（运行中的 Standby Controller 注销后会自动重新注册）以及是否为混合节点 Broker，并生成与操作账号、连接 ID 和集群 ID 绑定的一次性方案（保留 10 分钟，同集群变更互斥）。
- 确认页要求输入完整的 Kafka 集群 ID；当目标仍在仲裁 Voter 中、近期有拉取活动或未能直连确认注册列表时，须额外勾选风险确认方可提交。提交前复核集群 ID、`metadata.version ≥ 4.4-IV2`、目标未切换为活跃 Leader 且风险状态未变化，再通过 Broker Admin 调用 `Admin.unregisterController` 并回读已注册 Controller 列表与仲裁状态；结果页分开展示 Kafka 答复与实际回读状态，支持只读“再次核对”。[专项测试](../../../src/test/java/com/xuxd/kafka/console/service/ControllerAdminServiceTest.java)覆盖 Controller ID 0、`4.4-IV1` 与缺失版本拦截、活跃 Leader 与未注册拦截、Controller 集群 ID 不匹配、Voter/活跃拉取/混合节点风险确认、直连受限降级、提交前切主与重新入组拦截及 Kafka 错误映射。
- 从 ZIP 内的 JAR 连接两套隔离的 Kafka 4.4.0 SASL/ACL 集群：三节点动态仲裁集群 A（`metadata.version=4.4-IV2`、`kraft.version=1`）和单节点集群 B（`metadata.version=4.4-IV1`）。先在全新内存 H2 库验证普通管理员返回 403 且页面隐藏入口；在浏览器以超级管理员账号验证集群 A 已注册 Controller 列表、拦截活跃 Leader 1、对已停机但仍在 Voter 中的 Controller 3 展示 Voter 风险提示与勾选确认门禁、返回修改及 320/768/1320 像素布局，提交注销后结果页回读确认移除且列表更新为 `1、2`；随后切换至集群 B（`4.4-IV1`）验证页面展示版本不足错误并禁用核对。Kafka `ClusterTool list-endpoints --bootstrap-controller` 独立确认 Controller 3 已移除。
- 将节点 3、2 依次移出仲裁 Voter 并停机节点 2，再按上一批权限初始化存量 H2 库（启用集群数据权限与 `auth.reload-permission=true`）。HTTP 接口验证未登录返回 401，拥有 Broker 注销权限（70）但无 Controller 注销权限（71）的存量角色返回 403，加载并授权后跨集群返回 403；验证集群 B（`4.4-IV1`）拦截、指向集群 B 的 `bootstrap.controllers` 跨集群 ID 拦截、受限 Kafka `reader` 账号直连降级及经 Broker 转发注销返回缺少 `ALTER`；验证活跃 Leader 1、未注册 99、错误确认与跨账号消费拦截后，以无风险确认模式注销已移出仲裁且停机的 Controller 2，回读与只读 `verify` 均确认仅剩 Controller 1，重放方案与重复核对均被拦截。Kafka `ClusterTool` 独立回读确认仅剩 Controller 1 注册。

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
| 2026-11-29 | 2 | 已从发行包验证单节点读写、认证集群、多 Broker 副本变更、跨集群位点同步和页面登录。修复连接缓存和首次登录的集群初始化问题，记录 Windows 删除 Topic 的异常。 | 阶段 3 先接入 `describeFeatures` 和 `describeMetadataQuorum`，再扩展组类型和各类组的详情。 |
| 2026-11-29 | 3 | 完成集群与组的只读页面，使用四类真实组、关闭特性的集群和受限 Kafka 账号完成联调。 | 阶段 4 先交付 Share 组配置与位点操作，逐分区核对结果。 |
| 2026-12-02 | 4 · 第一批 | Share 组配置、恢复默认及已有分区起始位点重置已完成，已验证权限、部分成功和浏览器写入。 | 实现按 Topic 删除 Share 位点和删除空组，再推进位点初始化、DLQ 与 Streams 功能。 |
| 2026-12-02 | 4 · 第二批 | 完成按 Topic 删除 Share 位点与删除空组。已验证旧角色授权、活跃组保护、部分成功、回读和页面确认范围。 | 从普通消费组或文件初始化 Share 位点，再推进 DLQ 与 Streams 操作。 |
| 2026-12-03 | 4 · 第三批 | 完成普通消费组与 CSV 两种 Share 位点初始化，验证新组、已有空组、活跃组、旧角色授权和部分成功回读。 | 接入 Share DLQ 配置与死信消息跳转，验证 `share.version=2` 和原消息缺失的情况。 |
| 2026-12-03 | 4 · 第四批 | 完成 Share DLQ 配置与死信查询，在两个特性级别验证配置边界，并读回真实的仅元数据死信和带原消息的死信。 | 从 Streams 组分区位点查询与变更开始，核对组状态、权限和逐分区结果。 |
| 2026-12-03 | 4 · 第五批 | 完成 Streams 组已提交位点查询和重置，验证旧角色授权、活跃组保护、空组写入和部分成功后的回读。 | 接入 Streams 空组删除，核对静态成员的实例 ID 与退出后的组状态。 |
| 2026-12-07 | 4 · 第六批 | 完成 Streams 空组删除。已在真实集群验证静态实例 ID、退出后等待会话过期、删除权限、页面确认和删除后回查。 | 接入 Streams 组级分配器 `streams.assignor.name` 的查看、设置和恢复默认，验证下一次重平衡时使用的分配器。 |
| 2026-12-07 | 4 · 第七批 | 完成 Streams 组级分配器配置，验证存量角色授权、无效短名、页面设置和恢复，以及成员加入和退出时 Broker 的实际分配器调用。 | 通过 `describeStreamsGroups` 请求可读拓扑，在 Streams 详情展示，并核对拓扑缺失时的页面表现。 |
| 2026-12-11 | 4 · 第三批补充 | Share 位点初始化新增 CSV 模板下载和两种格式示例。前端构建通过，浏览器使用模拟接口验证下载、重新选择文件和预览请求。后端解析方法验证了下载文件的两条记录和四列示例的组 ID 筛选。 | 继续推进 Streams 详情的可读拓扑展示。 |
| 2026-12-11 | 4 · 第三批补充 | 源消费组 ID 支持本地自动补全。前端构建通过，浏览器使用模拟接口验证候选上限、键盘选择及直接输入列表外 ID。打开弹窗、输入和选择均新增 0 次接口请求。 | 继续推进 Streams 详情的可读拓扑展示。 |
| 2026-12-11 | 2 · Topic 创建回归 | 修复新增 Topic 时属性留空导致请求解析失败的问题。前端构建通过，表单提交和后端反序列化验证覆盖留空、纯空白、多行属性和值含等号。本机 4.4 Broker 对单分区单副本的默认配置和两项自定义配置均通过 `validateOnly` 校验。 | 下次发行包回归时从页面留空属性创建 Topic，并在列表核对分区和副本数。 |
| 2026-12-11 | 2 · 增加分区回归 | 修复副本留空时增加分区的请求解析错误。前端构建通过，4 组有效输入从表单到后端生成的 Kafka 请求均符合预期，9 组无效输入在提交前被拦截。本机 4.4 Broker 通过自动分配和手动指定 Broker 两种从 1 增至 2 个分区的 `validateOnly` 校验，回读仍为 1 个分区。 | 下次发行包回归时，在临时 Topic 上从页面实际增加分区并核对副本分配。 |
| 2026-12-11 | 2 · Broker API 明细 | 首页按客户端可用性统计，详情支持名称和编号搜索、不可用筛选及窄屏列表。保留旧接口字段。JDK 17 定向测试及前端构建通过。浏览器使用本机 Kafka 4.4 Broker 返回的 79 项 API 核对搜索、筛选和布局，其中 77 项可用、2 项不可用。 | 下次多 Broker 发行包回归时核对不同节点各自的详情。 |
| 2026-12-11 | 4 · 第八批 | Streams 可读拓扑已完成，已从发行 JAR 验证已上报、未存储、插件读取失败及受限角色。阶段 4 计划项已完成。 | 阶段 5 按需求选定首项，记录验收条件、权限及测试环境。下次发行包回归继续核对前述 Topic 和多 Broker 场景。 |
| 2026-12-12 | 2 · 新增订阅 | 可为新组选择 Classic、Consumer 或沿用集群配置。通过发行 JAR 页面创建 Consumer 组，重新打开弹窗按默认配置创建 Classic 组，均读回 0 个成员和两个分区的起始位点。通过接口验证相反方向的协议覆盖、旧请求沿用 Consumer 配置、已有组类型冲突及重复提交。补齐缺失分区后，既有分区位点仍为 7。JDK 17 下 47 项测试、前端构建与发行打包通过。 | 下次发行包回归继续核对 Topic 创建、增加分区和多 Broker API 明细。 |
| 2026-12-12 | 2 · 发行包补验 | 从发行 JAR 的 Topic 页面留空属性创建单分区单副本 Topic，再分别自动分配和手动指定 Broker 3 增加分区。页面依次显示 1、2、3 个分区。Kafka 回读确认每个分区均为单副本，原分区分配保持一致，分区 2 落在 Broker 3。首页逐一打开三个 Broker 的 API 明细并按编号查到 Produce，各节点的 API 范围与 Kafka 工具一致。 | Topic 和多 Broker 的待补回归已完成。Windows 删除 Topic 的已知环境限制见阶段 2。 |
| 2026-12-12 | 5 · 第一批 | 完成集群页 Controller API 版本明细。发行 JAR 在动态及静态仲裁集群通过验证，覆盖节点离线、Kafka 权限不足及连接地址指向其他集群。51 项后端测试、前端构建和发行打包通过。 | 下一项建议在 Broker 页面展示磁盘容量与副本日志目录。 |
| 2026-12-12 | 5 · 集群页布局 | Broker 节点置顶，宽屏并排展示特性版本与仲裁信息，窄屏按顺序阅读。Controller API 折叠入口补充兼容性排查用途。浏览器用模拟响应验证 320 至 1440 像素宽度、Broker 配置与分页、分区块刷新、按需加载及错误提示。 | 下一项仍为 Broker 磁盘容量与副本日志目录查询。 |
| 2026-12-12 | 5 · 服务分层 | 集群诊断、Controller API 版本、Share 组和 Streams 组四个服务沿用已有分层，Controller 按接口注入。JDK 17 和内存 H2 下，Spring 应用上下文启动成功，51 项后端测试通过。 | 下一项仍为 Broker 磁盘容量与副本日志目录查询。 |
| 2026-12-12 | 5 · 第二批 | 完成 Broker 磁盘容量与副本日志目录查询。通过存量角色授权、Kafka ACL 和双目录 12 分区回读验证。53 项后端测试及前端生产构建通过，已核对 ZIP 和 tar.gz 中的 JAR。 | 下一项建议接入事务与活跃生产者查询。 |
| 2026-12-12 | 5 · 第三批 | 完成事务与活跃生产者查询，修复事务控制记录导致分区详情持续等待的问题。通过存量角色、Kafka ACL、命令行工具和浏览器验证。59 项后端测试、前端生产构建和发行打包通过，已核对 ZIP、tar.gz 及 JAR 内的前端文件。 | 下一项建议做长事务排查与终止。为终止操作单独授权，执行前复核分区、生产者和事务起始位点。 |
| 2026-12-12 | 5 · 第四批 | 完成长事务排查、终止预览、独立授权、执行前复核和状态回读。通过 Kafka 4.4.0 双分区终止及原生产者隔离验证。67 项后端测试、前端类型检查和生产构建通过，已核对 ZIP、tar.gz 中的 JAR 与前端文件。 | 下一项建议在 Topic 分区详情中展示 ELR 和最近已知的 ELR，区分空列表和集群未提供数据的情况。 |
| 2026-12-12 | 5 · 第五批 | 完成 Topic 分区 ELR 和最近已知 ELR 展示，验证多 Broker 离线、恢复和页面刷新。JDK 17 与内存 H2 下 71 项测试通过，前端类型检查和生产构建通过。隔离增量构建残留的旧前端资源后重新打包，核对 ZIP、tar.gz 内的 JAR 及全部 26 个前端文件。 | 下一项建议按分区查询分层存储的最高已上传位点和最早待上传位点，区分未知值、位点 0 和单分区失败。 |
| 2026-12-12 | 5 · 第六批 | 完成分层存储上传位点查询。双 Broker 联调验证日志段上传、部分分区离线和恢复、管理台权限及 Kafka ACL。JDK 17 与内存 H2 下 75 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议在 Topic 配置中支持 `remote.copy.lag.ms` 和 `remote.copy.lag.bytes`，核对默认值、恢复默认、与本地保留策略的约束和实际上传时机。 |
| 2026-12-12 | 5 · 第七批 | 完成分层存储上传延迟配置，验证实际上传时机、非零集群默认值继承、本地保留上限、角色权限和 Kafka ACL。JDK 17 与内存 H2 下 82 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持 ACL 主机 CIDR 校验及版本提示，核对 `metadata.version` 从 `4.4-IV1` 起的支持范围和普通主机规则兼容性。 |
| 2026-12-12 | 5 · 第八批 | 完成 ACL 主机 CIDR 校验及版本提示，两种元数据版本、管理台权限及 Kafka 实际授权范围验证通过。JDK 17 和内存 H2 下 91 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持普通消费组成员移除，区分动态与静态成员、独立授权并在提交前核对成员身份。 |
| 2026-12-12 | 5 · 第九批 | 完成 Classic 和 Consumer 组成员移除，验证独立授权、成员复核、名单刷新和已提交位点保留。JDK 17 和内存 H2 下 99 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持按指定分区删除普通消费组已提交位点，验证活跃订阅保护、逐分区结果及未选分区的位点保留。 |
| 2026-12-13 | 5 · 第十批 | 完成 Classic 和 Consumer 组按分区删除已提交位点，验证活跃订阅保护、部分成功、未选分区保留、存量角色和 Kafka ACL。JDK 17 和内存 H2 下 108 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持客户端遥测订阅配置，验证订阅列表、匹配条件、指标及上报间隔的修改与删除。 |
| 2026-12-13 | 5 · 第十一批 | 完成客户端遥测订阅配置，验证匹配条件、指标前缀、上报间隔、删除、存量角色和 Kafka ACL。JDK 17 和内存 H2 下 118 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持 Delegation Token 只读查询，区分可见范围、未启用与权限不足，避免展示或记录令牌密钥。 |
| 2026-12-13 | 5 · 第十二批 | 完成 Delegation Token 只读查询，验证 Kafka 可见范围、管理台权限、集群隔离及密钥未进入响应和日志。JDK 17 和内存 H2 下 122 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持申请 Delegation Token，独立授权并核对所有者、续期人和最大有效期。密钥仅在申请成功时显示一次，不落库、不写日志。 |
| 2026-12-13 | 5 · 第十三批 | 完成 Delegation Token 申请，验证独立授权、代申请、有效期上限和密钥仅在成功弹窗展示。JDK 17 和内存 H2 下 126 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持 Delegation Token 续期，独立授权，核对目标令牌、续期时长和最晚到期时间，回读实际到期时间。 |
| 2026-12-13 | 5 · 第十四批 | 完成 Delegation Token 续期，验证独立授权、令牌复核、提前到期风险、集群与令牌上限和实际到期时间回读。JDK 17 和内存 H2 下 132 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持主动使 Delegation Token 失效，独立授权，区分立即失效与指定时长后失效，确认后核对令牌是否移除或到期时间是否更新。 |
| 2026-12-13 | 5 · 第十五批 | 完成 Delegation Token 立即失效与指定时长后失效，验证独立授权、确认保护、旧快照拦截、列表回读与其他令牌保留。JDK 17 和内存 H2 下 138 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持集群特性级别更新预检。先用 `updateFeatures` 的 `validateOnly` 核对目标级别、特性依赖与逐项错误，回读确认生效级别未变。 |
| 2026-12-13 | 5 · 第十六批 | 完成集群特性级别更新预检。验证独立授权、目标级别与依赖、批量错误和回读级别未变。JDK 17 和内存 H2 下 145 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持特性级别升级。单独授权，确认目标集群与级别后重新预检，仅提交升级，回读实际生效级别。 |
| 2026-12-13 | 5 · 第十七批 | 完成特性级别升级。验证独立授权、一次性方案与集群 ID 确认、提交前复核、重复与旧方案拦截、元数据同步延迟后的只读核对，以及页面确认、返回、取消和实际升级。JDK 17 和内存 H2 下 154 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持动态仲裁增加 Voter。核对 `kraft.version=1`、目标 Controller 的目录 ID 和监听地址，单独授权，回读仲裁成员。 |
| 2026-12-13 | 5 · 第十八批 | 完成动态仲裁增加 Voter 与仲裁表格的目录 ID、监听地址展示。通过真实动态及静态仲裁集群验证 `kraft.version ≥ 1`、Observer 同步核对、独立授权、存量角色升级、Kafka ACL、HTTP 与浏览器扩容至 3 Voter 及 Kafka 命令行独立回读。JDK 17 和内存 H2 下 166 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持动态仲裁移除 Voter。核对 `kraft.version ≥ 1`、目标节点 ID 与目录 ID、独立授权、多数派与自动重连风险提示，确认后回读仲裁成员。 |
| 2026-12-13 | 5 · 第十九批 | 完成动态仲裁移除 Voter。通过真实三 Voter 动态仲裁与静态仲裁集群验证 `kraft.version ≥ 1`、增减权限分离、存量角色升级、Kafka ACL、Leader 与多数派/自动重连风险提示、HTTP 与浏览器逐一缩容至单 Voter（降级为 Observer）、末节点保护及 Kafka 命令行独立回读。JDK 17 和内存 H2 下 171 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持退役 Broker 注销（`unregisterBroker`）。独立授权，核对目标 Broker 已离线且不再承载副本或确认风险，提交后回读集群 Broker 列表。 |
| 2026-12-13 | 5 · 第二十批 | 完成退役 Broker 注销与集群页在线/已隔离 Broker 展示。通过真实四节点 Kafka 4.4.0 集群（SASL/SCRAM + ACL、启用 ELR）验证在线与未注册拦截、独立授权、存量角色升级、集群数据权限、Kafka `DESCRIBE`/`ALTER` ACL、无副本节点 HTTP 注销与承载 ELR/单副本节点浏览器风险确认注销，并经 Kafka `ClusterTool` 与 `TopicCommand` 独立回读核实。JDK 17 和内存 H2 下 179 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 下一项建议支持 Controller 注销（`unregisterController`）。单独检查 `metadata.version ≥ 4.4-IV2`，独立授权，拦截注销当前活跃 Controller，核对是否仍在仲裁 Voter 列表中，确认后回读核实。 |
| 2026-12-13 | 5 · 第二十一批 | 完成 Controller 注销与已注册 Controller 列表核对。通过真实 `4.4-IV2` 三节点动态仲裁集群和 `4.4-IV1` 集群验证版本门禁、活跃 Leader 拦截、`bootstrap.controllers` 跨集群 ID 校验、独立授权、存量角色升级、集群数据权限、Kafka `DESCRIBE`/`ALTER` ACL、Voter 风险确认浏览器注销及已移出仲裁停机节点 HTTP 注销，并经 Kafka `ClusterTool` 独立回读核实。JDK 17 和内存 H2 下 185 项测试通过，前端类型检查和生产构建通过，已核对 ZIP、tar.gz 内的 JAR 和全部 26 个前端文件。 | 阶段 5 及本次 Kafka 4.4.0 升级计划项已全部完成。后续按需开展新需求迭代或回归维护。 |
| 2026-12-13 | 2 · 1.3.0 发布前回归 | 185 项测试、前端构建、双格式发行包比对及关键业务回归通过。修复 Linux 启动脚本的 Java 版本检查。Linux 删除、清理与重启通过，Windows 原生 Broker 经管理台和 Kafka 命令行均复现目录重命名失败。 | 保留 Windows 风险提示，待 Broker 或环境变化后复测删除与重启。 |

后续每完成一个可验证的工作项，更新阶段状态并补一行进度，写明实际执行的验证、结果与尚待处理的问题。
