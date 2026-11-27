# 微信穿搭 Agent：实现复核、借鉴方案与面试说明

复核日期：2026-09-18。范围为当前本地工作区；本轮未启动服务、运行数据库迁移或调用真实模型。复核后已完成多批小范围代码修复，并通过 957 个本地测试；这不等同于全部业务边界已经经过真实服务验证。

## 1. 结论

项目已经具备领域型 Agent 的主要组件：工具路由、有限多 Agent 协作、循环预算、搭配评审、衣物确认幂等、分层会话记忆、摘要和历史召回。适合定位为「基于 Spring AI 的受控多 Agent 穿搭助手」。

最值得继续投入的方向是组件之间的衔接：任务状态如何跨微信消息恢复、候选版本如何由业务表做最终真实性校验、以及如何用真实样本评测复杂协作是否值得。不能把组件名称齐全表述成运行已经完整可靠。

当前 source defaults 中，LLM 意图分析、多 Agent、记忆、摘要、语义召回、LLM 软评审都默认关闭。本次未读取部署环境中的有效配置，不能据此推断正在运行的服务是否启用。

## 2. 当前机制

```text
微信消息 + 发送者身份 + 平台事件 ID
  ↓
接收与去重 / 当前用户会话
  ↓
确定性快捷命令（确认衣服、选择方案等，命中可直接执行）
  ↓ 未命中
上下文装配（记忆功能开启时）
  ├─ 旧摘要
  ├─ 尚未被摘要覆盖的原文
  ├─ 明确的长期偏好
  └─ 当前业务状态
  ↓
规则路由 → 可选结构化 LLM 意图分析 → 后端工具白名单
  ├─ 信息不全：询问用户
  ├─ 普通请求：主 Agent 调用工具
  └─ 符合条件的穿搭推荐且开关启用：
       Planner 从预设角色中选择
          ↓
       个人衣柜检索 / 外部参考检索（允许跨来源时可并行）
          ↓
       Stylist 搭配建议
          ↓
       可选 Critic 评审建议
          ↓
       主 Agent 接收子任务参考，调用权威业务工具
  ↓
后端校验来源、衣物、版本、业务状态、必要的用户确认
  ↓
业务执行 / 回复证据校验 / 特定入柜操作的回执恢复
  ↓
保存本轮聊天结果，回复用户
```

这是混合模式：角色选择由模型参与决定，阶段顺序由代码确定。子 Agent 使用同一个 ChatModel 也可以形成不同角色，关键是职责、上下文和工具权限的区分，不要求各自训练一个模型。

### 三种循环需要区分

1. 工具循环：模型提出工具调用 → 后端执行 → 工具结果回传 → 模型继续。BoundedToolCallingManager 限制工具批次，AgentExecutionBudget 限制整次请求共享的模型调用与工具轮数。
2. 质量修复：回复证据守卫最多进行一次修复调用；搭配服务的可选软评审可触发一次确定性候选重算，并重新检查硬规则。这些路径不同，不宜宣称存在一个统一、无限自我反思循环。
3. 跨消息继续：业务候选和部分选择状态已经存在；现在增加了轻量 agent_run/agent_step 账本、主 Agent 成功/失败收口、V35 重启安全的入柜尝试引用和 receipt-first/read-only/clarification 三类恢复决策，但还没有自动恢复执行器。

Critic = 评审员；Stylist = 搭配师；Planner = 规划器；Retriever = 检索员。

### 三种记忆与两种“找回”

| 内容 | 当前存储/使用 | 边界 |
|---|---|---|
| 原始对话 | chat_messages，按用户、memory_epoch、90 天期限读取 | 超过保留期的原文不再提供；物理清理分批执行 |
| 会话摘要 | chat_context_summaries，每会话一个有效摘要和覆盖游标 | 结构化事实 + 来源消息 ID，模型可能遗漏或误总结 |
| 长期偏好 | 复用 fashion_user_preferences | 原文到期清除来源指针，规范化偏好继续保留 |
| 历史召回 | SQL 关键词基线；可选 Qdrant；RRF 融合；SQL 回读 | 找到相似记录不等于确认具体衣服或业务成功 |
| 业务结果恢复 | 入柜 operation_id 查询已提交回执；V35 额外持久化最近尝试的用户/候选/版本引用 | 引用只是跨进程定位线索，成功仍必须由业务回执证明；不能泛化为所有工具天然幂等 |

“召回”是按需找旧记录；“回收/清理”是删除过期记录。已有两者实现，但启用状态和缺陷应按本报告说明。

每次模型调用会带摘要、未覆盖原文、长期偏好和当前问题。默认达到 20 条消息等条件时，用“旧摘要 + 需要折叠的原文前缀”调用摘要模型；成功后保留约最近 10 条完整消息。10 条消息不等于 10 轮问答。失败时原历史仍保留，不能无声丢掉中间消息。

历史召回也不要求把全部 90 天原文塞进 prompt。用户问“小猫白 T 上次哪里不合适”，工具查候选证据，后端回读对应原始问答；需要操作衣服时，还要去业务表核验衣服身份与版本。聊天的 memory_epoch 是清空世代号，并非服装版本号。

## 3. 本次发现与优先级

### P0：清空失败可误报成功（已修复并回归）

证据：ConversationHistoryTools.clear 先调用 recordReceipt，再调用 AiChatService.clear。后者失败后工具返回 UNAVAILABLE，但 ConversationContextService.authoritativeReply 优先返回已经登记的成功回执。

复现结果：工具说清理失败，最终返回却以“已清空”开头。上一轮把回执移到 clear 前面是错误改动，应纠正。

修复结果：数据库清理成功后才登记成功回执；清理失败不会留下成功标记。新增 ConversationHistoryToolsTest 覆盖底层 clear 失败时 authoritativeReply 不得返回“已清空”。缓存/向量删除状态仍需后续按 R1 扩展为分层结果。

### P1：摘要失效后的分段重建与持久化任务已接通

旧证据：snapshot 忽略过期摘要，从原文起点加载；超过 maxSnapshotMessages=200 就抛错，prepare 还没有机会调用摘要器。forgetPreference 删除摘要也可能触发同类问题。

复现数据：201 条仍在 90 天内的原文，有效摘要覆盖前 200 条时可读最后 1 条；把摘要的最早来源改为过期后，读取报 offline backfill，系统没有提供该回填路径。

当前结果：snapshot 现在按倒序读取有界的最近窗口，再恢复时间顺序；返回 historyIncomplete 标记。摘要不完整时，prepare 会按 coveredMessageId 读取下一批旧消息，调用摘要器并以乐观 revision 推进覆盖游标；失败不推进游标，主上下文仍明确提示缺口。完整历史不会被假装已经恢复。

修复结果：新增 V33 摘要任务表和租约领取器。请求内仍做一次有界重建；历史缺口会留下只含会话/epoch/消息定位信息的任务，后台按批处理、指数退避重试，并在进程重启或租约过期后继续。清空后的旧 epoch 会被安全确认，不会恢复旧上下文。删除偏好后的派生索引失效仍属于后续增强。

### P1：子 Agent 历史查询没有真正接通（第一批已修复）

旧问题是：readToolsFor 加了两个历史读取工具，但生成检索子任务时又与 WARDROBE_READ_TOOLS 或 REFERENCE_READ_TOOLS 求交，导致历史读取工具被过滤。现在 childReadTools 会保留领域只读工具，并额外保留两个历史只读工具；Stylist/Critic 仍不直接遍历历史库。

准确描述：子 Agent 收到共享上下文，但不能宣称它们各自已经可以主动检索原文。

修复结果：个人衣柜候选会按当前用户和 draft version 校验；公共参考候选会按 candidateCode 和 imageAssetVersion 校验，两套身份空间不混用。文本证据账本仍只是第一层防幻觉边界，不能替代业务表存在性校验。

### P1：共享预算有上限，但未按任务规划合理分配

短纯文本请求默认 4 次模型调用；图片、文件或长文本默认 8 次。主模型、摘要器、意图分析、Planner、检索员、搭配师、评审员竞争同一预算。短请求若选择跨来源检索，主模型预留 + Planner + 两个 Retriever 已可用尽 4 次，Stylist/Critic 将降级或无法运行；真实检索工具后续模型调用还会消耗预算。

修复结果：仍按计划预估成本并共享预算；Planner 和子 Agent 的 Spring AI usage 元数据现在会写入 agent_steps，并原子累加到 agent_runs。供应商不返回 usage 时标记 unavailable，不写虚构 token。输入原文、隐藏思维链和完整提示词不进入运行账本。

### P1：结构化交接和工具结果状态已接通，业务真实性校验仍缺

TaskResult 原先定义了 candidateRefs 和 evidenceIds，但普通成功路径传入空列表。现在子 Agent 提示词要求 status/candidateRefs/evidenceIds JSON，TaskResult 会解析引用；成功只读工具的返回会进入有界证据账本，无法在账本中找到的引用会被过滤，非结构化输出标记为 INVALID_OUTPUT。个人衣柜检索的候选会由后端按当前用户和 draft version 再校验，公共参考候选会按 candidateCode 和 imageAssetVersion 校验，不通过就降为 NEEDS_MORE_DATA；两套身份空间不会混用。每个子工具调用还会记录 SUCCEEDED/EMPTY/TIMED_OUT/FAILED 状态，modelRequests/toolRounds 仍是当前子任务级近似值。

剩余建议：让业务检索工具生成带用户范围、候选版本和来源类型的可信证据列表，再校验模型引用是其子集。文本账本只是第一层防幻觉边界，不能替代业务表存在性和版本校验。

### P2：召回与偏好更新仍是轻量基线

- SQL 使用中文双字词/英文词匹配，先取最近 100 个匹配候选再排序，可能漏掉更老的精确目标；没有 BM25、独立 reranker 或日期过滤参数。
- 可选向量以问答来源为单位建索引，长文本截断到 6000 字符，未采用完整主题切片。
- explicitLongTerm 以关键词规则识别长期意图；“今天不穿红色，但以后记住我喜欢宽松”这类混合句会被整体拒绝。
- 记忆意图路由优先返回记忆工具，混合“记住偏好 + 给我搭配”不能充分组合完成。
- 来源 ID 校验只能证明摘要引用存在，无法证明摘要没有改变否定、时间条件或语义。
- current vector projection 提供异步删除与重试，但未做真实 Qdrant 联调；读取过滤不等于外部索引已立即物理删除。

修复建议：先增加类型化查询条件（时间范围、衣物特征、候选 ID）、短问答切片、否定与更正保留测试、低证据时澄清。基线不足时再引入 BM25 或小型 reranker。无需一次性堆叠全部检索组件。

## 4. 最值得借鉴的成熟项目

以下是官方文档中的设计点及其本项目应用建议，不代表本项目已经直接依赖这些框架。参照的是截至复核日实际读取的资料。

| 官方项目 | 官方设计点 | 本项目最有价值的应用 |
|---|---|---|
| [AgentScope Java](https://java.agentscope.io/v2/en/docs/building-blocks/middleware) | 在模型、工具、推理、整体回复生命周期插入 middleware | 建统一模型调用入口，把预算、超时、追踪、角色上下文装配集中起来 |
| [LangGraph](https://docs.langchain.com/oss/python/langgraph/persistence) | Checkpointer 保存单线程执行状态，Store 保存跨线程长期信息 | 区分当前任务状态、聊天历史、用户偏好；补轻量执行检查点 |
| [Microsoft Agent Framework](https://learn.microsoft.com/en-us/agent-framework/workflows/checkpoints) | 保存工作流检查点并恢复，恢复依赖稳定执行器身份 | 微信用户隔一会儿回复“确认”时，恢复确定任务和待确认版本 |
| [ReMe](https://github.com/agentscope-ai/ReMe) | 来源记录、日级记忆、长期提炼分开；索引可重建；BM25/可选向量/RRF/片段回读 | 借鉴可追溯与可重建，不必把现有 MySQL 存储改成 Markdown |
| [TencentDB Agent Memory](https://github.com/TencentCloud/TencentDB-Agent-Memory) | L0 原文、L1 原子事实、L2 场景、L3 核心画像，按权限和预算召回 | 在偏好之外增加有期限的任务约束，区分“这次不穿”和“长期不喜欢” |
| [OpenAI Agents SDK](https://developers.openai.com/api/docs/guides/agents/orchestration) | 主代理管理专业代理与会话 handoff 是不同编排方式 | 微信场景保留主代理统一回复；专业角色返回经过校验的结果 |
| [agentUniverse](https://github.com/agentuniverse-ai/agentUniverse) | PEER：规划、执行、表达、评审的职责分离 | 让 Critic 检查真实候选，并输出具体可修复问题；限制修复次数 |
| [Coze Studio](https://github.com/coze-dev/coze-studio/blob/main/README.md) | 工作流、插件、知识库、发布及可视化资源管理 | 参考做运行轨迹和方案版本展示；当前无需替换 Java 系统或重建拖拽平台 |

[OpenAI 的追踪文档](https://developers.openai.com/api/docs/guides/agents/integrations-observability)也强调运行可观测性。项目已有 trace、Micrometer 和轻量运行账本，下一步应补真实子调用 usage、业务级证据校验和回放，而不是从零再建一套日志。

## 5. 建议收尾范围：修缺陷 + 三个交付物

P0 已修复，子 Agent 历史工具、结构化引用、摘要分段恢复、轻量任务账本、重启安全的业务操作引用和结构化只读恢复决策已经接通；离线回放评测契约也已补齐，真实证据评测和自动恢复仍按以下顺序实施。

### A. 可恢复的任务单

已增加轻量 agent_run / agent_step 持久化，保存 runId、用户 scope、阶段、子任务状态、证据引用、调用计数、剩余预算和配置版本，不保存模型隐藏思维链；主模型成功或异常后会收口运行状态，后续消息可以原子认领一次恢复检查，并得到 receipt-first、read-only re-plan 或 clarification 的结构化判定。入柜确认另外持久化用户/候选/版本/operation_id 尝试引用，进程重启后可据此定位回执查询，但引用本身不证明成功，也不会触发自动写重放。后续还要补 taskVersion/目标候选版本/待确认动作，以及真正的恢复执行器。服装 version 用于目标身份，operation_id 用于同一业务操作的重试去重。

建议阶段：NEEDS_CLARIFICATION → RETRIEVING → STYLING → REVIEWING → WAITING_CONFIRMATION → EXECUTING → COMPLETED / FAILED / UNKNOWN / CANCELLED。

用户确认必须绑定 action、targetId、expectedVersion、有效期；目标发生变化就重新确认。Checkpoint 记录“走到哪一步”，业务幂等回执证明“写操作是否提交”，两者都需要。

验收例子：推荐完成等用户确认时模拟重启；恢复后继续同一方案；重复确认不重复入柜；旧版本确认不会写入新版本。

### B. 角色之间传递可核验的证据

检索输出带来源与版本，Stylist 只能选其中的衣物，Critic 校验硬约束并提出最多一次修复建议。查询失败、没有候选、候选含糊要有不同状态，避免用一段“SUCCESS”文本掩盖差异。

固定业务计划可以复用为小型领域流程，如“衣柜通勤搭配”“缺单品再查外部参考”“已选搭配试衣”。是否调用专业角色由任务需要与预算共同决定。

验收例子：两个相似白 T 必须澄清；外部商品不能标为个人衣物；子 Agent 编造的候选 ID 被拒绝；历史相似但当前已删除的衣物不能继续执行。

### C. 可回放的小型质量评测

建议准备 30—50 条人工标注样例，覆盖正常搭配、否定、更正、同款不同图案、摘要遗漏、90 天过期、摘要重建、工具超时、数据库失败、重复确认和用户取消。开发集和保留验证集分开。

同一批样例比较单 Agent/多 Agent、仅近期历史/摘要/摘要+召回。记录任务完成率、目标命中率、正确拒答/澄清率、每次模型调用数、实际 token、耗时。样本小就同时报告原始数量，避免把一两条的差异包装成稳定提升。

项目已有 MultiAgentAdmissionPolicy 类和门禁测试，并新增 AgentReplayEvaluator 统一案例、观察结果、缺失样本、证据违规和影子写入指标；这些仍不是实际测量结果。离线 mocks 可以验证约束和故障行为；真实模型质量必须有真实请求样本才能声称改善。

## 6. 目标流程（包含下一轮建议）

```text
用户消息
  ↓
恢复任务单，区分新任务/继续/修改/取消
  ↓
解析约束与目标，含糊则询问
  ↓
装配：近期原文 + 有界摘要 + 明确偏好 + 必要历史证据
  ↓
成本评估与路由
  ├─ 简单请求 → 单 Agent/确定性服务
  └─ 复杂请求 → 受限多 Agent
       只读检索（可并行）
         ↓ 可核验候选与版本
       Stylist
         ↓
       后端硬校验 + 按需 Critic
         └─ 明确问题时最多修复一次
  ↓
持久化方案和待确认目标
  ↓
用户确认绑定衣物/方案版本
  ↓
业务幂等执行，超时按 operation_id 查回执
  ↓
回复真实结果，记录可回放轨迹

后台：分段摘要重建、索引维护、过期清理、偏好来源失效处理
```

## 7. 面试应该突出什么

亮点是业务约束下的工程取舍。这些能力也可以由优秀工作流实现；不应宣称工作流做不到或多 Agent 天然更准确。

1. **受限动态协作**：模型决定需要哪些专业角色，后端固定权限和阶段；读任务能并行，写动作集中校验。
2. **记忆与业务事实分离**：摘要帮助理解，原文帮助核实，实时业务表确认衣物版本，事务回执确认写入结果。
3. **超时结果恢复**：入柜数据库已提交、模型回答失败时，按稳定 operation_id 返回已有结果，避免重复入库；承认不能阻止模型超时本身。
4. **有边界的质量修复**：硬规则检查来源、身份、组合完整性；模型评审处理搭配适合度；设共享预算和修复上限。
5. **可验证的优化路径**：保留单 Agent 基线、功能开关和小样本回放，知道什么时候复杂协作值得额外成本。

可直接使用的说明：

> 我做的是微信穿搭领域的受控多 Agent 系统。模型负责意图理解和专业角色选择，后端控制工具权限、衣物身份、版本和最终写入。短期上下文通过近期原文和增量摘要维护，长期偏好单独保存，摘要不够时按需回查原文。入柜确认用业务幂等键和数据库回执处理提交成功但回答超时的情况。当前我重点完善任务恢复、结构化证据交接和回放评测，避免仅凭 Agent 数量判断效果。

常见追问：

- **为什么不直接做工作流？** 固定业务约束用工作流更可控，自然语言理解和角色选择交给模型；两者组合。
- **多 Agent 一定更好？** 不一定，额外模型调用有成本和延迟。只在分工、工具权限或并行性有实际收益时启用，用同一批样例比较。
- **摘要能保证不丢信息吗？** 不能。保存覆盖游标和来源，保留近期完整原文，重要业务状态不只放摘要，需要时回读。
- **Checkpoint 能防重复写吗？** 不能天然保证。它恢复流程进度；数据库唯一约束和业务回执约束副作用。
- **如何防止认错白 T？** 类别/颜色只是检索条件；最终绑定 candidateId 或 garmentId 与版本，有多个候选就询问。
- **为什么参考大厂方案却不用整套框架？** 当前 Spring AI/MySQL 已承载业务；借鉴边界、契约、恢复和评测机制比整体迁移更符合项目规模。

## 8. 校验记录与范围

- 核对已有 Surefire 报告：当前全量本地回归 957 项，失败和错误均为 0，98 项跳过；新增定向回归也全部通过。
- 运行新增本地 AgentReviewProbe，使用 mock 和现有测试类创建的临时 H2，无真实用户数据库、模型或向量服务调用。
- 该探针在修复前复现了清空失败误报成功、摘要过期后的长历史读取阻塞及子检索员缺少历史工具；修复后相关回归测试通过，摘要支持按游标分批重建和跨进程租约任务，运行账本记录阶段、证据与 provider usage，入柜尝试引用可跨进程定位 operation_id，恢复决策已经区分回执优先、只读重规划和信息不足，自动业务写入恢复仍待实现。
- 没有测量真实召回准确率、压缩保真度、调用成本下降或生产吞吐。不能写“准确率提升 xx%”。
- 本报告与计划记录使用 Planning with Files 保留证据。本轮相关代码已改动并通过 957 个本地测试及编译；真实服务和压测仍未执行。

关键定位：

- [清空工具回执顺序](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/memory/ConversationHistoryTools.java:76)
- [摘要失效与有界加载](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/memory/JdbcConversationMemoryStore.java:118)
- [子 Agent 工具分配](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/FashionMultiAgentOrchestrator.java:147)
- [短请求共享预算](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/orchestration/AgentExecutionBudget.java:29)
- [结构化交接结果构造](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/FashionMultiAgentOrchestrator.java:664)
- [本次诊断探针](D:/YKD-summer/.planning/2026-09-18-agent-review/AgentReviewProbe.java)
