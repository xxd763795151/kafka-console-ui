# kafka-console-ui 开发约定

本文件适用于整个仓库。当前迭代规划、验收条件和开发进度见[演进规划与进度](document/develop/演进规划与进度.md)（已完成的 Kafka 4.4.0 升级记录归档于[历史升级计划](document/develop/archive/Kafka-4.4.0升级计划与进度.md)）。本地 IDE 和运行环境的设置见[开发配置](document/develop/开发配置.md)。

## 从哪里改

| 工作内容 | 仓库入口 |
| --- | --- |
| Kafka 请求、客户端生命周期、集群连接配置 | 先看 [KafkaConsole.java](src/main/java/io/github/xxd763795151/kcu/client/KafkaConsole.java) 和 [ClientCacheKey.java](src/main/java/io/github/xxd763795151/kcu/client/ClientCacheKey.java)。业务 Console 统一放在 [client](src/main/java/io/github/xxd763795151/kcu/client/) 目录 |
| HTTP 接口、业务编排、返回字段 | `src/main/java/io/github/xxd763795151/kcu/` 下的 `controller/`、`service/` 和 `beans/` |
| 页面、路由、前端 API | `ui/src/views/`、`ui/src/router/index.ts`、`ui/src/utils/api.ts` |
| 应用配置与 H2 初始化 | `src/main/resources/application.yml`、`src/main/resources/db/` |

业务服务在 `service/` 定义接口，在 `service/impl/` 放置带 `@Service` 的实现类，Controller 按接口注入。共享数据对象和工具类按职责放入 `beans/` 和 `utils/`。

## 修改 Kafka 功能

- 从页面操作沿已有调用路径查到 Kafka 请求。迁移时核对请求参数、返回字段和失败场景，尤其是批量操作中部分分区成功的情况。
- 优先使用 `org.apache.kafka.clients.admin.Admin` 等公开客户端接口。遇到 Kafka 内部类或命令行工具迁移时，先确认调用方实际需要的行为，再决定替代实现。
- 复用当前选中集群的连接属性、认证配置、超时和客户端生命周期。涉及两个集群的操作，分别核对源和目标，保留各自的连接上下文。
- 新增受权限控制的操作时，参考同类接口的后端 `@Permission`、前端 `v-action` 和权限数据。涉及存量 H2 数据的变更，要验证已有用户、角色及集群配置仍可使用。

## 验证入口

若当前工作区存在 `document/develop/kafka-4.4.local.md`，查阅 Kafka 4.4 源码或进行集群联调前可从中获取本机源码位置、启动命令和管理台连接参数。

| 用途 | 命令和条件 |
| --- | --- |
| 后端编译 | 在根目录执行 `mvn compile`，使用 JDK 17。 |
| 后端测试 | 在根目录执行 `mvn test`，可用 `-Dtest=类名` 指定测试。部分 Spring 测试会读取集群或操作 H2，运行前确认测试环境。 |
| 前端检查 | 在 `ui/` 下使用 Node.js 24.13.0 或更高版本；首次执行 `npm ci`，再执行 `npm run build`，同时完成类型检查和 Vite 构建。 |
| 发行包 | 在根目录执行 `mvn -Pdeploy package`，检查 `target/` 下的可执行 JAR 和发行压缩包。`package.bat` 会跳过测试，测试结果需单独核对。 |

进行升级开发时，在计划文件中更新对应阶段、实际验证结果和下一步。提交文档使用仓库相对链接，个人源码路径、构建缓存和测试集群凭据保留在本机。
