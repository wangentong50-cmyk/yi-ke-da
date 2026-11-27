# Java + Agent 项目架构审计与升级路线

> 审计日期：2026-08-13
>
> 当前主工作区：`D:/YKD-summer`，分支 `wangentong`（包含未提交增强）
>
> 对照工作区：`D:/YKD-summer-dev-audit`，提交 `origin/dev@26b162c`
>
> 本文只给出审计结论和可选路线，不代表已经合并分支或修改生产代码。

## 1. 先说结论

这个项目已经不只是“调用一次大模型 API”的 Demo。当前线最有价值的部分是：

- 用户数据隔离、真实衣橱事实和持久化业务 ID；
- 个人衣橱与公共参考数据的检索边界；
- 图片证据门禁、候选/抠图/确认状态机；
- 15 秒多模态批处理、generation 旧回复抑制；
- 异步任务幂等、旧版本结果抑制、定时任务恢复；
- 数量较多的业务回归、检索实验和真实环境 Probe。

远程 `dev` 最有价值的部分是：

- 明确的 Coordinator、Stylist、Critic、Trend 多 Agent 调用图；
- `@AgentTool` 默认拒绝式工具发现；
- MCP 懒连接、断线刷新和一次重试；
- RAGFlow provider、用户反馈到偏好画像的闭环；
- API 本机门禁、令牌 AES-GCM 等安全骨架；
- GitHub Actions 工作流骨架。

两边都不是完整赢家。`dev` 的“框架感”和展示性更强，当前线的事实一致性、业务闭环和测试证据更强。

**推荐方案不是把当前线整体换成 dev，也不是把两个分支直接 Git merge，而是以当前线为主干做模块化单体，把 dev 中被验证有价值的机制逐项移植。** 多 Agent 只作为复杂请求的可选审查子流程，不作为所有请求的必经主链。

## 2. 什么叫“大框架成功”

项目变大不等于架构成功。微服务数量、Agent 数量、工具数量都不能单独证明质量。

本项目的架构成功至少要同时满足六件事：

1. **正确**：用户 A 的衣服绝不能出现在用户 B 的结果中；未确认草稿不能直接成为正式衣橱事实。
2. **可恢复**：服务重启、模型超时、异步图片迟到时，任务不会重复、复活或覆盖新版本。
3. **可解释**：能回答这一轮为什么走衣橱工具、为什么拒绝描述旧图、为什么开放或拒绝某个 Tool。
4. **可度量**：能看到 route、tool、retrieval、model、task 的成功率、耗时、成本和失败原因。
5. **可演进**：增加一个检索 provider、渠道或 Tool，不需要同时修改五份名单和一整页关键词分支。
6. **可验证**：干净机器执行 CI 就能重现核心单测、数据库集成测试和 Agent 场景评测。

如果只是增加四个 Agent，却没有数据边界、评测、幂等和 trace，项目只会变慢；如果只有很多确定性规则，却无法扩展和解释，也会逐渐变成难维护的条件树。

## 3. 两条实现的证据化对比

| 维度 | 当前 `wangentong` 工作树 | 远程 `origin/dev` | 判断 |
| --- | --- | --- | --- |
| 领域事实 | 持久 ID、候选锚点、确认状态、发送绑定、pending action 较完整 | 统一 `fashion_consultant` 更偏结果编排 | 当前更强 |
| 多 Agent | 单对话 Agent + 混合路由 + 多 Tool | Stylist -> Critic/Trend -> Coordinator | dev 展示更强 |
| 工具控制 | 细粒度领域白名单，但 ToolSet/Registry 两份事实源 | `@AgentTool` 默认拒绝，但 group 仍是静态 Map | 各有缺口 |
| 路由 | 结合媒体、候选状态、意图和词典；业务边界细 | 统一门面降低外层工具选择复杂度 | 当前更准确，维护成本偏高 |
| RAG | Qdrant 个人/公共来源隔离、holdout/修正/shadow 证据多 | RAGFlow HTTP provider 与多样性采样 | 当前数据治理更强，dev provider 扩展更直观 |
| 异步/并发 | generation、版本幂等、迟到结果抑制、30 分钟临时生命周期 | Agent Future 超时、并行 Critic/Trend、MCP 重连 | 关注点不同，当前业务并发更强 |
| 用户画像 | 主要使用真实衣橱和会话上下文 | 反馈经 LLM 抽取偏好并持久化 | dev 有闭环雏形，但缺衰减/撤销/校准 |
| 安全 | 管理端安全和 SessionCipher | 另有 API localhost filter、TokenCipher | dev 覆盖更多，但仍是本地 Demo 级默认 |
| 测试 | 本轮实跑 782 tests，0 failure/error，94 skipped | 实跑 430 tests，13 个 DB 环境 context errors，42 skipped | 当前默认回归更稳 |
| CI | 当前快照无 workflow | 有 `mvn -B verify`，但不触发 dev 且无 MySQL/Testcontainers | dev 有骨架，尚未闭环 |
| 可观测性 | 日志较多，缺统一业务 trace/metric | Spring AI Observation 接入点，子 Agent trace 仍不完整 | 两边都需升级 |

### 3.1 代码规模不是结论，但能说明复杂度分布

| 指标 | dev | 当前工作树 |
| --- | ---: | ---: |
| 主代码 Java 文件 | 373 | 414 |
| 主代码行数 | 35,798 | 44,513 |
| 测试 Java 文件 | 141 | 231 |
| `@Test` 方法静态计数 | 430 | 730 |
| 测试代码行数 | 11,927 | 23,035 |
| Flyway migration | 23 | 29 |

当前一级包中约有 194 个 `fashion` 文件、95 个 `ai` 文件；dev 约有 125 个 `fashion`、111 个 `ai`。这说明 current 更像“服装领域系统”，dev 更像“Agent 平台演示”。

### 3.2 远程 dev 的多 Agent 是真的，但不应无条件成为主链

dev 的主要调用关系是：

```mermaid
flowchart LR
    U["用户请求"] --> F["fashion_consultant 门面 Tool"]
    F --> Q["Query Analyzer + RAG + Profile"]
    Q --> S["Stylist Agent"]
    S --> D{"是否复杂请求"}
    D -- "否" --> C["Coordinator Agent"]
    D -- "是" --> CR["Critic Agent"]
    D -- "是" --> T["Trend Agent"]
    CR --> C
    T --> C
    C --> R["最终建议与图片"]
```

优点：角色清楚、可讲并行、可讲分级降级，面试展示很好。

代价：复杂请求会多次调用模型，延迟、token 成本和故障点增加；子 Agent 被包在一个外层 Tool 内，外层日志不天然说明每个结论用了什么证据。源码还需要在 Coordinator 生成的 outfit ID 不存在时回退 RAG hit ID，这说明多 Agent 会引入新的事实身份纠偏问题。

所以正确用法是：**普通查看、保存、确认、查询继续走确定性业务链；只有开放式复杂穿搭建议才进入可选 ReviewWorkflow。**

### 3.3 当前路由不是纯关键词，但已经需要结构化升级

当前 `FashionToolRouteSelector` 会综合：

- 当前文本和 `FashionRequestIntent`；
- 当前批次是否有图片；
- 当前用户是否有候选、选中搭配或试衣状态；
- 个人衣橱、公共参考、外部目录等来源范围；
- 高风险确认、保存、删除和版本动作。

LLM 仍在被允许的 Tool 白名单内选择工具，所以它不是“看到某个词就直接执行 API”。

问题在于路由器已经接近 400 行，存在大量 `containsAny` 词典和分支优先级。继续加词会形成维护风险。下一步应拆成三个明确对象：

```text
IntentDecision       用户想做什么、目标实体是什么、置信度和证据是什么
PolicyDecision       当前状态下允许/拒绝哪些动作，拒绝原因是什么
CapabilitySet        本轮最终向模型开放哪些 Tool
```

关键词只作为高精度规则和兜底特征；边界意图可以由轻量 LLM 分类，但保存、删除、确认、跨用户数据等高风险动作必须继续由确定性策略控制。

### 3.4 两边不能直接普通合并

最严重的不是 Java 冲突，而是 Flyway 历史：

- dev 的 V18～V23：定时任务/对话、参考 outfit、taxonomy、try-on chain 等；
- current 的 V18～V29：参考数据身份和修正、pending action、已发送资产绑定、外部选择上下文、garment anchor、构造/面料事实、临时流程保留期等。

它们使用了相同版本号但内容不同。直接 merge 后启动会触发 migration 版本冲突、checksum 不一致，甚至把本地现有 V29 数据库置于不可升级状态。

正确办法是做 feature-level port：确认 current 是否已有等价表，只把缺失能力重新编写成 V30+，并在真实 V29 数据库副本上验证升级、回滚策略和幂等 backfill。

## 4. 推荐的目标架构：模块化单体 + 证据驱动 Agent Runtime

```mermaid
flowchart TB
    CH["Channel Adapters\niLink / HTTP / future channels"] --> IN["Turn Intake\n去重、用户范围、多模态批处理"]
    IN --> OR["Turn Orchestrator\nTurnContext、generation、生命周期"]
    OR --> ID["Intent Engine\n规则 + 可选语义分类"]
    ID --> PO["Policy & Capability Router\n状态、权限、证据、风险"]
    PO --> AR["Agent Runtime\n有界 Tool Calling"]
    AR --> UC["Fashion Application Use Cases"]
    UC --> DM["Fashion Domain\n状态机、实体、领域策略"]
    UC --> RP["Retrieval Port"]
    UC --> MP["Media/Model/MCP Ports"]
    DM --> DB["MySQL / Outbox"]
    RP --> QD["Qdrant Adapter"]
    RP --> RF["Optional RAGFlow Adapter"]
    MP --> EX["OSS / Model APIs / MCP"]
    OR -.-> OB["Trace & Metrics"]
    PO -.-> EV["Evidence Ledger"]
    AR -.-> AE["Agent Evaluation"]
```

### 4.1 为什么先做模块化单体，不做微服务

当前项目的主要问题是边界和可验证性，不是单机吞吐量。拆微服务会立即增加：

- 分布式事务和消息一致性；
- 多服务部署、配置、监控和调试；
- API 版本和网络失败；
- 面试时难以证明这些复杂度是业务需要。

模块化单体仍然只部署一个 Spring Boot，但通过包级 API、端口接口和 ArchUnit 规则约束依赖。等到某个模块有独立扩缩容或团队边界时，再拆服务会更可信。

### 4.2 建议的逻辑模块

```text
channel-ilink
  只负责协议解析、消息发送、引用可用信息和 scoped user 映射

conversation-application
  TurnContext、批处理、generation、对话状态、回复编排

agent-runtime
  IntentDecision、ToolPolicy、ToolCatalog、Bounded Loop、EvidenceLedger、ExecutionTrace

fashion-domain
  衣物、候选、版本、搭配、状态机和领域规则；不依赖 Spring AI/Qdrant/HTTP

fashion-application
  保存衣橱、确认版本、推荐搭配、试衣等用例和事务边界

infrastructure
  JDBC、Redis、Qdrant、OSS、RAGFlow、MCP、模型和渠道实现

evaluation
  golden conversations、route/tool/retrieval/e2e 指标和报告
```

第一阶段只做 package-level modularity，不必一次移动全部文件或改为多 Maven module。

### 4.3 一个 Tool 应有的类型化元数据

吸收 dev 的 `@AgentTool`，但不能只放 `enabled=true`。建议元数据至少包含：

```java
@AgentCapability(
    name = "confirm_wardrobe_candidate",
    domain = WARDROBE,
    risk = WRITE_CONFIRMATION,
    evidence = {CURRENT_USER, CANDIDATE_EXISTS, EXPLICIT_VERSION},
    timeout = "3s",
    idempotency = REQUIRED
)
```

启动时 ToolCatalog 应 fail-fast 校验：

- 工具名重复；
- 缺少 domain/risk；
- 写工具未声明幂等策略；
- Tool schema 与 Java 参数不一致；
- 路由规则引用了不存在的 Tool；
- 未分组工具不能自动进入 core。

这样工具发现、策略、文档和指标都来自同一事实源，替换目前的 ToolSet + Registry + Route 常量多处维护。

### 4.4 TurnContext 是大框架的主线，不是再加一层 Map

建议每一轮都生成不可变的上下文：

```text
traceId
conversationId
scopedUserId / appUserId
batchId / generation
mediaAssets
quoteEvidence
intentDecision
capabilitySet
toolExecutions
businessTaskIds
replyArtifacts
deadlines / tokenBudget
```

它贯穿路由、Agent、Tool、异步事件和发送层。当前 generation 仍可保留为进程内在线抑制机制；真正需要重启恢复的衣橱任务、outbox 和提醒继续落数据库。不要把每一个“正在思考”状态都永久化。

### 4.5 可选多 Agent 的正确位置

目标结构不是“所有请求都四 Agent”：

```mermaid
flowchart LR
    D{"请求类型"}
    D -- "查看/保存/删除/确认/状态查询" --> W["确定性用例 + 单 Agent Tool Loop"]
    D -- "简单搭配" --> S["单 Stylist 规划"]
    D -- "复杂、多约束、高价值建议" --> P["Stylist"]
    P --> C["Critic"]
    P --> T["Trend 可选"]
    C --> G["Grounded Coordinator"]
    T --> G
    G --> V["Evidence/ID Validator"]
```

Coordinator 只能引用输入 evidence ledger 中存在的 outfit/item ID；最终 validator 不是让 LLM 再猜一次，而是代码校验 ID、用户范围、约束和图片绑定。

## 5. 三条可选路线

### 路线 A：当前线稳定化

范围：不做明显目录大改，先补 CI、Testcontainers、ToolCatalog 单一事实源、路由 trace、安全与统一 Eval。

收益：风险最低、最快得到一个稳定可投递项目。

不足：架构升级感有限，dev 的多 Agent 和 provider 扩展只少量吸收。

适合：希望较快准备面试，优先保证现有微信真机功能不回归。

预计：约 1～2 周的集中开发和验证。

### 路线 B：模块化单体 + 选择性吸收 dev（推荐）

范围：以 current 为事实主干，建立 TurnContext、类型化 ToolCatalog、Intent/Policy/Capability 三段路由、领域端口/适配器、统一 trace/eval；移植 dev 的 MCP 自愈、改良注解、安全能力，并把多 Agent 作为复杂建议的 feature flag 子流程。

收益：Java 和 Agent 两类面试都能讲出真实难点；不牺牲当前业务正确性；以后接 RAGFlow、其他模型和渠道更容易。

不足：需要渐进迁移和较强回归约束；不能一次性“改完所有包”。

适合：同时投 Java 后端和 Agent 应用开发，希望项目既有工程深度又有 AI 亮点。

预计：约 3～5 个阶段，每阶段都保持可运行；完整做扎实通常需要 3～5 周，而不是一次大提交。

### 路线 C：dev-first 多 Agent 平台

范围：以 dev 的 `fashion_consultant` 和多 Agent 为主线，再反向移植 current 的 Qdrant 来源隔离、业务状态机、版本幂等、generation 和数据治理。

收益：演示最直观，Coordinator/Stylist/Critic/Trend 很容易成为简历标题。

风险：Flyway 冲突最重、模型调用次数最多、事实 ID 纠偏和真机回归成本最高；容易让“多 Agent”盖过 Java 业务工程。

适合：主要投 Agent 编排/原型岗位，能够接受较长重构和运行成本。

预计：至少 4～6 周，并且需要先建 Eval 才能证明比路线 B 更好。

## 6. 推荐路线 B 的执行顺序

### 阶段 0：保护基线

- 先把当前脏工作区做可恢复快照和专用重构分支；
- 保留当前 V29 数据库备份；
- 固化本轮 782 项默认测试和真实 MySQL/Qdrant/Redis 验收清单；
- 不直接 merge dev。

### 阶段 1：先让工程证据绿色

- GitHub Actions 同时触发目标分支；
- 纯单测/slice test 不依赖开发机密码；
- MySQL、Redis、必要时 Qdrant 使用 Testcontainers；
- JaCoCo 只作为覆盖信号，不追逐虚假百分比；
- ArchUnit 固化领域不依赖 channel/infrastructure；
- 配置和 secret 在 test/local/prod 分层。

这是低风险、高收益、最适合最先落地的一步。

#### 2026-08-13 实施状态

阶段 0 和阶段 1 的首批工程门禁已经落地：

- 已建立 `codex/route-b-foundation` 和保留式命名 stash，不丢失原工作区；
- 已增加 GitHub Actions，对主线、dev、wangentong、`codex/**` 和 Pull Request 执行 JDK 21 `mvn verify`；
- 已增加 MySQL 8.4 Testcontainers，空库真实执行 V1～V29，并检查关键表和候选任务级联关系；
- 已增加 ArchUnit，保护纯 `fashion.domain`、application 不反向依赖渠道/Tool、状态机无 Spring 三条边界；
- 本地完整验证为 788 tests、0 failures、0 errors、94 skipped，其中新增 6 项全部实际执行。

这一段记录的是阶段 0/1 当时的快照。路线 B 后续实施结果如下：

| 路线阶段 | 最终结果 | 证据 |
| --- | --- | --- |
| 基线/工程门禁 | 完成 | 专用分支、保留式 stash、CI、ArchUnit、MySQL Testcontainers |
| ToolCatalog/路由 | 完成 | 52 项类型化 Catalog、重复/漏配 fail-fast、RouteDecision reason/risk/evidence |
| TurnContext/trace | 完成 | traceId/batchId/generation 贯穿 route/model/tool/send，Micrometer 匿名指标 |
| 外部端口/安全 | 完成 | RemoteMedia/MCP Port、SSRF 门禁、分类 deadline、API localhost、prod secret fail-fast |
| Agent Eval | 完成首版 | 14 个黄金会话、6 个证据检查、CI 机器报告；最终全量验证 813/0/0/94 |
| 多 Agent | 评测后不准入 | 无同口径端到端候选，保持单 Agent；准入规则由代码和 ADR 固化 |

仍未完成的内容包括 Redis/Qdrant 容器化、JaCoCo、真实 V29 副本到未来 V30 的升级演练，以及 50～100 条端到端模型评测集。不能把“路线 B 首版完成”描述成所有基础设施和质量研究都已经完成。

### 阶段 2：统一 ToolCatalog 和动态路由

- 引入改良 `@AgentCapability`；
- 删除 ToolSet/Registry 的双重事实源；
- 把路由拆成 Intent、Policy、Capability 三段；
- 所有决策输出 reason code、evidence 和开放工具清单；
- 先用现有路由测试做 characterization，保证行为不变后再简化词典。

### 阶段 3：统一 TurnContext、trace 和状态接点

- 从 iLink 入站到回复生成传递同一 traceId/batchId/generation；
- 把 `TOOL_EXECUTING` 和 `WAITING_ASYNC_TASK` 接到真实 Tool callback/任务事件，而不只停留在枚举；
- stale generation、tool timeout、async late result、send dedupe 都记录结构化事件；
- Micrometer 指标不记录原始用户 ID，使用稳定匿名 hash。

### 阶段 4：端口/适配器与韧性

- 建立 ModelPort、RetrievalPort、MediaPort、McpPort、ChannelPort；
- Qdrant 保持 personal/public 主检索，RAGFlow 作为可选 public knowledge adapter；
- 移植 MCP 懒连接，但按工具设置 deadline、bulkhead、circuit breaker；
- 所有外部 URL 下载统一做 SSRF、大小、类型、超时和域名策略；
- 非幂等写操作不能做无脑 retry。

### 阶段 5：Agent Eval 后再开启多 Agent

- 建立 50～100 条 golden conversation，覆盖保存、确认、取消、引用缺失、图片+补充文本、搭配约束、跨用户隔离；
- 记录 route accuracy、tool precision、task success、constraint violation、evidence violation、p50/p95、token/cost；
- 只在复杂场景 A/B 对比 single Stylist 与 Stylist+Critic；
- 没有质量收益或延迟/成本过高时，feature flag 保持关闭。

### 阶段 6：可解释用户画像

- 偏好以事件保存：dimension、value、polarity、confidence、evidence、observedAt、source；
- 明确区分用户直述、行为推断和 LLM 推断；
- 加时间衰减、冲突处理、用户确认/撤销和隐私删除；
- 用排序离线评测证明画像真正改善推荐，再作为简历亮点。

## 7. 验收门槛

### 7.1 Java 工程门槛

- 干净 runner 的 `mvn verify` 绿色，不读取个人本地配置；
- 单元测试、Testcontainers 集成测试、外部 live probe 分层执行；
- Flyway 从真实 V29 副本升级成功，重复执行幂等；
- ArchUnit 阻止 domain 依赖 iLink、Spring AI、JDBC/Qdrant 实现；
- 重复消息、重复任务完成、重启恢复均不产生重复业务结果；
- secret 缺失时生产环境 fail-fast。

### 7.2 Agent 工程门槛

- 高风险动作的 policy violation 为 0；
- 跨用户检索泄漏为 0；
- 无当前视觉证据时不得描述图片；
- stale generation 结果不得发送；
- 路由、Tool、RAG 和最终答案可通过一个 traceId 回放；
- 多 Agent 必须相对单 Agent 在固定评测集上产生可量化收益，且公开延迟/成本代价。

### 7.3 用户体验门槛

- 图片、文字和其他媒体按当前 2 秒静默/15 秒硬截止形成清晰批次；
- 版本操作明确显示原图、第 N 版、当前版，模糊确认不擅自提交；
- 衣橱分页、搭配图片、引用降级和异步完成消息行为稳定；
- 出错时用户得到可执行的下一步，而不是 Agent 循环上限或内部异常。

## 8. 面试价值怎么表达

### Java 后端视角

不要只说“用了 Spring Boot、MySQL、Redis”。可以说：

> 我把多模态 Agent 做成模块化单体。对话状态负责在线编排，衣橱状态机负责持久业务一致性；通过 generation 抑制旧回复，通过数据库条件更新、幂等键和 outbox 处理异步迟到与重启恢复。外部模型、Qdrant、OSS、MCP 都在端口后面，并用 Testcontainers、ArchUnit 和 CI 验证边界。

面试官可继续追问事务、隔离级别、幂等、条件更新、线程池、超时、重试、Flyway、索引和可观测性，这些都能落到真实代码。

### Agent 应用视角

不要只说“做了多 Agent”。可以说：

> 我没有把所有工具都交给模型，而是先把输入解析成结构化 route decision，再由权限、状态和证据生成 CapabilitySet，LLM 只能在白名单中 Tool Calling。我审计过 Stylist/Critic 多 Agent 候选，但当前没有同口径端到端收益证据，所以保持单 Agent；未来是否启用由任务成功、证据违规、延迟和模型调用预算共同决定。

这比“我写了四个不同 prompt”更有工程含金量。

## 9. 当前推荐决策

综合两个目标岗位、现有代码质量和数据库风险，推荐选择 **路线 B**。

第一批实际改动不应先写多 Agent，而应按下面顺序：

1. 保护当前工作树和 V29 基线；
2. 修复干净 CI/Testcontainers/ArchUnit；
3. 统一 ToolCatalog；
4. 结构化路由和 TurnContext trace；
5. 移植 MCP/安全/provider 能力；
6. 最后用 Eval 决定是否开启复杂请求多 Agent。

这样做的原因不是保守，而是它能让每一层新框架都有可验证的收益，同时保住当前最难得的真实业务闭环。
