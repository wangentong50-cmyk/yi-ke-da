# 微信多模态穿搭 Agent：项目复盘、优化判断与面试指南

## 0. 先给结论

这个项目已经不是“调一个大模型 API 的聊天 Demo”。它最有价值的部分是把不稳定的模型放进一个受控 Java 业务系统：

- 微信多模态消息能按用户合批，避免图片和补充文字各回一次；
- 单 Agent 只能在动态白名单内调用 52 个已分级 Tool；
- 用户、来源、图片和持久 ID 不是由模型猜，而是 Java/MySQL 约束；
- 会话 generation、衣橱状态机、版本幂等共同处理并发和迟到结果；
- MySQL、Redis、Qdrant、OSS、模型、MCP 各有明确边界；
- 832 项测试、CI、ArchUnit、Testcontainers 和 Agent Eval 提供可重复证据；
- 正式默认链路仍保持单 Agent；学习版已实现受控多 Agent，只对复杂穿搭请求按开关启用，生产准入仍需同口径评测。

它适合同时投 Java 后端和 Agent 应用开发，因为 Agent 只是入口，真正的难点仍是身份、事务、状态、并发、外部系统韧性和可观测性。

## 1. 30 秒、2 分钟和 5 分钟项目介绍

### 1.1 30 秒版

> 我做了一个基于 Java 21、Spring Boot 和微信 iLink 的多模态穿搭 Agent。系统支持文字、图片、语音、视频和文件输入，个人衣橱用 MySQL 保存事实、Qdrant 做范围受控的语义召回。为了避免模型乱调工具，我把 52 个 Tool 收敛成类型化 Catalog，按意图、状态、来源和证据动态生成白名单；再用双层状态机、generation、幂等和异步任务版本控制保证稳定性。项目有 832 项测试、Testcontainers、ArchUnit、CI 和黄金会话 Agent Eval。

### 1.2 Java 后端 2 分钟版

> 项目采用模块化单体。微信渠道负责消息接入和发送，application 层编排用例，domain 层保存纯 Java 状态规则，JDBC/Qdrant/OSS/模型都在适配器边界。单用户首先解析成内部 app_user_id，所有衣橱、候选、图片和检索都带 owner scope。图片入库不是一次 insert：识别后先生成 30 分钟候选，用户选择后提交异步抠图，成功后等待确认，最后才进入正式衣橱。并发上，一轮聊天用 generation 抑制旧回复，持久业务用条件更新、源版本和幂等键阻止迟到任务覆盖。定时提醒还处理了启动恢复和重复领取。测试分默认契约、MySQL Testcontainers 和 opt-in Live Probe 三层。

### 1.3 Agent 岗 2 分钟版

> 我没有把所有 Tool 一次性交给 LLM。系统先用确定性高风险规则和业务上下文产生 RouteDecision，再从 ToolCatalog 得到 CapabilitySet；模型只在白名单内规划，Tool callback 仍会做用户范围和状态校验。有视觉描述时必须先得到 IMAGE_INSPECTED 证据，没有真实引用图片 bytes 时禁止模型猜。对复杂穿搭请求，学习版再由主 Agent 按需委派 Planner、只读 Retriever、Stylist 和 Critic；两个独立来源可并行，子任务共享父预算，结果回到主模型后仍由后端硬校验、确认、幂等和回执收口。正式默认开关关闭，生产是否扩大范围仍需要同口径质量、延迟和成本证据。

## 2. 全局架构

```mermaid
flowchart TB
    U["微信用户"] --> CH["iLink Channel Adapter"]
    CH --> BA["消息去重 / 限流 / 2s静默-15s封口"]
    BA --> TC["TurnContext: traceId + batchId + generation"]
    TC --> RT["结构化混合路由"]
    RT --> CAP["ToolCatalog -> CapabilitySet"]
    CAP --> LLM["单 Agent / Spring AI"]
    LLM <--> LOOP["Bounded Tool Loop"]
    LOOP --> APP["Fashion Application Use Cases"]
    APP --> SM["衣橱持久状态机"]
    APP --> MYSQL["MySQL/Flyway"]
    APP --> VECTOR["Qdrant"]
    APP --> MEDIA["OSS / 安全媒体端口"]
    APP --> MCP["可选 MCP 端口"]
    LLM --> EG["Evidence Guard"]
    EG --> SEND["generation复检 / 串行发送"]
    SEND --> U
```

这个图里有三种不同“控制”：

1. 路由控制模型本轮**能看见哪些工具**。
2. 状态机控制业务对象**当前能做哪些转换**。
3. generation 控制完成的旧回复**现在还能不能发送**。

把三者混成一个 if/else，是很多 Agent Demo 后期无法维护的根因。

## 3. 从底层理解一次完整请求

假设用户先发一张包含上衣和裤子的照片，紧接着说“把裤子提取出来，深色一点”。

### 3.1 入站协议不是直接的 String

iLink 给 Java 的是 `WeixinMessage` 和 `MessageItem`。item 可能是 text、image、voice、video、file 或 ref message。入口先做：

- messageId 去重；
- 创建时间过滤；
- scoped user 限流；
- 保存 contextToken 作为回复通道；
- 记录引用里是否真的含嵌套媒体。

引用只有 `refMessageId` 时，当前 SDK 没有历史消息查询接口，Java 无法凭一个 ID 取回原图。正确降级是让用户重发，不是把 ID 丢给 LLM 猜。

### 3.2 为什么要 2 秒静默和 15 秒封口

第一张图片到达后先开一个用户批次。2 秒内又来文字，就取消旧 quiet timer、重新计时；从首条开始满 15 秒则强制 flush。大部分请求只等最后一条后的 2 秒，15 秒只是防止连续输入永远不处理。

flush 后的批次有唯一 batchId；此后新消息进入下一批，不会继续修改已交给模型的 list。

### 3.3 generation 是比较票号

Manager 为每个 scoped user 保存递增 long。任务启动时复制自己的票号，模型返回和真正发送前都比较最新票号。如果用户补充消息使 41 变成 42，任务 41 即使拿到回答也不能发送。

它不是 `Thread.stop`，也不是 HTTP cancel。旧请求可能继续消耗 token，旧工具甚至可能已经写库，因此持久副作用还必须由状态机、版本和幂等处理。

### 3.4 图片如何成为证据

图片先下载/解密并保存成用户拥有的 asset。模型历史只看到资产描述，不存 Base64。路由识别 `EXTRACT + BOTTOM` 后开放衣橱 intake capability。模型先调用视觉 Tool；成功后产生 `IMAGE_INSPECTED` evidence，才允许回答颜色、版型和具体衣物。

### 3.5 模型为何不能直接 insert

Tool Call 只是结构化意图：工具名和 JSON 参数。Java callback 从线程范围拿当前用户，调用 application service；Repository 将外部用户映射到 `app_users.id` 并在 SQL 条件里带 owner。模型参数里即使伪造 userId，也不能改变服务端范围。

### 3.6 候选为什么不直接进正式衣橱

合法流程：

```text
PENDING_SELECTION
  -> CUTOUT_SUBMITTED
  -> AWAITING_FINAL_CONFIRMATION
  -> FINAL_CONFIRMED
```

用户未确认时只保留 30 分钟。确认成功创建正式 wardrobe item 后，临时候选/任务可以清理；拒绝、取消或过期后，迟到 worker 不允许复活对象。

### 3.7 为什么最终要两次 generation 检查

第一次检查后，CPU 可能被调度走；这几毫秒里新消息到达并把票号加一。如果直接发送，仍会漏出旧回复。发送闭包内部再检查一次，缩小 check-then-act 竞态。

## 4. 这个项目的可圈可点之处

### 4.1 真实业务状态，而不是 prompt 冒充流程

候选、抠图任务、草稿版本、正式衣橱、推荐和提醒都能落到持久对象。状态转换由 Java 规则控制，LLM 不能仅凭一句自然语言跳过确认。

### 4.2 Tool 权限是默认收缩的

52 个工具都有 domain、risk、required evidence、capability、route terminal、execution mode。漏配必需 capability 时返回空而不是退回全工具，重复名/未知工具启动失败。这是 fail-closed。

### 4.3 双层并发治理

- conversation generation：抑制旧回复；
- business state/version：抑制旧副作用；
- per-user executor/send coordinator：保持同用户关键顺序；
- message dedup/idempotency：处理渠道重试；
- startup recovery lock：处理重启后的提醒重复领取。

### 4.4 证据先于语言

视觉描述、衣橱 ID、搭配来源和引用媒体都有事实门禁。历史上下文只帮助理解，不被当作当前图片事实。这是降低幻觉最有效的工程方法之一。

### 4.5 评测能发现观测错误

第一轮 golden eval 只有 85.71% route/task success。工具集合其实正确，但跨来源和安全确认的 reason code 被重叠工具名误导。没有降阈值，而是修 reason 归因，重跑到 100%。这证明 Eval 不只是做展示。

### 4.6 安全边界不是一条 URL 校验

外部图片统一校验 scheme、DNS 地址、私网/loopback、端口、最终重定向、Content-Type、Content-Length 和流式上限。`/api/**` 默认仅 loopback，prod secret 占位符会启动失败。

### 4.7 能拒绝不必要的架构复杂度

远程 dev 有真实多 Agent，但当前没有同口径收益证据。项目用可测试 admission policy 拒绝盲目移植，体现成本、延迟和事实一致性的取舍。

## 5. 真实 Bug：现象、根因、修复、验证

| Bug | 根因 | 修复 | 主要验证 |
| --- | --- | --- | --- |
| “把裤子提取一下”走搭配 | 词序和“裤”先命中 pairing | 结构化 action/entity，intake 高优先级 | 路由测试 + golden case |
| 没有新图片却描述白 Polo | 历史文字被当视觉事实 | `IMAGE_INSPECTED` evidence guard | guard 契约 |
| 图片和补充文字回两次 | 每条消息异步独立处理 | 2s quiet/15s max 批处理 | batcher 并发测试 |
| 用户补充条件仍收到旧答案 | 旧模型任务完成后照常发送 | generation 双检查 | conversation state/manager 测试 |
| 原版/最新版确认错误 | 模糊确认缺版本身份 | sourceVersion、版本清单和显式确认 | draft command tests |
| 取消后候选被复活 | 迟到 worker 无状态条件 | 合法转换 + 条件更新 | state machine tests |
| 同源版本重复提交 | 缺幂等键/源版本约束 | 幂等提交与版本校验 | repository/application tests |
| 语音分支丢图片 | 转写后只保留 text | 批次保留全部 MessageItem | reply/batcher tests |
| 引用旧图片仍无法识别 | SDK 只有 refMessageId，无查询 API | 仅接受嵌套媒体/已登记出站绑定，否则重发 | quote baseline tests |
| 提醒重启重复执行 | scheduler 与 recovery 同时 claim | 启动门禁和一次恢复锁 | reminder tests |
| 临时候选隔夜干扰 | 24h 生命周期过长 | 30 分钟、V29 压缩历史记录 | MySQL integration |
| 外部图下载风险/类型丢失 | Gateway 各自下载 | `RemoteImage(bytes, mediaType, finalUrl)` 安全端口 | 4 类 Gateway 契约 |

## 6. 现在仍有哪些不足

### P0：上线前必须解决

1. 如果 `/api/**` 要走公网，增加真实身份认证、授权、可信代理和审计；localhost filter 不是公网鉴权。
2. 微信引用若只有 refMessageId，需 SDK/协议提供历史消息查询，或由出站消息 ID 建完整持久映射；当前只能安全降级。
3. 下一个 V45 migration 前备份真实 V44 数据，并在副本演练升级；不能直接合并 dev 冲突的 V18～V23。
4. 生产部署执行 secret fail-fast 和网络 egress 限制，不把本地 trusted host 配置照搬。

### P1：下一轮最值得做

1. 把黄金会话扩到 50～100 条，并加入真实模型端到端裁判与人工抽检。
2. 为 Redis/Qdrant 增加容器级契约；当前 MySQL 已有 Testcontainers，其他设施主要靠 opt-in probe。
3. 将 trace 导出 OpenTelemetry/Tempo 或日志平台；当前有结构化内存事件和 Micrometer 接点，但不是完整分布式追踪平台。
4. 对 provider 增加按能力 bulkhead/circuit breaker；当前有 deadline、局部 retry 和 MCP 刷新，但不是统一韧性库。
5. 清理 README/旧文档里过时的模型名、Tool 数量和默认开关说明，避免文档漂移。

### P2：有数据再做

1. 用户偏好事件化、置信度、时间衰减、冲突和撤销。
2. 多 Agent Stylist/Critic A/B。
3. RAGFlow 等公共知识 adapter，与 Qdrant/MySQL 显式 primary/fallback。
4. Maven 多模块或微服务；只有团队和部署边界真正需要时再拆。

## 7. Java 面试高频追问与回答要点

### Q1：为什么 generation 用 long，不用取消线程？

取消线程/HTTP 不一定成功，且供应商可能已收到请求。long 是廉价、可比较的最新性令牌，保证发送端 fail-closed。它只负责可见性，写副作用另用状态机和幂等。

### Q2：`compute` 的并发语义是什么？

Caffeine cache 的 map view 对同一 key 原子计算；不同用户可并发。同一用户每次得到单调递增值。它是进程内控制，重启归零没问题，因为不作为持久业务版本。

### Q3：为什么要两次 generation 检查？

避免 check-then-act：第一次判断和实际 send 之间可能有新输入。第二次在发送闭包内校验，配合用户维度发送协调器。

### Q4：为什么不把 conversation state 全放数据库？

QUEUED/PLANNING/RESPONDING 是短期调度状态，恢复价值低；衣橱候选和任务是业务事实，必须持久。按恢复需求分层能降低数据库写放大和复杂度。

### Q5：消息批处理会不会一直等？

不会。quiet timer 负责用户停止后的快速 flush，max timer 从首条开始硬封口。flush 通过 completed/batchId/generation 避免旧定时任务重复提交。

### Q6：如何保证同一任务不重复执行？

渠道 messageId 去重、业务幂等键、数据库状态条件更新、调度 claim 和一次恢复锁分别覆盖不同重复来源。单一分布式锁不能替代所有层。

### Q7：为什么 Qdrant 不是事实源？

向量召回近似且索引可重建。最终 item 是否存在、属于谁、版本是什么由 MySQL 复核。Qdrant payload 同时带 owner/source filter，减少越界候选。

### Q8：Flyway 冲突为什么危险？

两个分支把同一个版本号用于不同 SQL，生产库只记录版本/checksum。普通 merge 会验证失败或更糟地误认为已执行。当前必须把 dev 能力重新编排为 V45+ 并演练真实升级。

### Q9：为什么模块化单体而不是微服务？

当前团队/规模下，事务和调试收益更大。先用 domain purity、Port 和 ArchUnit 建逻辑边界，将来服务拆分才有接缝；现在拆只会增加网络一致性和部署成本。

### Q10：ThreadLocal/TurnContext 有什么风险？

线程池复用可能泄漏上下文，所以必须用 try-with-resources scope 恢复旧值；异步切线程要显式捕获/重建 context。它是关联信息，不承载业务真相。

### Q11：虚拟线程解决了什么？

MCP 同步 SDK 调用放虚拟线程可降低阻塞线程成本，但不能消除下游限流、内存或连接上限；仍需 hard deadline、bulkhead 和取消/降级。

### Q12：状态机为什么比一堆 if 好？

把合法转换集中，所有入口共享；非法转换有确定 reason，可参数化测试。代价是新增状态要同步迁移、恢复和可观测性。

### Q13：事务边界在哪里？

状态检查、条件更新和正式 item 创建应在 application/repository 事务内；外部模型/OSS 不应长时间占数据库事务，采用异步任务和状态落点衔接。

### Q14：如何处理外部调用重试？

只对连接类/可重试且幂等的操作有限重试。MCP 连接错误刷新一次；非幂等写操作依赖请求幂等键，不能无脑 retry。

### Q15：SSRF 为什么不能只检查字符串 `localhost`？

域名可解析为 127.0.0.1/内网，IPv6/十进制 IP/重定向也可绕过。要解析全部地址、校验最终 URI、限制 scheme/port/content/type/size，生产最好再加网络 egress。

## 8. Agent 面试高频追问与回答要点

### Q1：LLM、Agent、Tool 的区别？

LLM 生成/选择；Tool 是后端受控函数；Agent 是“模型规划 -> 工具执行 -> 结果回填 -> 再规划”的有界运行时，再加上下文、权限、状态和观测。

### Q2：为什么还要路由，不能全让 LLM 选？

全量工具增加 token、误选和越权面。高风险来源/状态由代码先收缩，模糊参数和具体步骤留给模型；这是混合路由。

### Q3：这是纯关键词路由吗？

不是。自然语言信号与结构化 action/entity、当前媒体、用户来源、候选/推荐持久状态共同决策。确定性规则主要守边界，不替代模型全部语义能力。

### Q4：ToolCatalog 解决什么？

统一工具成员、风险、证据、能力和执行方式，避免 ToolSet、Registry、prompt 多处名单漂移。新增工具漏 metadata 或重复名会 fail-fast。

### Q5：有状态机后 LLM 还有什么用？

LLM 处理开放语言、参数抽取和非确定性建议；状态机保证不能越过业务不变量。二者是规划者和裁判，不是互相替代。

### Q6：怎样降低幻觉？

把可验证事实变成持久 ID/Tool evidence；没有图片证据禁止描述；检索结果带来源和 owner；最终回复做 evidence guard。加长 prompt 只能辅助，不能替代验证。

### Q7：RAG 和 Tool Calling 有什么区别？

RAG 是获取证据的一种能力；Tool Calling 是模型请求执行函数的协议。检索可以作为 Tool，也可由 application 预先增强。最终事实仍需来源/范围验证。

### Q8：为什么 MCP 不自动注册成 Tool？

连接 MCP Server 只代表能调用，不代表该能力适合当前用户/场景。必须包装成业务 adapter、登记风险/证据，再进入 Catalog，否则连接一个 server 就扩大模型权限。

### Q9：如何防 Agent 无限循环？

有界工具轮数、terminal tool、工具错误分类、deadline 和最终降级。循环上限是保险丝，不应直接作为用户回答暴露。

### Q10：你的 Agent Eval 有什么局限？

当前离线集主要验证 policy，不调用模型，所以 100% 不代表回答质量。真实召回、审美和模型遵循仍需 holdout/live probes、端到端裁判和人工复核。

### Q11：正式默认为什么仍是单 Agent？

正式默认链路只有一个主 Agent，保证低延迟和稳定性；学习版多 Agent 已作为复杂穿搭的可选子流程实现。router、worker、Qdrant 和状态机本身仍没有独立目标/上下文/LLM 循环，不会被包装成 Agent。

### Q12：什么时候扩大多 Agent 范围？

学习演示已经可以通过 `AI_MULTI_AGENT_ENABLED=true` 打开；正式扩大流量前，仍要求开放式复杂建议在同口径 A/B 至少 30 组、task success 提升 ≥3pp、证据违规 0、P95 ≤2x、调用数 ≤2.5x。确定性命令永不需要 reviewer。

### Q13：引用图片为什么难？

模型理解引用不难，难的是协议是否把原始媒体交给后端。只有 refMessageId 而无 query API/本地映射时，系统没有证据 bytes，必须降级。

### Q14：上下文越长越好吗？

不是。历史文本可能把旧图片描述污染新一轮。上下文应分为对话摘要、持久业务状态、当前媒体证据和短期锚点，并按用途选择。

### Q15：如何观察一次 Agent 请求？

用 traceId 关联 batch、generation、route reason、开放工具、模型耗时、工具开始/结束、async 和 send；日志匿名化 user hash，指标不记录原始对话。

## 9. 三个 STAR 故事

### STAR 1：图片与补充文字重复回复

- S：用户连续发图片和修改条件，机器人异步回两条互相冲突的结果。
- T：保证同一输入阶段只形成一轮回答，同时不能无限等待。
- A：按 scoped user 建批次，2 秒静默、15 秒硬封口；新输入递增 generation，模型结果发送前双检查。
- R：图片/文字进入同一 MessageItem batch，旧回复被抑制；批处理和状态机有并发回归。

### STAR 2：裤子提取错走搭配

- S：“把裤子提取一下”因词序被“裤”信号抢先，打开搭配工具并沿用旧 Polo 图。
- T：既修这一句，又避免关键词继续膨胀。
- A：引入 Action/Entity 结构化意图，WARDROBE_INTAKE 优先；Catalog 按 capability 生成白名单，缺能力 fail-closed；加入黄金场景。
- R：提取路由只开放视觉/候选/抠图工具，错误工具被 forbidden assertion 锁住。

### STAR 3：是否引入多 Agent

- S：远程分支有可展示的 Stylist/Critic/Trend/Coordinator，直接合并看似更有简历亮点。
- T：平衡项目含金量、质量、延迟和维护成本。
- A：源码审计其真实流程和 ID 回退问题；先建 Agent Eval，再写样本/质量/证据/延迟/调用数准入策略。
- R：因缺少可比端到端候选不启用，正式链保持稳定；未来决策可由 reason code 和数据复现。

## 10. 简历写法

### Java 后端版

- 基于 Java 21/Spring Boot 构建微信多模态穿搭 Agent 模块化单体，以 MySQL/Flyway 管理用户衣橱、异步候选、版本与提醒事实，Qdrant 提供带用户/来源过滤的语义召回。
- 设计会话 generation + 持久状态机 + 条件更新/幂等的双层并发治理，抑制旧回复、迟到异步任务、重复确认和重启重复调度。
- 建立 GitHub Actions、ArchUnit、MySQL Testcontainers 与分层 Live Probe；全量 832 tests 通过，生产配置支持 secret fail-fast 和外部媒体 SSRF 门禁。

### Agent 应用版

- 将 52 个 Spring AI Tool 收敛为类型化 ToolCatalog，按 intent/source/state/evidence 动态生成 CapabilitySet，未知能力 fail-closed，并用有界 Tool Calling loop 控制执行。
- 设计 TurnContext 贯穿 route/model/tool/async/send，结合视觉 Evidence Guard 阻止无图描述和跨来源事实漂移。
- 建立机器可读 golden conversations 与 CI Agent Eval，评测 route accuracy、tool precision、evidence violation、task success 和 P95；并实现可开关、受限预算的 Planner → Retriever → Stylist/Critic 协作路径。

准确写法是“实现了默认关闭的学习版受控多 Agent 协作路径，正式链路仍通过评测准入控制范围”，不要写成“多 Agent 已在线上全面启用”。

## 11. 面试前一小时复习顺序

1. 10 分钟：画出全局架构图，不看文档讲一遍。
2. 10 分钟：讲 generation 与业务状态机为何是两层。
3. 10 分钟：讲裤子误路由和图片幻觉两个 Bug。
4. 10 分钟：讲 MySQL/Qdrant 数据边界与 app_user_id。
5. 10 分钟：讲 ToolCatalog、混合路由、有界循环、Evidence Guard。
6. 10 分钟：讲测试证据、当前不足和为什么不启用多 Agent。

如果回答时始终能说清“事实放在哪里、谁有权修改、失败后如何恢复、用什么测试证明”，就不会显得只是会调用 API。
