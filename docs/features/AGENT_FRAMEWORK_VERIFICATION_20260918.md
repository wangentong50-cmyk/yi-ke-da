# Agent 学习版框架：独立完成度复核

复核日期：2026-09-18。范围：当前工作树，原 F1—F6 验收条件，编译、本地 mock/H2；不调用真实模型、不联调外部服务、不压测、不上线。首轮复核只审查；随后按复核结果实施了学习版修复，修复结果在 1.1 节记录。

## 1. 结论

**主干架构基本实现，但这一批 F1—F6 尚未全部闭环。不是只有 F1 做了，也不是剩下的全是上线增强。**

多 Agent、受限工具、共享预算、业务幂等回执、分层记忆、摘要重建、历史检索和运行账本都有实际实现。问题集中在部分新增代码的正确性，以及模块之间最后一段调用链。

此前“学习版框架已搭完”的表述过于乐观。本次发现了可本地复现的缺陷，必须修正该口径。下表优先于旧 closeout 文档中的完成标题；不虚构百分比。

## 1.1 本轮已执行的修复

在用户确认的学习版范围内，已完成并验证以下修复：

- 修复确认尝试 INSERT 漏传 `request_id`，新增 H2 持久化回归。
- 预算裁剪改为保留检索依赖；4 次短请求不足以同时执行全部角色时，至少保留检索，不再只留下没有输入的 Stylist。
- 证据引用改为完整 token 与版本字段匹配；下游上下文明确标注原始模型文本不可信。
- 恢复分类释放 `RECOVERING` 领取状态；只读恢复会把受限上下文送回正常主模型路径，写入仍只查回执、不自动重放。
- 新增 `search_conversation_history_precise`，把时间范围和 `turnKey` 接到类型化 SQL 查询；旧适配器无法执行精确边界时直接失败，不返回未过滤历史。
- `AgentReplayRunner` 的 shadow 回调提供 `runWrite` 执行边界，影子模式会跳过写回调。
- 相同有界记忆内容生成稳定 revision，不再使用当前时间作为伪版本。
- 新增离线 `FashionAgentReplayAdapter`，直接驱动真实路由选择器和意图分析器，覆盖澄清、个人检索、外部推荐、复合记忆+穿搭、超时恢复五个主线样例；同时修复“我的+衣物”归属识别和复合意图被记忆路由提前截断的问题。

本轮全量本地回归为 **972 项测试，0 失败、0 错误、98 跳过**；四项后修复诊断探针全部通过。权威 memory epoch/summary revision、运行级证据注册表和真实项目路由/意图离线适配器已接入；尚未完成的部分主要是每个子任务执行前的失效复核、完整恢复状态机、丰富证据来源字段和全编排工具执行回放。

| 项目 | 已有实现 | 仍未满足的框架条件 | 结论 |
|---|---|---|---|
| F1 结果语义与边界 | 子工具结果分类、清理后回执、向量删除待处理标记、确认线索 request_id 绑定 | 请求归属/事务边界与分层清理结果仍未完全闭环 | 部分完成，原 SQL 缺陷已修复 |
| F2 状态与恢复 | run/step 落库、恢复分类、RECOVERING 释放、只读恢复上下文、衣物版本/过期校验、业务回执查询 | 完整确认后受控执行与所有恢复终态仍需补齐 | 部分完成 |
| F3 记忆与交接 | 子 Agent 共享有界近期快照；快照携带用户作用域/epoch/revision；运行级证据注册表和候选归属校验 | 每个子任务执行前的失效复核、来源注册细节仍需加强 | 基础闭环，仍有边界 |
| F4 路由与预算 | 复合意图、共享调用上限、依赖感知裁剪、超时和降级、有限评审 | 工具往返成本的完整预算模型、任务完成条件与冲突策略仍需补齐 | 部分完成，原裁剪缺陷已修复 |
| F5 召回与生命周期 | 原始消息/摘要/长期偏好分开；90 天范围；关键词与可选向量融合；精确历史工具/SQL 回读校验 | 长文本位置化回读、派生索引生命周期和子任务失效联动仍需加强 | 基础闭环，仍有边界 |
| F6 离线演示与评测 | 固定样例、观察值评分器、执行层 shadow fence、真实路由/意图离线适配器 | 全编排器/工具执行回放与完整版本化运行报告仍需补齐 | 基础闭环，仍有边界 |

下面 V1—V7 保留的是首轮修复前的缺陷证据，便于理解为什么实施这些改动；对应的当前状态以本节 1.1、上表和第 3 节最新回归结果为准。

## 2. 关键发现与复现

### V1 / P1：跨重启恢复线索不能正常落库

位置：`src/main/java/com/example/ykdsummer/fashion/persistence/JdbcFashionWardrobeConfirmationAttemptStore.java:36`、`:44`。

- INSERT 包含 operation/user/instance/request/candidate/version 共 6 个占位符，实参只有 5 个，漏了 `attempt.requestId()`。
- 本地 H2 MySQL 模式复现 `Parameter "#6" is not set`，尝试表实际行数为 0。
- `FashionWardrobeIngestionService.java:465` 捕获线索写入异常后继续，所以衣服可能入柜成功，但新声称的“持久化恢复线索”未保存。
- 影响是丢失跨重启定位线索，不代表已有业务成功回执和幂等约束全部失效；调用方若仍持有 operation_id，仍可查业务回执。

修复要求：补齐正确参数顺序，增加 JDBC 存储集成测试；再覆盖同一操作重试、多请求归属及外层事务回滚。不能只 mock 这个 store。

### V2 / P2：4 次调用预算可能留下没有检索输入的搭配 Agent

位置：`ai/orchestration/AgentExecutionBudget.java:26`、`ai/service/AiChatService.java:354`、`ai/service/FashionMultiAgentOrchestrator.java:398`。

- 短文本请求总预算为 4；主调用提前预留 1，planner 使用 1，裁剪器再留 1，于是子角色容量剩 1。
- 探针对实际裁剪函数输入 `[WARDROBE_RETRIEVER, STYLIST]`，得到 `[STYLIST]`。
- Stylist 没有工具；删掉唯一检索角色后，当前任务没有新获取的检索证据可供它组合。主 Agent 后续可能自行补救，但这不是一个依赖完整的子任务计划。
- 角色数量也不等于模型调用数：检索工具返回后通常还需要模型消费结果。

修复要求：按依赖和最小完成成本规划；预算不足时走可完成的单 Agent/直接检索路径或明确降级。优先去掉可选评审，不能保留依赖已删除输入的步骤。验收须从正常 4 次入口覆盖，而非只给编排器 12 次预算。

### V3 / P2：证据与版本还不是精确核验

位置：`ai/service/FashionMultiAgentOrchestrator.java:1049`、`:1076`、`:1103`、`:942`、`:613`。

- `isBacked` 使用 `contains`，并允许去掉 `@v` 后匹配。
- 探针实际复现：来源只有 `evidenceId=312` 与 `77@v1`，Stylist 交接中的 `12`、`77@v999` 仍被接受。
- 权威候选校验目前只应用于检索角色，并不对 Stylist/Critic 同等复核；历史 evidenceIds 也没有在此逐条权威回读。
- 过滤结构化引用后，原始 `output` 仍被传给下游。提示词提醒不能当事实是有用防线，但不等于后端精确约束。

修复要求：后端登记有类型的精确引用（来源、对象 ID、版本、所属用户、来源步骤/消息），下游只能引用已登记且仍有效的条目；交接使用清洗后的结构化数据。不要把此问题夸大成已证明的越权写入，最终业务写入仍有独立校验。

### V4 / P2：恢复能解释中断，还没有真正有限续跑

位置：`ai/service/FashionAgentRunRecovery.java:47`、`ai/service/AiChatService.java:311`、`ai/orchestration/JdbcAgentRunStore.java:121`。

- `decide` 领取恢复任务后生成分类；聊天入口遇到恢复文案便直接返回，未把 READ_ONLY_REPLAN 送回编排执行。
- SQL 将状态改为 RECOVERING，但领取条件不接受 RECOVERING，没有对应的完成/释放或租约回收调用。再次“继续”可能无法领取，落回普通请求而失去这段结构化恢复指引。
- 任务确认有效期字段已入表，但字段存在并不代表“用户确认某个任务版本/目标版本”的完整状态机已经接好。衣物候选的独立过期/取消校验是已有能力，应保留。

修复要求：只读步骤进入有界重新规划；恢复领取有租约或明确终态；确认绑定目标及版本。可能已提交的写操作仍须先查回执，禁止把“没回执”直接当失败或自动重放未知写入。

### V5 / P2：精准历史查询停在存储层，工具入口仍走旧查询

位置：`ai/memory/JdbcConversationMemoryStore.java:215`、`ConversationHistoryTools.java:29`、`ConversationRecallService.java:26`。

- 新 `ConversationMemoryQuery` 支持时间范围和 turnKey；检索全仓调用方，只有数据库测试构造并使用它。
- 实际历史工具只收 String query，经 recall 调用旧的字符串 search。提示词中的日期不会自动转成 SQL 时间过滤。
- 工具分别只展示单消息前 900/2000 字符；向量输入只取前 6000 字符。原文仍可在 SQL 中保存/匹配，但模型没有 offset/chunk 入口去读后半段，不能保证命中后能取到完整关键证据。

修复要求：把结构化过滤条件接到工具→召回→存储→SQL 回读的整条链；相对日期明确时区；长消息提供有界片段和位置回读。不要求现在引入 BM25/reranker 服务，但基础精确定位不能用“后续压测”代替。

### V6 / P2：影子模式只有标志，没有真正禁止执行写操作

位置：`ai/evaluation/AgentReplayRunner.java:35`、`:43`、`AgentReplayEvaluator.java:62`；测试 `AgentReplayEvaluatorTest.java:73`。

- runner 仅向回调传入 true；`writeAllowed` 在生产代码没有调用方，因此不会主动拦截回调中的写路径。
- 当前 runner 测试把期望值直接复制成 observation，不经过项目路由/编排，并非主线离线回放。
- 安全探针只增加本地计数器模拟副作用；即使 shadow=true，回调仍执行。对业务原本允许写的 fixture，报告仍标为通过。
- 这证明“写拦截未接通”，不表示本次真的写入了衣柜或调用了外部 API。

修复要求：mock/录制模型驱动真实项目入口，在工具执行器统一拒绝 shadow 下的副作用；区分“计划调用写工具”与“真正执行写操作”；观察值从运行事件采集，不能直接复制标准答案。真实模型评测仍可后置。

### V7 / P2：共享快照的 revision 不是数据库记忆版本

位置：`ai/orchestration/AgentTaskMemorySnapshot.java:26`、`:49`；`ai/service/FashionMultiAgentOrchestrator.java:172`、`:370`。

- 当前共享快照确实不可变、有界，但内容主要是近期消息；revision 来自当前时间戳，而非数据库的 memory epoch/summary revision。
- 未绑定会话清理后的失效版本，也没有子任务继续执行前的权威失效检查；Planner 仍另行 compactHistory，角色约束/长期偏好未形成统一的结构化视图。
- 不应称其为完整“跨角色版本化权威记忆”。这不否定现有 SQL 召回的用户隔离和 epoch 校验，它们是不同层面的保障。

修复要求：快照带会话/用户作用域、epoch、摘要 revision 和来源引用；按角色投影；读取与交接前核验失效；只在同一 run 与同一版本内复用查询结果。

## 3. 本次验证证据

执行：

```text
mvn -o -Dtest=FashionWardrobeConfirmationServiceTest,FashionMultiAgentOrchestratorTest,ConversationMemoryDatabaseTest,ConversationContextServiceTest,AgentReplayEvaluatorTest,FashionAgentRunRecoveryTest,JdbcAgentRunStoreDatabaseTest test -q
```

首轮修复前的定向结果为 7 个测试类、52 项通过；最新修复后的全量结果为 **972 项测试，0 失败、0 错误、98 跳过**。Maven 生命周期包含编译，使用本地依赖与 mock/H2；跳过项主要是 Docker/外部依赖门禁。

补充诊断：`.planning/2026-09-18-agent-review/probes/FrameworkVerificationProbe.java`。从已有 Surefire XML 读取 `java.class.path` 后，用 Java source launcher 执行；只用进程内 H2、mock、反射调用本地函数和计数器。

```text
FIXED SQL_BINDING: durable attempt rows=1; requestId=review-request
FIXED BUDGET_DEPENDENCY: [WARDROBE_RETRIEVER, STYLIST] -> [WARDROBE_RETRIEVER]
FIXED EVIDENCE_MATCH: source=312/77@v1 rejects references=12/77@v999
FIXED SHADOW_GUARD: simulatedEffects=0; passedCases=1; adapter write skipped
```

**诊断程序退出 0 表示这 4 个修复通过。** V4/V5/V7 中尚未完成的部分仍基于调用链与全仓引用检查，未声称已用真实服务复现。

以前的“967 项发现、869 通过、98 跳过”和“970 项通过”都是中间批次结果；本轮已重新运行全量测试，最新数字以 972/0/0/98 为准，也不把它当作真实模型质量或生产可用性证明。

源码默认关闭 multi-agent、memory、summarization、semantic recall 等可选功能（`application.properties:96` 起）。这是配置默认值，不是对实际部署环境的判断；后续离线演示必须显式启用相应学习功能。

## 4. 收尾顺序，不扩大范围

1. **补子任务失效复核**：子任务开始及交接前重新核验 memory epoch/summary revision，避免已清理快照继续使用。
2. **完善证据与恢复细节**：补来源、对象、版本、用户、步骤字段，并补齐确认后受控执行和恢复终态。
3. **扩展离线闭环**：把假模型/工具执行接到真实编排器，覆盖取消、版本冲突、预算耗尽和记忆失效；报告关联样例/配置/提示词/schema 版本。
4. **再做真实联调**：真实模型、MySQL/Qdrant/微信、故障测试、压测和部署保持后置。

停止标准不变：原 F1—F6 的实现、调用入口和本地可重复证据对齐后，才称“学习版框架完成”。不新增 Agent 角色，不迁移八套框架，不以真实模型/压测被推迟为理由延期这些基础集成。

## 5. 现在可以怎样介绍项目

可以说：“已经实现受限多 Agent 编排、工具权限、业务幂等、分层记忆和历史召回的主体；正在收尾恢复、证据交接和离线评测的集成边界。”

暂时不要说：“全链路自动恢复完成”“精准召回已端到端验证”“影子模式已强制禁止写入”“准确率提升了某个百分比”。

## 6. 2026-09-18 收口复核补充

后续收口已实现并验证三项学习版边界：权威记忆版本失效检查、`task_version` CAS 恢复释放、真实子编排离线回放及 shadow 公共工具门禁。最新全量本地回归为 **975 tests, 0 failures, 0 errors, 98 skipped**，H2/mock 探针 4/4 通过，`git diff --check` 通过。

仍然保留的边界是生产增强而非本轮遗漏：独立 recovery lease token/expiry、完整 AiChatService 根链路回放、结构化来源元数据全量落库、真实模型/服务联调、压测和部署。以上测试数字不代表模型命中率或线上性能。
