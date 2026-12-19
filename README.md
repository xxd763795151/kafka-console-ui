# kafka可视化管理平台
一款轻量级的kafka可视化管理平台，安装配置快捷、简单易用。  
为了开发的省事，没有国际化支持，页面只支持中文展示。  
用过rocketmq-console(rocketmq-dashboard)吧，对，前端展示风格跟那个有点类似。

## 版本说明

当前管理台版本为 **1.3.1**，Kafka 内核为 **4.4.0**。如果你的集群使用 Kafka 3.5 或更早版本，可以从 [Releases](https://github.com/xxd763795151/kafka-console-ui/releases) 下载管理台 **1.2.0**。

### 1.3.1 主要变更与升级说明

- **跨集群转发与安全脱敏**：跨集群消息转发支持按源/目标连接配置与超时独立执行，开启集群数据权限时双向校验访问权；操作日志和错误响应统一脱敏，不再回显请求体、凭据或原始异常。
- **接口下线与数据库兼容**：移除跨集群位点对齐及同步对应的四个接口（`POST /op/sync/min/offset/alignment`、`GET /op/sync/alignment/list`、`DELETE /op/sync/alignment`、`POST /op/sync/consumer/offset`）。新初始化 H2 不再创建 `T_MIN_OFFSET_ALIGNMENT`，已有库升级保留原表与数据且不自动删表；单集群位点管理、跨集群单条消息转发及控制台数据导入导出不受影响。
- **Consumer 独占与检索资源限制**：Consumer 改为每次操作独占创建并限时关闭，`kafka.config.cache-consumer-connection` 仅作兼容保留（设为 `true` 时启动输出警告，不再复用连接）。消息检索强制 `enable.auto.commit=false`，并实施扫描量（默认 5,000 / 上限 100,000）、返回量（上限 5,000）、列表摘要体积（1 MiB）与查询耗时（最长 15 秒）限制。
- **消费状态按需查询与缓存隔离**：消息详情改为按需查询指定消费组或全部可见组（达到 `kafka.config.consumer-confirm-threshold` 默认 50 组需二次确认，上限 1,000 组）；Topic 消费详情批量查询位点、按连接与授权范围隔离候选组缓存并合并同范围并发刷新。
- **集群测试连接**：新增/编辑集群支持保存前测试连接（不写库、不切换当前集群，支持可选 `bootstrap.controllers` 连通性与集群 ID 核对，并支持 `kafka.config.allowed-bootstrap-addresses` 入口限制）。
- **消息详情、发送与检索导出**：消息详情支持浏览器端 JSON 格式化/高亮、Hex/Base64 视图、有序消息头复制、编辑后发送与显式 Tombstone 发送；消息检索支持快捷时间、每分区最近 N 条、Key 过滤、正文 RE2/J 正则过滤（超过 64 KiB 跳过正则并提示），以及浏览器端 JSON/CSV 导出已加载全部分页的 8 个摘要字段（不含正文和消息头，不产生额外 Kafka 请求）。

## 页面预览

点击[查看菜单页面](./document/overview/概览.md)，预览各个页面。

## 集群迁移支持说明
当前主分支及日后版本不再提供消息同步、集群迁移及跨集群消费位点对齐/同步功能，如有需要，查看：[集群迁移说明](./document/datasync/集群迁移.md)。

跨集群位点对齐及同步对应的四个 HTTP 接口已移除：`POST /op/sync/min/offset/alignment`、`GET /op/sync/alignment/list`、`DELETE /op/sync/alignment` 和 `POST /op/sync/consumer/offset`。新初始化的 H2 数据库不再创建 `T_MIN_OFFSET_ALIGNMENT` 表；升级已有数据库时会保留旧表与历史记录，应用不再读写也不会自动删表。单集群消费位点查询与重置、消费组管理、跨集群单条消息转发及控制台数据导入导出不受影响。
## ACL说明
最新代码运行即可看到acl菜单，将权限管理和认证的用户管理（SASL_SCRAM)进行了分离。分离之后，支持只开启SASL_SCRAM认证的时候（未开启鉴权），用户变更操作。或者使用其它认证机制下的权限管理操作（可视化的权限管理），但是可视化的认证用户管理目前只支持Scram。

v1.0.6版本之前，如果kafka集群启用了ACL，但是控制台没看到Acl菜单，可以查看：[Acl配置启用说明](./document/acl/Acl.md)

*不支持从v1.0.x平滑升级v1.1.x*

## 功能支持

![Kafka 管理台功能一览，涵盖多集群与 KRaft 管理、Topic、消息、消费组、副本与事务、客户端限流与遥测、ACL 和控制台权限](./document/img/功能特性.png)

[查看高清图](./document/img/功能特性.png) · [查看可编辑的 SVG 源图](./document/img/功能特性.svg)

## 安装包下载

请前往 [Releases](https://github.com/xxd763795151/kafka-console-ui/releases) 下载对应版本的安装包。

## 快速使用
> **使用 Windows 原生 Kafka Broker 时，请避免在重要集群上删除 Topic。** 在 Windows 11 的 Kafka 4.4.0 单节点测试中，管理台和 Kafka 命令行均收到删除成功的答复，随后 Broker 重命名分区目录失败并退出。该风险与 Broker 的运行环境有关。详见[发行包回归记录](./document/develop/archive/Kafka-4.4.0升级计划与进度.md#130-发布前回归)。

### Windows
1. 解压缩zip安装包  
2. 安装 JDK 17 或更高版本，将 `JAVA_HOME` 指向 JDK 安装目录。
3. 进入bin目录, 双击执行`start.bat`启动; 如果使用PowerShell, 也可以选择运行`start.ps1`启动
4. 停止：直接关闭启动的命令行窗口即可

### Linux或Mac OS
```
# 解压缩
unzip kafka-console-ui.zip
# 进入解压缩后的目录
cd kafka-console-ui
# 启动
sh bin/start.sh
# 停止
sh bin/shutdown.sh
```

### Docker

从 [Docker Hub](https://hub.docker.com/repository/docker/xiaodonggg/kafka-console-ui) 拉取镜像并启动管理台。

```shell
docker pull xiaodonggg/kafka-console-ui:1.3.1
docker run -d --name kafka-console-ui --restart unless-stopped -p 127.0.0.1:7766:7766 -v kafka-console-ui-data:/app/data -v kafka-console-ui-logs:/app/logs xiaodonggg/kafka-console-ui:1.3.1
```

上述命令仅开放本机访问，并使用 Docker 命名卷保存管理台数据和日志。添加 Kafka 集群时，请填写容器内可访问的 Broker 地址。更多配置见 [Docker Compose 部署说明](./document/deploy/docker部署.md)。

### 访问地址
启动完成，访问：http://127.0.0.1:7766

### 配置集群
第一次启动时，如果还没有配置 Kafka 集群，主页会提示“暂无可用集群”。

集群配置如下：
1. 点击页面上方导航栏的 [运维] 菜单
2. 点击集群管理下的 [集群切换] 按钮
3. 在弹框里点击 [新增集群]
4. 然后输入kafka集群地址和一个名称（随便起个名字）
5. 点击提交便增加成功了
6. 在新增集群所在行点击 [切换]，或点击页面右上角“当前集群”旁的标签，在下拉列表中按名称搜索并选择集群。

切换后，当前页面会重新加载所选集群的数据。刷新浏览器时，如果上次选择的集群仍然可见，控制台会恢复该选择。

启用登录认证后，拥有“集群切换 → 切换”权限的用户可以使用下拉框，其他用户只能查看当前集群名称。设置 `auth.enable-cluster-authority: true` 后，下拉框只列出分配给当前用户任一角色的集群。关闭该选项时，下拉框列出全部集群。

在新增集群的时候，除了集群地址还可以输入集群的其它属性配置，比如请求超时，ACL配置等。如果开启了ACL，切换到该集群的时候，导航栏上便会出现ACL菜单，支持进行相关操作（目前是基于SASL_SCRAM认证授权管理支持的最完善，其它的我也没验证过，虽然是我开发的，但是我也没具体全部验证这一块功能，授权部分应该是通用的）

连接 Kafka 时以表单中的集群地址为准，附加属性中的 `bootstrap.servers` 不会覆盖该地址。首页的默认客户端属性只显示属性名，属性值以星号显示。

在“运维 → 集群切换”新增或编辑连接时，填写 Broker 地址和属性后可以点“测试连接”。测试无需先选中集群，也不会保存配置或切换集群。修改地址或属性后，请重新测试。测试通过后仍需点击“保存”。

- 地址使用 `host:port`，多个地址用逗号分隔。属性按每行 `key=value` 填写。默认请求超时 5 秒，整次测试最多等待 15 秒。显式配置 `bootstrap.controllers` 时，管理台用同一套认证属性单独连接 Controller，核对两端的集群 ID。旧版 Broker 不支持查询隔离状态时显示“未知”。
- 新增、编辑和测试连接时，表单限制自定义扩展类、配置提供器、外部命令和 URL 属性。JAAS 仅接受单个内置的 PLAIN、SCRAM、Kerberos 或 OAuthBearer 登录模块。已有连接不会自动改写，重新保存时会按上述规则校验。

跨集群转发单条消息时，控制台用源集群的连接读取消息，再用目标集群的认证及超时配置发送。启用登录认证后需要“消息转发”权限，启用集群数据权限后还需同时有权访问两个集群。“相同分区”选“是”时，目标 Topic 必须存在对应分区。选“否”时，由目标 Producer 选择分区。

## 常用配置说明

发行包配置文件位于 `config/application.yml`（源码路径为 `src/main/resources/application.yml`），修改配置后重启生效。使用 Docker 运行时，也可以通过 Spring Boot 环境变量覆盖（例如 `-e SERVER_SERVLET_CONTEXT_PATH=/kc`、`-e AUTH_ENABLE=true`）。

| 配置项 | 默认值 | 说明及使用建议 |
| --- | --- | --- |
| `server.servlet.context-path` | `/` | 应用上下文路径，支持自定义为单级或多级前缀（如 `/kc`、`/ops/kc`）。修改后需通过对应前缀访问（如 `http://127.0.0.1:7766/kc/`），根路径 `/` 不会自动跳转；同一份发行包无需重新构建前端即可直接生效。 |
| `kafka.config.cache-admin-connection` | `true` | 是否缓存 Kafka `AdminClient` 连接。关闭时每次请求都会重新建连；开启可显著提升查询速度（尤其是开启 ACL/认证的集群）。 |
| `kafka.config.allowed-bootstrap-addresses` | 空列表 | 限制表单中每个 Broker 和 Controller 入口，示例为 `["broker.example.com:9092", "controller.example.com:9093"]`。空列表允许任意有效入口。按主机名和端口匹配，若要限制 DNS 解析后的 IP 或 Kafka 返回的其他节点，请在部署环境配置出站网络规则。 |
| `kafka.config.cache-producer-connection` | `false` | 是否缓存 Kafka `Producer` 连接。频繁通过管理台发送、重发消息时可按需开启。 |
| `kafka.config.cache-consumer-connection` | `false` | 兼容保留配置项（已停用）。为避免并发检索串扰，Consumer 已改为每次操作独占创建并在结束后关闭；旧配置为 `true` 时仅在启动时输出行为变更警告，不再复用连接。 |
| `kafka.config.consumer-confirm-threshold` | `50` | 消息详情点击“查询全部消费组”时，可见组数达到该值需二次确认。结果仅显示在当前 Topic 有提交记录的组，进度按消息所在分区判断。设为 `1` 可对所有非空查询弹窗。超过 1,000 组时请按消费组 ID 查询。 |
| `auth.enable` | `false` | 是否开启登录认证与角色权限控制。设置为 `true` 后需先登录才能访问管理台，且导航栏会显示“用户”菜单（初始账号说明见下方[登录认证和权限](#登录认证和权限)）。 |
| `auth.expire-hours` | `24` | 登录 Token 有效期（单位：小时），开启 `auth.enable` 后生效。 |
| `auth.hide-cluster-property` | `true` | 是否隐藏集群属性信息。开启登录认证后，若当前用户没有“集群切换 → 编辑”权限，则无法查看集群的附加属性；对接开启 ACL 的集群时建议保持开启，避免暴露认证凭据。 |
| `auth.enable-cluster-authority` | `false` | 是否启用集群级数据权限。开启后仅允许查看分配给当前用户角色的集群；关闭时即使配置了集群角色关系也不生效，所有用户均可看到全部集群。 |
| `log.print-controller-log` | `true` | 是否打印操作日志。记录操作人（开启认证时）、操作名称、结果及耗时，省略请求参数、响应内容和异常详情。 |

在 Topic 的“消费详情”中，管理台按连接配置、用户、角色和集群授权分别缓存候选消费组 ID。查到相关组时缓存 120 秒，完整扫描无匹配时缓存 10 秒。“刷新”会重新查询候选组的位点、成员和积压。要立即发现新增消费组，请点击“重新扫描消费组”。消息详情的全量查询仍按当前可见的全部消费组计数。

## 消息检索与导出

在「消息 → 按时间或最近 N 条查询」中，可以选择最近 5 分钟、15 分钟、1 小时、6 小时或今天，也可以按分区查看最新消息。两种方式都使用 `message:search-time` 权限。

- **每分区最近 N 条**支持多选分区，默认每个分区取 50 条，范围为 1 至 1,000。控制台在查询开始时固定分区末端，遇到位点空洞会向前补查。每分区最多回溯 10,000 个位点、32 段。结果按分区分组，分区内按位点倒序。展开分区明细可查看已读到起点、已取满或中断等状态。
- **先取窗口，再过滤**。例如选两个分区、每分区取 10 条再查 Key，最多检查 20 条可见消息。即使没有命中，也不会为凑够 10 条匹配结果继续向前查找。
- **Key 和正文**支持 String 包含匹配和 Integer、Long、Float、Double 精确匹配。String 正文可选 RE2/J 正则，表达式最多 256 个字符。正文超过 64 KiB 时跳过正则匹配并提示跳过条数。按消息头过滤时，值留空可检查指定的 Key 是否存在。

检索禁用自动提交（`enable.auto.commit=false`）。按时间或最近 N 条查询时，所有分区共享扫描上限（默认 5,000 条，最高 100,000 条）、返回上限（5,000 条）、摘要估算大小上限（1 MiB）和查询时限（最高 15 秒，保留更短的 `request.timeout.ms`）。遇到限制或部分分区失败，页面会说明原因，此时返回条数仅代表已查到的结果。

**导出 JSON / CSV** 会在浏览器中保存已加载的全部分页摘要。按偏移查询的列表也可导出。字段包括 Topic、分区、位点、毫秒时间戳、Key 预览、截断标记以及 Key 和正文各自的序列化字节数。预览按 UTF-8 读取最多 256 字节，大小不含消息头和协议开销，`-1` 表示 null。导出不会再请求 Kafka，也不包含正文和消息头。CSV 会给可能被表格软件当成公式的文本加单引号前缀，JSON 保留原始摘要文本。

## 消息详情与发送

在消息详情中，可以按 String、Hex、Base64 等格式查看 Key 和正文。JSON 格式化在浏览器中完成，保留大整数和重复字段。消息头按写入顺序展示，复制全部消息头时会保留重复键和空值。

| 操作 | 权限 | 发送内容 |
| --- | --- | --- |
| 原样重发 | `message:resend` | 从原 Topic、分区和位点重新读取 Key、正文和消息头的原始字节，发回原分区。切换展示格式不影响重发。 |
| 编辑后发送 | `message:send` | 将两种视图都切换到 String。正文非 null，且 Key、正文和消息头都能无损转为 UTF-8 文本时，可用原文预填表单并修改。切换集群会清空草稿。 |
| 在线发送 | `message:send` | 留空的文本框发送空字符串，输入 `null` 发送四个字符。Key 和消息头值可以勾选 `null`。未填写的新消息头行会忽略。 |

**Tombstone** 用于发送正文为 `null` 的消息。请填写非空 Key，并在确认框中核对 Topic、分区和 Key。对开启日志压缩的 Topic，请确保分区与原消息一致。调用 `POST /message/send` 时需要同时传入 `"tombstone": true` 和 `"body": null`。

## 技术栈版本要求
* JDK版本：最低要求 JDK 17
* Node版本：最低要求 Node v24.13.0
* Spring Boot版本：4.1.0
* 当前源码和发行包使用 Kafka 4.4.0 客户端，已在 Kafka 4.4.0 KRaft 集群验证。1.3.1 迭代规划与回归记录见[演进规划与进度](./document/develop/演进规划与进度.md)，历史 4.4.0 升级记录与 Windows 联调限制见[升级计划与回归记录](./document/develop/archive/Kafka-4.4.0升级计划与进度.md)。
* 前端技术栈：Vue 3 + TypeScript + Vite + Ant Design Vue 4.x
## 监控
仅提供运维管理功能，监控、告警需要配合其它组件，如有需要，建议请查看：https://blog.csdn.net/x763795151/article/details/119705372

## 源码打包
如果想通过源码打包，查看：[源码打包说明](./document/package/源码打包.md)

## 本地开发
如果需要本地开发，开发环境配置查看：[本地开发](./document/develop/开发配置.md)

## 登录认证和权限
1.0.7版本及之前，主分支不支持登录认证，感谢@dongyinuo 同学开发了一版支持登录认证，及相关的按钮权限（主要有两个角色：管理员和普通开发人员）。  
在分支：feature/dongyinuo/20220501/devops 上。  
如果有需要使用管理台登录认证的，可以切换到这个分支上进行打包，打包方式看 源码打包 说明。  
该旧分支的默认登录账户为 `admin/kafka-console-ui521`。

1.3.0 起默认关闭登录认证。如需开启，请在 `config/application.yml` 中按以下示例配置。使用 Docker 时，可在 `docker run` 的镜像名前添加 `-e AUTH_ENABLE=true`。
```yaml
# 权限认证设置，设置为true，需要先登录才能访问
auth:
  enable: true
  # 登录用户token的过期时间，单位：小时
  expire-hours: 24
```
新建数据库的两个初始账号为 `super-admin` 和 `admin`，初始密码均为 `123456`。首次使用请分别登录并在个人设置中修改密码。普通管理员默认无权增删用户、升级集群特性、增减 Voter、注销 Broker 或 Controller。升级已有数据库时，`auth.reload-permission=true` 会重新加载权限定义，已有角色需在角色管理中按需分配新权限。

注意：不开启登录认证，页面不显示用户菜单，正常现象。


## DockerCompose部署
感谢@wdkang123 同学分享的部署方式，如果有需要请查看[DockerCompose部署方式](./document/deploy/docker部署.md)

