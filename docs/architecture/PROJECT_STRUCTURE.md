# 项目结构与源码快速地图

## 一句话理解

这是一个 Java 21 + Spring Boot 的模块化单体：`bot/admin` 连接微信 iLink，`ai` 负责 Agent 编排与外部模型端口，`fashion` 负责衣橱和搭配领域闭环，`persistence` 提供会话/资产等共享持久化。它不是微服务，也不是当前已启用的多 Agent。

## 1. 顶层包职责

```text
com.example.ykdsummer
├── YkdSummerApplication.java    Spring Boot 入口
├── admin/                       多托管 iLink 实例、管理站和安全会话
├── ai/                          模型网关、ToolCatalog、路由、工具循环、MCP/媒体端口
├── bot/                         iLink 消息、媒体解析、批处理、发送与 SDK 生命周期
├── common/                      跨模块且足够稳定的安全/基础设施能力
├── fashion/                     衣橱、搭配、检索、候选、试穿的核心业务
├── persistence/                 会话、资产、Redis 操作状态等共享持久化
├── reminder/                    定时提醒、Outbox/恢复/幂等调度
├── search/                      通用搜索适配
├── storage/                     本地工作目录和清理
└── weather/location/...         外部业务 API 适配与普通工具示例
```

“模块化单体”指一个 JVM、一个 Maven module、一个部署包，但用 package、Port 和 ArchUnit 约束依赖方向。当前规模下，这比先拆微服务更容易保证事务、一致性和调试效率。

## 2. AI/Agent 层

```text
ai/
├── config/          模型、超时、图像、路由开关等配置
├── evaluation/      多 Agent 准入策略，不是运行时多 Agent
├── mcp/             默认关闭的 MCP 懒连接适配器
├── model/           模型消息、附件和 Tool evidence DTO
├── orchestration/   ToolCatalog、Registry、有界循环、TurnContext、trace
├── port/            RemoteMediaPort、McpCapabilityPort 等外部边界
├── service/         Chat/Responses/Vision Gateway、混合路由、证据策略
└── tool/            Spring AI @Tool 的入口适配器
```

最重要的阅读顺序：

1. `AgentToolCatalog`：工具的 domain、risk、evidence、capability package、执行方式。
2. `ToolRegistry`：从 Spring callback 收集并用 Catalog fail-fast 校验。
3. `LlmToolRoutePlanner`：根据用户目标与上下文生成结构化 RoutePlan，信息不足时追问。
4. `AgentCapabilityCompiler` 与 `SpringAiChatCompletionsGateway`：按状态、证据和风险编译本轮工具集合，再交给主模型。
5. `BoundedToolCallingManager`：限制“模型 -> 工具 -> 模型”轮数。
6. `AgentTurnContext`/`AgentTurnTraceRecorder`：贯穿 route、model、tool、send 的 trace。

LLM 不能直接访问数据库。它只能在本轮白名单里提出 Tool Call；Java 工具再检查当前用户范围、状态和参数，执行 JDBC/Qdrant/外部 API。

## 3. Fashion 领域层

```text
fashion/
├── domain/          纯 Java 值对象、意图、来源边界和状态转换规则
├── application/     用例编排：入库、搭配、检索、版本、证据门禁
├── identity/        external user -> app_user_id 的范围解析
├── persistence/     JDBC/MySQL 与 Qdrant 适配器
├── tool/            面向 Agent 的服装 Tool adapter
├── runtime/         短期运行状态
├── config/          业务配置
└── web/             必要的 HTTP/验收入口
```

最值得深读的两套状态：

- `ConversationTurnStateMachine`：进程内、短期，描述一轮对话从接收到发送。
- `FashionWardrobeStateMachine`：数据库业务对象的持久生命周期，决定候选能否提交、确认、取消、过期。

前者重启后可以丢失；后者不能依赖 JVM 内存。这种分层比“把所有状态都放 Redis/数据库”更准确。

## 4. 微信入口的一条完整链路

```mermaid
sequenceDiagram
    participant W as 微信/iLink
    participant M as ManagedBotInstanceManager
    participant B as ILinkTextMessageBatcher
    participant R as ILinkReplyService
    participant A as AI Gateway
    participant T as Tool callback
    participant D as MySQL/Qdrant/Provider
    participant S as ILinkSendCoordinator

    W->>M: MessageItem(text/image/ref/...)
    M->>M: 去重、限流、scoped user、generation++
    M->>B: 同用户消息进入 2s 静默/15s 上限批次
    B->>R: 合并后的 MessageItems + batchId
    R->>A: 用户内容 + 持久上下文 + 媒体资产
    A->>A: RouteDecision -> CapabilitySet
    A->>T: LLM 在白名单内提出 Tool Call
    T->>D: 真实业务查询/写入/外部调用
    D-->>T: 持久 ID 与证据
    T-->>A: Tool result
    A-->>R: 最终回复
    R->>M: ILinkReply
    M->>M: generation 再校验
    M->>S: 串行、重试、发送
    S-->>W: 文字/图片/文件
```

## 5. 数据放在哪里

| 数据 | 事实源 | 不能怎么做 |
| --- | --- | --- |
| 用户身份 | MySQL `app_users` + scope resolver | 不能让模型自己传/记内部用户 UUID |
| 会话文本 | `chat_conversations/chat_messages` | 不保存图片 Base64 当历史事实 |
| 图片/文件 bytes | OSS 或本地资产目录 | MySQL 只保存归属、版本和元数据 |
| 正式衣橱 | MySQL wardrobe item | 不由“识别成功”直接创建 |
| 临时候选/抠图任务 | MySQL，30 分钟生命周期 | 不能长期残留污染后续上下文 |
| 公共/个人语义召回 | Qdrant + MySQL 范围校验 | 不能只按文本相似度忽略 owner/source |
| 消息去重/短期运行数据 | Redis，可降级 | 不保存原始用户 ID 作为可读 key |
| conversation generation | JVM Caffeine cache | 不是持久业务版本，重启不恢复 |

## 6. 外部系统边界

- 模型：Chat Completions、Responses、Vision Gateway。
- 图片：`RemoteMediaPort -> SafeRemoteMediaClient`，统一 SSRF、大小、类型和超时。
- MCP：`McpCapabilityPort -> McpConnectionManager`，默认关闭、首次调用连接、连接错误刷新一次。
- 数据库：Repository/Store 端口后接 JDBC/MySQL；Qdrant 是检索适配器，不是业务事实源。
- 渠道：iLink SDK 被 Manager/Reply/Send 边界包围，业务层不应到处直接调用 SDK。

## 7. 测试地图

| 想验证什么 | 测试 |
| --- | --- |
| 领域依赖方向 | `ModularArchitectureTest` |
| V1～V44 可重建和外键 | `MySqlMigrationContainerTest` |
| 工具元数据完整/不重复 | `AgentToolCatalogTest` |
| 结构化计划解析与授权 | `LlmToolRoutePlannerTest`、`AgentCapabilityCompilerTest` |
| 主链澄清、重试与失败关闭 | `SpringAiChatCompletionsGatewayContractTest` |
| 多 Agent 是否值得上线 | `MultiAgentAdmissionPolicyTest` |
| 会话状态和旧 generation | `ConversationTurnStateMachineTest` |
| 衣橱合法状态转换 | `FashionWardrobeStateMachineTest` |
| trace 上下文 | `AgentTurnContextTest` |

真实模型、Qdrant、OSS 和个人 MySQL 由环境变量显式启用的 Live Probe 覆盖，默认 CI 不读取个人 secret。

## 8. 新功能应放哪里

| 需求 | 推荐位置 |
| --- | --- |
| 新的业务规则/状态转换 | 对应领域 `domain` |
| 一个完整用例 | `application`，依赖 Port 而非渠道 SDK |
| 新 Agent Tool | 业务用例 + `tool` adapter + `AgentToolCatalog` metadata + route/eval |
| 新模型/检索/媒体供应商 | 现有 Port 的 adapter；没有真实替换点时不滥造 interface |
| 新微信消息类型 | `bot/message` 解析，统一进入 batch/reply |
| 新数据库表 | 新 Flyway 版本；当前 next version 必须从 V45 起且先备份真实 V44 |
| 新多 Agent reviewer | 先端到端 A/B，通过 `MultiAgentAdmissionPolicy` 后再加 runtime flag |

## 9. 运行目录与安全边界

- `.ilink/`：登录 token 和 cursor，敏感且 Git ignored。
- `.documents/`：临时文件处理数据。
- `target/`：构建和 `agent-eval/report.json`，可重新生成。
- `application-local.properties`：本机 secret，Git ignored。
- `.idea/`：IDE 配置，不是业务源码。

`/api/**` 默认只能从 loopback 访问；管理站默认绑定 `127.0.0.1:8081`。如果要暴露到公网，必须先增加正式认证、可信代理、限流和审计，不能只把 localhost 开关关掉。
