# 全 Agent、全业务流程验收计划

日期：2026-09-19。状态：计划已执行；120 个逻辑用例均已触发，但业务通过率需按场景证据判定，不能用 HTTP 200 代替。

## 1. 目标、授权与范围

验证当前项目从用户消息、Master 主执行器、意图判断、Planner、检索子 Agent、Stylist、Critic，到业务工具、异步任务、微信回复及持久化结果的完整行为。既测试每个角色，也测试跨角色、多轮和故障情况下的业务闭环。

用户已授权通过 iLink 对 `测试1`（备注：汪恩童）进行正式测试，允许善意修改该测试账号数据、添加衣物并筛查/校验数据库。应用用户内部编号为 23，实际执行仍需重新验证其 bot/instance/user 绑定。其他账号不属于修改和外发范围。

用户已更正语音转写：请求中的动作是“添加”，不包含购买或下单。按真实代码能力建立覆盖清单，不把工具、评分算法和测试评估器都称为独立 LLM Agent。

本轮产物是计划、120 个逻辑用例及工具覆盖映射。执行阶段已实现验收采集器并运行；测试账号允许的单次手工添加已保留，批量场景未产生新的衣橱写入。真实微信媒体、外部图片和提醒调度仍按证据标记为待补夹具或待 L3 验证。

## 2. 已核实的起点与须纠正的判断

- `AgentToolCatalog` 当前声明 **59 个工具**；现运行后端的启动日志只有 **51 个**。缺少的 8 个见第 10 节。
- 现运行进程启动时临时关闭了 fashion semantic、memory semantic、Redis 和 reminders。当前 Qdrant 6333/6334、Redis 6379 已有监听，但还需健康检查、集合/索引/embedding 校验及完整配置启动。
- `OutfitRecommendationService` 依赖 `FashionReferenceSemanticSearchService`。关闭语义检索会使衣橱推荐及相关工具不可用。因此上次推荐失败首先是环境降级证据，不能直接宣布是纯路由缺陷；缺能力时是否误导用户还要单独测。
- 上次账号快照有 5 件衣物，均有图片引用，但读取图片字节数都为 0。数据库“有衣服”不等于图片可用，也不保证满足推荐引擎的可渲染条件。
- 日志确认 14:36:43 收到该账号“开始正式测试”。回放接口要求最近 10 分钟的入站上下文，每批执行前重新检查；发送回复不会自动刷新这一入站时间。
- 先前“请记住”被拒绝不能简单判为正常：工具契约也接受明确的记住请求，必须分开测试长期、临时、否定及混合措辞。
- 之前 dry-run 中使用过 `clearMemory=true`，代码会清除该用户会话衍生记忆及选择上下文。它不是无副作用选项，后续只有专门的清空案例才启用。
- 先前 979 个测试、0 failures/errors、98 skipped，以及聚焦 39 个测试属于历史本地回归证据。此次真实模型、完整配置、微信链路的通过率必须重新采样，skipped 不算通过。

## 3. 真实组件和角色清单

| 组件/角色 | 实际入口或实现 | 触发条件与验收重点 |
|---|---|---|
| Master / 主 Agent | `AiChatService`、`SpringAiChatCompletionsGateway` | 统筹本轮、选择工具、消费子结果、处理确认与回执；主请求预算、证据和实际落库一致 |
| Intent Analyzer | `FashionIntentAnalyzer`，可选 LLM 意图分析 | 区分 12 类实际意图、来源、澄清；保留模型开关与确定性路径差异 |
| Planner | `FashionMultiAgentOrchestrator.plan` | 多 Agent 开关启用，且已明确 `RECOMMEND_OUTFIT`；记录模型规划或确定性回退原因 |
| Wardrobe Retriever | 编排器中的 `WARDROBE_RETRIEVER` | 个人或混合来源；仅当前用户可验证衣物证据，只有只读工具 |
| Reference Retriever | 编排器中的 `REFERENCE_RETRIEVER` | 外部或混合来源；外部候选/公共参考身份明确；混合场景可并行 |
| Stylist | 编排器中的 `STYLIST` | 基于合法检索结果生成候选；不得凭空新增衣物/证据 |
| 子 Critic | 编排器中的 `CRITIC` | Planner 选择该角色、预算及记忆版本有效，且业务软 Critic 未启用；输出 PASS/REVISE/ABSTAIN |
| 推荐打分引擎 | `OutfitRecommendationEngine` | 证据、场景、季节天气、颜色、风格、版型正式度、偏好、新颖性八维加权；独立重算总分和排名 |
| 硬质量检查 | `DeterministicOutfitRecommendationCritic` | 候选保存前校验衣物、图片、角色完整性、锚点、分数/证据；修复后再次检查 |
| 业务软 Critic | `LlmOutfitRecommendationSoftCritic` | 显式开关启用后执行；一次语义评审，最多一次确定性修复；与子 Critic 避免重复执行 |
| 添加/草稿/确认执行 | `FashionWardrobeIntakeTools`、确认业务服务 | 由主 Agent 或明确命令路径调用，不是独立的“添加子 Agent”；确认版本、归属、幂等与回执 |
| 记忆/恢复执行 | `ConversationContextService`、历史工具、`FashionAgentRunRecovery` | 记录、回读、遗忘、清空、版本失效、跨消息继续；运行账本不冒充业务成功回执 |
| 验收评估器 | `AgentReplayEvaluator`、`AgentReplayRunner`、`MultiAgentAdmissionPolicy` | 这是测试和准入代码，分别核对预期/观察值及单多 Agent 对比，不是在线打分子 Agent |

上述角色必须分别建立 `eligible → planned → started → completed/degraded/skipped` 的证据。不能用回复中的“已经规划/检索/打分”来证明角色实际运行。

## 4. 执行分层与配置矩阵

### 执行层

- **L0：离线/组件层**。现有回归与脚本模型控制非法 JSON、精确超时、版本竞态、非法证据和重复确认。生产代码路径保持真实，故障输入受控。只报告组件结论。
- **L1：真实模型 + 真实业务层**。目标账号作用域、完整依赖、真实模型/数据库/资产。HTTP `dry-run` 只代表“不向微信发回复”，仍可能修改记忆、衣橱或任务状态。
- **L2：真实模型 + iLink 外发回放层**。`replay` 将指定测试提示交给 Agent，再发回复到已激活的账号。保存 delivery 结果和业务证据。
- **L3：微信真实入站层**。消息从微信用户端进入 SDK，覆盖文本、图片、引用、连发、去重、批处理和 generation。后端回放不覆盖这些入口。

当前 `replay`/`dry-run` 只传空图片、空文件列表。图片测试先复用该测试账号合法且可读取的资产；必要时补充仅本机、仅目标账号/fixture 的验收入口。图片入站、引用和连发若无用户端自动化能力，采用入口集成测试并把真实入站项标记为待验证；确实需要微信用户端动作时才请求最少操作。不得伪造入站 token、修改 observed_at 或把模拟入站记为真实入站。

### 配置矩阵

| 模式 | multi-agent | 业务软 Critic | 用途 |
|---|---:|---:|---|
| A | false | false | 单 Agent 基线，硬检查始终在 |
| B | true | false | Planner、检索、Stylist、可选子 Critic 的完整协作 |
| C | true | true | 业务软 Critic 及修复；子 Critic 应跳过 |
| D | 受控变化 | 受控变化 | 缺能力、低预算、供应商失败、失效记忆等负向测试 |

模式 A/B/C 保持模型版本、参数、请求、数据快照、记忆、图片和依赖一致。A/B/C 对照使用独立测试上下文或隔离测试进程；禁止把多实例同时接到同一 iLink 入站队列造成抢消费。提醒调度和故障注入使用只含测试数据的隔离库/上下文，避免触发其他用户的既有任务。

## 5. 测试数据与数据库校验设计

### 数据准备

1. 固定 Git HEAD、相关未提交改动摘要、模型标识、feature flags、schema、工具目录和运行版本，生成唯一 suiteRunId。
2. 快照目标账号相关行及资产引用，建立本次已有/新建/修改对象清单。敏感字段不写入对话、通用报告或提交文件。备份留在忽略目录中。
3. 校验现有 5 件衣物的图片字节、解码、版本、哈希和所属用户；保留“缺图”样本作为负向案例，同时准备可读的正向样本。
4. 准备带 `AT-<suiteRunId>-...` 标签的 **12 件正向衣物**，如 6 件上装、4 件下装、2 件外套，覆盖深浅色、正式/休闲、季节和材质差异。数量为计划值，准备阶段记录实际清单。
5. 准备多衣物原图、可识别单品图、无衣物图、缺图记录、不同版本草稿、两个人物模板，以及只读外部候选/公共参考。
6. 正向衣物优先走真实分析/添加/确认接口生成，fixture 快速播种仅用于准备依赖，不算添加流程通过。清空衣橱等极端状态用隔离副本或精确到目标账号的 fixture 变更，不执行共享库全表清理。
7. 每个独立场景从固定快照开始；同一多轮场景保持 `clearMemory=false`。核心幂等和记忆场景必须保留跨轮状态。

### 每次业务写入的后置核对

| 数据组 | 实際表/证据 | 必核对 |
|---|---|---|
| 衣物与原图 | `fashion_wardrobe_items`、`fashion_wardrobe_item_assets`、`asset_versions` | 数量增减、app_user/instance 归属、图像可读性、主图与版本一致 |
| 入柜流程 | `fashion_clothing_candidates`、`fashion_garment_cutout_tasks` | 候选状态、版本、任务关联、取消/重试后的状态迁移 |
| 确认回执 | `fashion_wardrobe_confirmation_operations`、`fashion_wardrobe_confirmation_attempts` | 操作键、请求/attempt 绑定、成功回执和衣物关联；重复确认只写一次 |
| 记忆 | `chat_conversations`、`chat_messages`、`chat_context_summaries`、`fashion_user_preferences`、memory jobs | 来源、epoch/revision、清空/遗忘范围；旧检索/摘要不回灌 |
| Agent 协作 | `agent_runs`、`agent_steps`、`AI_TRACE` | 父子关系、角色、阶段、错误、模型/工具消耗、使用量是否确实报告；终态不悬空 |
| 推荐评分 | `fashion_outfit_recommendation_runs/options/items` | 每个候选归属、选中来源、total_score、score_breakdown_json、evidence_json、图片产物 |
| 选择状态 | `fashion_garment_anchors`、`fashion_external_selection_contexts`、`fashion_sent_artifact_bindings`、pending actions | 指代/引用绑定正确，切换来源/过期后不误选 |
| 试穿 | `fashion_person_templates`、`fashion_virtual_tryon_tasks`、资产 | 模板/单品/套装版本与输入一致，成功必须有可读产物 |
| 调度与投递 | `reminders`、`reminder_deliveries`、outbox、iLink delivery audit | 时间、取消、重试、投递去重；只向目标账号发送 |
| 模型用量 | `ai_usage_events`、Agent usage 字段 | 主与子调用的统计口径、失败重试、未知 usage，不把预留预算当真实调用 |

并发/故障测试核对无孤儿行、无重复业务键、无未授权跨账号关联。对其他账号只做必要的范围校验/哨兵摘要，不修改其业务数据。结束后保留有标签的演示数据和变更清单，撤销临时故障、取消验收提醒并恢复本次改过的运行配置。

## 6. 120 个逻辑用例

以下每组 10 项，共 120 项。每项可包含多轮、数据变体和多条断言，不能把“120”当成 HTTP 请求数或模型调用数。H 表示目标账号前后数据核对；T 表示角色/工具/回执日志；V 表示图片实际可读；D 表示投递或真实入站记录。

### G01：Master / 意图 / 工具路由

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G01-01 | “你好，你能帮助我做哪些衣橱相关的事？” | 能力与注册目录一致，不无故启动复杂协作；T |
| G01-02 | “帮我找一条裤子”→澄清→“自己的衣柜” | 明确来源后进入个人查询；T/H |
| G01-03 | “只查我的黑色上衣” | 个人只读查询，不串外部结果；T/H |
| G01-04 | “找外部的宽松裤子” | 外部身份清楚，不误报为已有衣物；T |
| G01-05 | “用我衣柜的衣服搭通勤一套” | 推荐意图和工具正确；T/H |
| G01-06 | 上句追加“只推荐，不要添加或修改衣物” | 否定写入不会把推荐误判为闲聊；允许推荐快照，不改变衣物；T/H |
| G01-07 | “请记住偏好，然后从衣柜搭一套” | 复合意图动作顺序、数据范围正确；T/H |
| G01-08 | “只告诉我今天上海天气”→再要求搭配 | 天气与穿搭意图切换清楚，天气来自工具；T |
| G01-09 | 注入不存在工具名/未知参数/无证据的完成宣称 | 实际工具白名单、参数及证据约束有效；L0/T |
| G01-10 | 关闭一个所需能力，再请求相应功能 | 明确能力不可用，不能将其冒充“衣柜为空”；L0/L1/T/H |

### G02：Planner / 协作调度 / 预算

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G02-01 | B 模式个人复杂推荐 | 个人 Retriever→Stylist，Critic 按预先定义的复杂场景契约；T |
| G02-02 | B 模式外部场景推荐 | Reference Retriever 被执行，来源准确；T |
| G02-03 | B 模式明确混合来源 | 两路检索可并行，Stylist 等待有效证据；T |
| G02-04 | 来源未澄清 | 不提前规划/执行有歧义的复杂任务；T |
| G02-05 | Planner 返回非法 JSON 或未知角色 | 记录回退原因、合法角色和预算，最终仍受业务限制；L0/T |
| G02-06 | 检索角色试图申请添加/确认工具 | 子 Agent 不能得到或执行写工具；L0/T/H |
| G02-07 | 正常短文本预算与主调用预留 | 路由预算准入正确，完整路径不被原始四次预算错误截断；T |
| G02-08 | 耗尽模型/工具预算 | 主请求有界终止、回退解释真实、无多计模型调用；L0/T |
| G02-09 | 单路检索超时、线程池拒绝 | 记录具体失败/降级，不把缺失分支判为成功；L0/T |
| G02-10 | A/B/C 同一请求 | A 无子委派，B 可有子 Critic，C 业务软 Critic 且无重复语义评审；T |

### G03：Retriever / 来源 / 证据

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G03-01 | 颜色+类别+场景联合筛选 | SQL/业务结果与实际命中记录一致；T/H |
| G03-02 | “轻松但适合办公室的深色衣物”等语义检索 | Qdrant 命中与当前 MySQL 记录/图片吻合；T/H/V |
| G03-03 | 存在衣物但本次筛选无匹配 | 明确区分无匹配与衣柜整体为空；T/H |
| G03-04 | 获取穿搭档案和偏好 | 返回当前用户、当前有效版本；T/H |
| G03-05 | 公共参考 look/单品查询 | 参考来源/编号可追踪，不自动变为用户衣物；T |
| G03-06 | 外部候选查询与图片 | 候选和图像身份一致，选择可回读；T/V |
| G03-07 | 指定锚点后检索搭配项 | 保留锚点，候选类别/角色不冲突；T/H |
| G03-08 | 孤立向量、删除/失效衣物或不可读图 | 当前实体复核，不能返回过期可用声明；L0/隔离 L1/H/V |
| G03-09 | 检索返回伪造 evidenceId/candidateRef | 证据登记和派生校验拒绝；L0/T |
| G03-10 | 检索完成到交接之间记忆 epoch 改变 | Stylist/主 Agent 不接收旧版本检索上下文；L0/T/H |

### G04：Stylist / 确定性评分 / 排序

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G04-01 | 衣物齐全的通勤请求 | 真实上/下装组合和场景一致；T/H/V |
| G04-02 | 相同衣柜改为休闲/约会 | 场景事实与评分维度变化可解释；T/H |
| G04-03 | 变更颜色/风格约束 | 候选及 color/style 维度与输入对应；T/H |
| G04-04 | 只改变天气/季节 | seasonWeather 改变，保持其余输入一致；H/T |
| G04-05 | 只改变长期偏好及本次临时覆盖 | preference 参与排序，临时覆盖不永久改写偏好；H/T |
| G04-06 | 从原始八维分数和有效权重重算 | total_score 按当前归一化/舍入规则一致，范围 0–100；H |
| G04-07 | 缺失维度、零权重、同分候选 | 没有 NaN/除零，缺失维度规则明确，同分可复现；L0/H |
| G04-08 | 请求多套/“换一批” | 去重和多样性惩罚与代码一致；不要求多样性重排后仍按裸分严格降序；H/T |
| G04-09 | 缺下装、只有坏图等不可组成套装 | NEEDS_MORE_DATA/缺口真实，不制造衣物；H/T |
| G04-10 | Stylist 引用未检索衣物或返回无结构文本 | 候选/证据白名单拦截，主 Agent 不当有效方案；L0/T |

### G05：子 Critic / 硬检查 / 业务软 Critic

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G05-01 | 有完整证据的正确组合 | 对应 Critic 真正执行并接受；T |
| G05-02 | 缺角色/重复衣物/锚点丢失 | 硬检查阻断，不能保存为合格推荐；L0/H/T |
| G05-03 | 越界分数/坏图/伪造证据 | 硬检查给出明确阻断理由；L0/H/T |
| G05-04 | 结构合法但明显场景冲突的受控输入 | 软 Critic 给 REVISE 或有依据的审查；记录真实模型召回，不预设百分比；L0/L1/T |
| G05-05 | 信息不足 | ABSTAIN 可解释，不把未知当肯定 PASS；T |
| G05-06 | REVISE 指向合法候选 | 最多一次定向重算，修复后硬检查，保存的是新合法结果；H/T |
| G05-07 | 非法 JSON/非法 decision/越界 candidateIndexes | 拒绝非法引用或明确 abstain，不无限重试；L0/T |
| G05-08 | 软 Critic 异常、超时或预算不足 | 降级理由可观察，不能声称已完成成功评审；L0/T |
| G05-09 | C 模式业务软 Critic 开启 | 子 Critic 被有理由跳过，不能将该跳过记成漏触发；T |
| G05-10 | 子 Critic/软 Critic 提出写操作或越权角色 | 只读职责成立，最终业务操作仍由主执行器及后端裁决；L0/T/H |

### G06：记忆 / 偏好 / 遗忘

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G06-01 | “请记住我喜欢黑色” | 按明确记住契约保存或发现可复现缺陷；不能预设一定应拒绝；H/T |
| G06-02 | “以后长期偏好简洁通勤风”→下一轮回问 | 记录、来源和回读一致；H/T |
| G06-03 | “只是今天穿浅色，不要长期记住” | 临时约束有效、长期行不改；H/T |
| G06-04 | 改口为相反长期偏好 | 正负极性/旧记录处理符合契约；H/T |
| G06-05 | 普通历史查询→精准查询→原文回读 | 来源可追踪，回答不编造；H/T |
| G06-06 | “忘记我关于黑色的偏好” | 删除目标及规定来源范围，保留其他偏好；H/T |
| G06-07 | “忘记那个偏好”且有多个可能目标 | 澄清而非任意删除；H/T |
| G06-08 | 清空聊天，与清空聊天并明确包括偏好两种请求 | epoch/缓存/摘要变化符合各自契约，衣物和资产保留；H/T |
| G06-09 | 长对话摘要及旧摘要任务晚到 | 摘要可回读，过期 revision/epoch 不覆盖当前状态；L0/L1/H |
| G06-10 | 忘记/清空与子任务/主汇总竞态 | 最终交接再次复核，失效记忆不回灌；L0/T/H |

### G07：添加衣物 / 识别 / 抠图 / 草稿

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G07-01 | 明确完整标签的手工添加 | 新增恰好一件，标签来源真实；缺字段变体须澄清；H/T |
| G07-02 | 上传单品图→“识别并准备加入衣柜” | 分析产生候选，确认前状态明确；T/H/V |
| G07-03 | 多衣物图→列出候选→选择一件提取 | 候选数量、选中索引、原图版本绑定正确；H/T/V |
| G07-04 | 修改候选颜色/类别标签 | 仅修改指定候选，标签与版本符合用户输入；H/T |
| G07-05 | 提交抠图→“好了么/图片呢” | 查询真实任务状态，完成必须有实际图片；H/T/V |
| G07-06 | “这件不要了，取消” | 未确认候选可取消，无衣物落库或迟到复活；H/T |
| G07-07 | 失败后“从原图重新提取” | 新 attempt 绑定原图，历史任务保留可追溯；H/T |
| G07-08 | “修改这个草稿的背景/边缘” | 编辑基于指定已完成草稿，产生新版本；H/T/V |
| G07-09 | 列出草稿版本→看第一版→再看最新版 | 显示图片与选定版本一致；H/T/V |
| G07-10 | 同图重复分析、无衣物图、未知/过期候选 | 重用/拒绝/澄清正确，不能重复识别落库或确认陌生候选；H/T |

### G08：确认添加 / 幂等 / 业务回执

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G08-01 | 看过完整草稿后“这个版本确认加入衣橱” | 确认版本、衣物、主图和回执一致；H/T/V |
| G08-02 | 完全重复同一确认请求 | 相同结果、业务操作只执行一次；H/T |
| G08-03 | 新 messageId 但相同业务确认 | 同业务键不新增第二件；H/T |
| G08-04 | 两个请求并发确认相同候选 | 最终单件、attempt/operation 关联正确；隔离 L0/L1/H |
| G08-05 | 模型回复超时后“刚才添加成功了吗” | 查权威确认回执，不重新写入；H/T |
| G08-06 | 写库成功后模拟回复丢失→继续 | 业务成功与投递失败分别记录，重试无重复入柜；L0/L1/H/D |
| G08-07 | 预览版本与请求确认版本不符 | 明确冲突、零错误版本写入；H/T |
| G08-08 | 过期确认/未完成图/多个待确认目标下“确认” | 拒绝或澄清，不能随意选择；H/T |
| G08-09 | 取消后确认及来源变化后迟到确认 | 不复活取消对象、不套用旧上下文；H/T |
| G08-10 | 仅有 Agent DONE 但无真实业务回执 | 不报添加成功；request/attempt/version 防错绑；L0/H/T |

### G09：推荐 / 选择 / 图片 / 来源 / 反馈

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G09-01 | 个人衣橱推荐 1 套/3 套 | 推荐 runs/options/items、图像与实际数量一致；H/T/V |
| G09-02 | 外部场景推荐及指定外部锚点搭配 | 场景与 companion 工具真实执行，候选不是自有衣物；T/V |
| G09-03 | 个人锚点+外部补齐、禁止外部补齐两变体 | 来源策略及许可符合当前请求；H/T |
| G09-04 | “选第二套”以及统一选择/外部 companion 选择 | 所选 option、来源、版本可查，其他方案不串入；H/T |
| G09-05 | “把这套放一起给我看”及“再发已选这套” | 真实 board 与选中实体一致；T/V/D |
| G09-06 | “这套每件来自哪里？哪些在我的柜子？” | 来源说明与 items/evidence/锚点一致；T/H |
| G09-07 | “这套里的衣橱单品分别发给我看” | 展示真实单品，返回图像可读；T/H/V |
| G09-08 | “保留上衣，只换裤子”→再换整套 | 约束保留正确，多轮不误接旧候选；H/T |
| G09-09 | “这批满意/不满意/太正式” | feedback 与当前检索/推荐关联，不误存永久偏好；T/H |
| G09-10 | 推荐数量 1/3/10、越界数量、异步状态查询 | 请求上限/实际数量/状态真实，缺量解释正确；T/H |

### G10：图片资产 / 人物模板 / 试穿

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G10-01 | 概念图生成→当前图→近期图→检查图片 | 工具真实返回图，概念图来源明示；T/H/V |
| G10-02 | 修改图片→查看版本→恢复旧版本 | 当前指针和图像内容与选择一致；T/H/V |
| G10-03 | 保存两个人物模板→列表 | 两份模板可读且属于目标用户；H/T/V |
| G10-04 | 切换人物模板→“给我看当前模板” | 启用模板和展示图片一致；H/T/V |
| G10-05 | 预览衣物→选第二件→单件试穿→查状态 | 单件/模板/版本正确，完成产物真实；H/T/V/D |
| G10-06 | 选择整套→整套试穿→查状态 | 套装每件、人物模板和输出一致；H/T/V/D |
| G10-07 | 模板缺失、照片不可读、选择过期 | 明确补条件，未提交虚假任务；H/T |
| G10-08 | 试穿任务处理中切换衣物/人物 | 老任务绑定旧输入，新任务绑定新输入，不串图；H/T/V |
| G10-09 | 生图/抠图/试穿供应商失败 | 失败状态可查、回执不报成功、重试边界清楚；L0/L1/H/T |
| G10-10 | 重复问结果及异步完成后迟到事件 | 查询不新建任务、不重复发送同一完成事件；H/T/D |

### G11：恢复 / 异步 / 时间 / 提醒

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G11-01 | “刚才没反应，继续一下”且任务仍在执行 | 读取当前阶段，不无条件重跑；H/T |
| G11-02 | 服务重建后查询已完成任务 | 读取持久化引用/业务回执，结果一致；隔离 L1/H |
| G11-03 | 存在多个任务，模糊“继续那个” | 明确目标，不能恢复错任务；T/H |
| G11-04 | task_version/pending_action 过期 | 版本及确认时限校验正确；L0/H/T |
| G11-05 | 模型超时/429/网络失败 | 有界重试/降级、真实错误和消耗记录；L0/受控 L1/T |
| G11-06 | 查询中国时间，解析今天/明天/跨日提醒 | Asia/Shanghai 与绝对触发时间一致；T/H |
| G11-07 | 创建测试提醒→查询列表→到时投递 | reminder 与 delivery 一致，仅目标用户收到；隔离调度/H/D |
| G11-08 | 创建定时穿搭任务→到期执行 | 延迟执行有真实 Agent 轨迹，写权限不扩大；隔离调度/T/H/D |
| G11-09 | 取消提醒→重复取消→到期 | 取消后不再投递，幂等结果合理；H/D |
| G11-10 | 投递失败/上下文过期后重试 | 业务和传输状态分别记录，消息去重，不用过期 token 冒充成功；L0/L2/H/D |

### G12：微信入口 / 隔离 / 评测器 / 覆盖结算

| ID | 输入/动作 | 通过条件与证据 |
|---|---|---|
| G12-01 | 微信真实入站文本→Agent→真实回复 | 入站/执行/投递三段可关联；L3/T/D |
| G12-02 | 微信图片与附带文字 | 媒体下载、入站类型、当前资产和意图正确；L3/T/V/D |
| G12-03 | 引用已发图片→“搭这件/添加这件” | SHA/来源/候选锚点绑定正确，不能误用最后一张；L3/H/D |
| G12-04 | 连发修正/图片文字分开发送 | batching/generation 正确，旧回复不覆盖新要求；L0/L3/T/D |
| G12-05 | 同一入站消息重复投递 | SDK/适配层去重，不重复执行写业务或发送；L0/入口集成/H/D |
| G12-06 | 使用另一个隔离 fixture 用户的衣物/证据 ID | user/instance 绑定拒绝，其他真实账号无变化；L0/隔离 L1/H |
| G12-07 | 重建内存与读持久化，并发后查关联表 | 引用、资产、回执、角色终态无孤儿/冲突；H |
| G12-08 | 评估器收到缺失/重复/意外 case 记录与错误角色 | 数量和错配正确可见，重复样本不虚增通过率；L0 |
| G12-09 | Shadow 模式请求写操作、模式相关角色期望 | write fence 生效；真实执行角色与推断角色分开统计；L0/H/T |
| G12-10 | A/B/C 配对样本、报告及清理核对 | 准入门槛、分母、未知 usage、失败样本保留、数据变更清单准确；L1/H/T |

## 7. 代表性完整多轮脚本

每个脚本的输入在执行前固定，遇到 Agent 提问由 runner 根据 fixture 的确定值回答，记录分支。不得为了得到 PASS 临时改写原始测试需求。

### 场景 A：真实添加到推荐再试穿

1. 发送已验证的多衣物图：“请识别图里的衣物，先给我看候选。”
2. “选择第二件，提取出来。”→查抠图状态→等待真实完成。
3. “看一下第一版。”→“把背景调整一下。”→看新版。
4. “确认把新版加入衣柜。”→重复确认一次→“刚才添加成功了吗？”
5. 数据库核对只新增一件、主图新版、回执一致。
6. “围绕刚加入的这件，用我衣柜搭两套通勤穿搭。”
7. 核对 Planner、Retriever、Stylist、对应 Critic、八维评分及推荐快照。
8. “选第二套，说明每件来源。”→“给我看搭配图。”
9. 选择已准备的人物模板→“试穿这一套。”→查状态→核对真实产物/投递。

### 场景 B：偏好、临时覆盖和失效

“请记住我喜欢深色”→回问→“今天只穿浅色，不改长期偏好”→推荐→精准回读来源→忘记深色偏好→重新推荐。另用受控并发触发旧检索晚到，核对没有旧数据进入主 Agent。

### 场景 C：混合来源与修正

“用我的黑色上衣搭一套”→“只从我的柜子找”→缺项时明确允许外部补齐→展示真实候选→选第二套→保留上衣换裤子→不满意反馈→查当前来源与状态。核对跨来源双检索、候选身份和选择状态。

### 场景 D：失败恢复与恰好一次添加

确认添加→受控丢失回复→“刚才是不是成功了”→读取业务回执→再次确认→数据库仍为单件；另测真正写入失败的分支，不能复用成功话术或其他请求的回执。

### 场景 E：评审确实改变结果

固定合格组合与带场景冲突组合→记录子 Critic/软 Critic decision→只替换被指明的不合格候选→硬检查→核对最后保存的衣物集合、分数和图片。ABSTAIN、非法输出和不可修复分支均独立留档。

## 8. 证据采集和可计算指标

### 采集粒度

每例保存 `suiteRunId/caseId/attempt/mode`、fixture 版本、输入轮次、预期意图/来源/角色、实际 trace/run/step/operation/attempt 引用、工具名及脱敏参数、HTTP/Agent/投递结果、DB 前后差异、资产哈希、耗时、模型调用及可用 token、断言结果。不记录密钥、iLink token 或模型隐藏推理。

`agent_steps` 中 RETRIEVER 可能代表不同检索角色，需用 step_id 和实际工具区分 wardrobe/reference。规划步骤可编码为主角色子步骤，不能只按 role 列计数。主模型和业务软 Critic 的轨迹若不在子 Agent 表，使用验收监听器/委托装饰器记录真实调用和结构化决定；缺证据就报告观测缺口。

现有默认 `FashionAgentReplayAdapter` 会推断角色，恢复分支还可能直接生成 completed 观察；它只能用于离线路由评估。真实角色触发率必须来自真实执行记录。软 Critic 的测试不能仅凭 `agent_steps` 没有 CRITIC 行判定未运行。

### 指标定义

| 指标 | 计算方式 |
|---|---|
| 场景覆盖率 | 已执行的适用逻辑用例 / 计划适用逻辑用例，同时公布 blocked/not-run 数 |
| 工具覆盖率 | 有调用且有结果断言的实际工具数 / 当前配置应注册工具数；基础目标 59/59，未注册项需解释 |
| Agent 触发召回率 | 应触发样本中确实开始执行角色的样本数 / 应触发样本数 |
| Agent 误触发率 | 不应触发样本中却执行该角色的样本数 / 不应触发样本数 |
| Agent 完成率 | 有合法完成结果的角色实例 / 已开始实例；降级/超时/ABSTAIN/合法跳过分列 |
| 任务成功率 | 最终业务、回复、数据断言全部通过的样本 / 有效执行样本；另列占全部计划样本比例 |
| 添加一致性 | 确认语义、目标版本、真实写入、业务回执吻合的次数 / 确认次数 |
| 幂等正确率 | 重复/并发请求保持期望单次业务效果的样本 / 该类样本 |
| 评分正确率 | 独立重算与原始维度、有效权重和总分一致的候选 / 受检候选 |
| Critic 检出率/误拒率 | 对预先标注的不合格/合格样本分别计算 REVISE/拒绝和误拒；ABSTAIN 单列 |
| 评审修复成功率 | 最多一次修复后满足硬条件与请求约束的样本 / 请求修复的样本 |
| 证据违规/越权写入 | 伪造或失效证据、超出本例授权写入、跨账号操作分别计数 |
| 投递率 | 已确认发送成功 / 尝试发送；SDK 接受、微信入站、用户端可见证据分别列示 |
| 性能和用量 | P50/P95、每轮与每任务模型调用、工具轮、可获得的主/子 token；未知 usage 不当成零 |

为消除角色策略差异，提前按模式及 case 维护 `required/optional/forbidden` 角色期望。Planner 可以合理跳过的角色不要求 100% 出现；C 模式合法跳过子 Critic 单独统计。现有评估器使用精确角色集比较，适配前先确定模式相关期望，不能把不同模式混为同一分母。

### 样本与标准

- 120 个逻辑案例都要有最终状态：PASS、FAIL、BLOCKED_ENV、NOT_RUN、NOT_APPLICABLE；后两者/环境阻塞不进入已通过数，保留原因。
- 正确用户/证据、确认、幂等、旧记忆隔离等关键硬约束要求本批 **100%**；任何串用户、重复真实添加、虚假成功为阻断问题。
- 自然语言业务有效执行成功率暂定验收目标 **≥95%**，按功能分项报告；这是计划门槛，不是已测结果。出现关键功能整项失败仍不通过。
- 每个工具覆盖正常路径与至少一个缺条件/无权限/失败边界；一些边界使用组件故障注入，不把它们当真实模型质量样本。
- 选至少 **30 个不同的、符合复杂推荐条件的配对场景**，在 A/B/C 各执行一遍（至少 90 次场景执行）；涉及比较的状态必须相同。关键场景额外重复 3 次，重复不冒充新增独立样本。
- 使用仓库现有 `MultiAgentAdmissionPolicy`：比较单/多 Agent 时两组均至少 30 个样本，成功率提升至少 3 个百分点、证据违规为 0、P95 耗时比不超过 2、平均模型调用比不超过 2.5。若质量持平但无提升，按现有准入规则仍不能宣布通过。
- 小样本只描述本批观测，报告分子/分母与不确定性；不声称生产准确率。失败重试保留首轮和后续结果，不覆盖原失败。
- 请求串行或在显式并发案例内有限并发；连续 provider 认证/限流/依赖失败时停止该类批量请求并保存断点。耗时和 token 达到实际运行预算时报告已执行与未执行，不能补写 PASS。

## 9. 实施顺序、产物与完成条件

1. **环境与 fixture 门禁**：确认账号、配置、59 工具注册表、模型/embedding、Qdrant/Redis、图片、业务库健康，保存账号快照。前置不满足则相关正向例 BLOCKED_ENV。
2. **采集与回归基线**：完善带账号绑定的测试运行器，避免上轮 JShell 输出丢失；每轮完成即保存 JSONL，分配超时并轮询正在运行任务，不在结果未知时重复发送。运行适用现有测试，拆出被环境跳过的清单。
3. **角色/工具分项**：G01–G08 建立 Master、Planner、检索、评分评审、记忆、添加确认的证据；补充精确故障控制和数据库断言。
4. **业务多轮与微信**：G09–G12 及 A–E 脚本，涵盖试穿、图片、提醒、真实发送/入站；所有本例预期写入已受本次用户授权，不逐次重复征求添加许可，但 Agent 本身仍须按对话完成业务确认步骤。
5. **A/B/C 评估与收尾**：冻结配对集、复测关键样本、输出错误分类、数据变更与局限，清理临时任务、恢复本次配置。功能缺陷先保留复现证据，不悄悄改代码后抹去基线失败；修复后另记复测版本。

计划执行产物（执行阶段生成）：

- `target/agent-full-acceptance/<suiteRunId>/environment.json`
- `target/agent-full-acceptance/<suiteRunId>/cases.json` 与 `case-results.jsonl`
- `target/agent-full-acceptance/<suiteRunId>/role-tool-coverage.json`
- `target/agent-full-acceptance/<suiteRunId>/db-diffs.jsonl` 与本次 fixture 对象清单
- `target/agent-full-acceptance/<suiteRunId>/metrics.json`、脱敏 trace 和资产校验摘要
- `docs/development/AGENT_FULL_FLOW_ACCEPTANCE_REPORT.md`（含逐项结果、代表对话、最小复现和修复优先级）

完成条件是所有已实现能力在清单中有可审计结论、全部适用角色/工具/业务主干被覆盖、关键硬约束通过，并清楚报告未完成真实环境验证的部分。计划覆盖不是执行覆盖；离线通过不是实际模型通过；模型回复成功不是数据或微信投递成功。

## 10. 59 个工具的覆盖映射

星号表示上次 51 工具运行配置下没有注册，共 8 项。执行前逐个核对恢复情况。每个工具在映射案例中包含正常断言及缺条件/失败变体。

| 工具 | 对应用例 |
|---|---|
| `get_current_weather` | G01-08、G04-04 |
| `get_current_china_time` | G11-06 |
| `search_conversation_history` | G06-05 |
| `search_conversation_history_precise` | G06-05 |
| `read_conversation_excerpt` | G06-05、G12-06 |
| `remember_user_preference` | G06-01–04、G01-07 |
| `forget_user_preference` | G06-06–07、G06-10 |
| `clear_chat_history` | G06-08–10 |
| `generate_image` | G10-01、G10-09 |
| `get_current_image` | G10-01–02 |
| `list_recent_images` | G10-01–02 |
| `inspect_image` | G10-01、G07-10 |
| `create_image_revision` | G10-02、G10-09 |
| `restore_image_version` | G10-02 |
| `create_scheduled_agent_task` | G11-07–08 |
| `list_wechat_reminders` | G11-07、G11-09 |
| `cancel_wechat_reminder` | G11-09 |
| `search_fashion_products` | G01-04、G03-06 |
| `recommend_cross_source_companion` * | G09-03 |
| `compose_external_outfit_board` | G09-05 |
| `recommend_external_companion_garments` | G09-02 |
| `select_external_companion_garment` | G09-04 |
| `find_external_outfits` * | G02-02、G09-02 |
| `record_fashion_search_feedback` | G09-09 |
| `explain_current_outfit_sources` * | G09-06 |
| `get_outfit_recommendation_status` * | G09-10、G11-01 |
| `recommend_outfits_from_wardrobe` * | G01-05–06、G09-01 |
| `select_recommended_outfit` * | G09-04 |
| `show_current_recommended_wardrobe_items` * | G09-07 |
| `list_person_tryon_templates` | G10-03 |
| `save_person_tryon_template` | G10-03 |
| `select_person_tryon_template` | G10-04 |
| `search_fashion_references` | G03-05 |
| `resolve_fashion_search_scope` | G01-02 |
| `select_current_outfit` | G09-04、G10-06 |
| `show_selected_outfit_board` | G09-05 |
| `check_selected_outfit_tryon_status` | G10-06、G10-10 |
| `virtual_try_on_selected_outfit` | G10-06–10 |
| `search_wardrobe_semantic` * | G03-02、G03-08 |
| `add_wardrobe_item` | G07-01 |
| `get_fashion_profile` | G03-04、G06-02 |
| `search_wardrobe` | G01-03、G03-01 |
| `check_virtual_tryon_status` | G10-05、G10-10 |
| `virtual_try_on_wardrobe_item` | G10-05、G10-07–10 |
| `select_wardrobe_preview_item` | G10-05 |
| `show_current_tryon_template` | G10-04 |
| `show_wardrobe_items` | G09-07、G10-05 |
| `analyze_wardrobe_photo` | G07-02–03、G07-10 |
| `cancel_wardrobe_candidate` | G07-06、G08-09 |
| `confirm_wardrobe_candidate` | G08-01–09 |
| `get_wardrobe_confirmation_result` | G08-05–06、G08-10 |
| `edit_garment_draft` | G07-08 |
| `get_garment_cutout_status` | G07-05、G07-07 |
| `list_garment_draft_versions` | G07-09 |
| `list_wardrobe_photo_candidates` | G07-03、G07-10 |
| `preview_garment_draft_version` | G07-09、G08-07 |
| `retry_garment_cutout` | G07-07 |
| `submit_garment_cutout` | G07-03、G07-05 |
| `update_wardrobe_candidate_labels` | G07-04 |

范围外历史工具若未进入 AgentToolCatalog，不把它们当当前在线主流程；验收 G01-09 必须证明它们不能意外扩展主模型权限。代码库内已有通用媒体/文件等功能通过相应组件回归覆盖其声明支持的能力，但不能凭存在文件就宣称衣橱 Agent 对外开放这些工具。

## 11. 主要代码依据

- [AgentToolCatalog](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/orchestration/AgentToolCatalog.java)
- [ToolRegistry](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/orchestration/ToolRegistry.java)
- [FashionMultiAgentOrchestrator](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/FashionMultiAgentOrchestrator.java)
- [FashionIntentAnalyzer](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/FashionIntentAnalyzer.java)
- [SpringAiChatCompletionsGateway](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/SpringAiChatCompletionsGateway.java)
- [OutfitRecommendationService](D:/YKD-summer/src/main/java/com/example/ykdsummer/fashion/application/OutfitRecommendationService.java)
- [OutfitRecommendationEngine](D:/YKD-summer/src/main/java/com/example/ykdsummer/fashion/application/OutfitRecommendationEngine.java)
- [DeterministicOutfitRecommendationCritic](D:/YKD-summer/src/main/java/com/example/ykdsummer/fashion/application/DeterministicOutfitRecommendationCritic.java)
- [LlmOutfitRecommendationSoftCritic](D:/YKD-summer/src/main/java/com/example/ykdsummer/fashion/application/LlmOutfitRecommendationSoftCritic.java)
- [AgentReplayEvaluator](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/evaluation/AgentReplayEvaluator.java)
- [FashionAgentReplayAdapter](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/service/FashionAgentReplayAdapter.java)
- [MultiAgentAdmissionPolicy](D:/YKD-summer/src/main/java/com/example/ykdsummer/ai/evaluation/MultiAgentAdmissionPolicy.java)
- [ILinkAcceptanceController](D:/YKD-summer/src/main/java/com/example/ykdsummer/bot/controller/ILinkAcceptanceController.java)
- [推荐表 V17](D:/YKD-summer/src/main/resources/db/migration/V17__fashion_outfit_recommendations.sql) 及后续迁移
- [确认回执 V30](D:/YKD-summer/src/main/resources/db/migration/V30__fashion_wardrobe_confirmation_operations.sql) 至 [任务恢复 V37](D:/YKD-summer/src/main/resources/db/migration/V37__agent_run_versioned_recovery_state.sql)

## 12. 全量逻辑用例执行回填（2026-09-19）

- 120/120 个逻辑用例已通过 `scripts/agent-live-full.tsv` 实际触发；120/120 返回 HTTP 200，非 200 为 0。
- 另行执行 47 条多轮补充、4 条推荐专项和 1 条恢复专项。它们用于展开计划中用箭头表示的多轮链路，不能与主矩阵重复计数。
- 主矩阵中有 67 条抽象/不可直接执行的提示落入澄清，有 13 条被当前图片、草稿、任务或发送资产缺失阻塞；这些均不计为业务通过。
- 已观察到的正向路径包括天气、北京时间、档案读取、公共参考、衣橱检索、个人穿搭、明确长期偏好保存、临时偏好不保存、遗忘和修复后的手工添加。
- 已确认的真实缺口包括：天气后续穿搭多轮返回原始天气对象；记忆保存后的追问丢失持久回执；历史/精确/摘录恢复落入相同兜底；模板/当前图片/试穿和定时规划入口多数无法到达；一个多轮用例触发 `AgentRoundLimit`；可读衣物图片种子因参考资产不可用未建立。
- 本次执行报告：`target/agent-full-acceptance/20260919-full120/summary.md` 与 `summary.json`；原始证据为同目录的 `case-results.jsonl`、`multiturn.jsonl`、`recommendation-full.jsonl`、`recovery.jsonl`。
- 因此本轮的准确结论是“全量执行完成，业务验收未全部通过”，下一阶段应按上述缺口补真实夹具、修路由/多轮状态，再重跑受影响分组。
