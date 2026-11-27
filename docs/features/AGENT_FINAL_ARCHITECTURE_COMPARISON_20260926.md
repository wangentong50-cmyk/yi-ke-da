# Agent 最终架构对比与落地方案

日期：2026-09-26

## 结论先行

本项目最终以以下架构为准：

```text
微信消息
  ↓
消息接收层
  ↓
图片缓存层（assetId / version / userId / 1 小时 TTL）
  ↓
视觉分析任务（隐藏图片事实）
  ↓
上下文恢复层（对话、图片 ID、描述、候选会话、当前状态）
  ↓
LLM 语义规划器（结构化 RoutePlan）
  ↓
后端能力编译器（按状态、证据、权限开放工具）
  ↓
主 Agent / 受限子 Agent
  ↓
工具执行器（TTL、版本、用户、风险、状态机、幂等）
  ↓
证据与结果校验
  ↓
一次 Repair Planner
  ↓
自然语言或图片回复
```

关键边界是：

- LLM 负责理解用户意图、引用哪张图片、选择哪个能力包、安排下一步。
- 后端不再用关键词判断最终意图，也不接受模型自行声明的权限。
- 后端只负责验证身份、证据、图片版本、TTL、候选绑定、工作流状态、风险和幂等。
- 图片字节不长期塞进上下文；上下文只携带短期引用和隐藏的结构化视觉事实。

## 当前主链：LLM 规划，后端授权

当前真实主链已经切换为结构化 RoutePlan：

```text
微信消息与恢复的业务上下文
  ↓
AgentCapabilityCompiler.candidates（按已知状态缩小候选能力）
  ↓
LlmToolRoutePlanner（LLM 生成意图、动作、来源、引用、步骤和工具计划）
  ↓
AgentRoutePlanValidator（验证引用归属、版本和可用性）
  ↓
AgentCapabilityCompiler.compile（根据证据、状态和风险重新授权）
  ↓
SpringAiChatCompletionsGateway（仅暴露授权工具）
  ↓
BoundedToolCallingManager（执行预算和工具调用边界）
  ↓
证据校验、受限修复或澄清，再生成回复
```

旧的 `FashionToolRouteSelector`、关键词召回器、来源澄清工具及其关键词黄金会话评测已从生产代码和在线评测中移除。RoutePlan 生成失败时最多在请求预算内再规划一次；仍失败就关闭工具并返回可继续对话的提示，不回退到关键词路由。后端能力目录和编译器仍是授权事实源：模型提出计划，但不能给自己授予权限。

这不是让 LLM 直接访问业务数据或执行代码。后端仍按用户身份、真实证据、资产版本与 TTL、工作流状态、风险和幂等规则核验每一步。

## 最近一年公开方案的启示

### OpenAI Agents SDK

官方文档明确把应用自己的工具实现、状态存储和审批决策留在服务端，SDK负责
Agent 循环、工具调用和 handoff。工具 guardrail 可以在调用前后检查，并能在高风险
操作前暂停等待审批。

适合本项目的借鉴：

- `RoutePlan` 是模型建议，不是权限令牌。
- 拼接、试穿、入衣橱等副作用工具必须有后端证据检查。
- 工具失败后应把结构化错误返回给模型修复，但修复次数必须受限。

### LangGraph

官方文档把 checkpointer、跨线程 store 和 interrupt 作为持久化工作流的基础。
interrupt 发生时保存状态并暂停，之后从同一状态恢复。

适合本项目的借鉴：

- “图片正在识别”“等待用户选择候选”“等待拼接结果”都应是显式状态。
- 新消息不应抹掉旧任务；它只应读取同一用户的可恢复状态。
- 过期图片和过期候选必须让状态进入不可继续，而不是猜测替代对象。

### Microsoft Agent Framework / AutoGen

官方工作流文档把 handoff、工作流事件和人工审批作为显式机制。

适合本项目的借鉴：

- 高风险图像生成或真人试穿可以进入审批/确认节点。
- 子 Agent 只拿到委派任务需要的引用和能力，不继承全部工具。

### ByteDance DeerFlow

官方开源文档把系统描述为 long-horizon Agent harness，包含工具、技能、记忆、
子 Agent、沙箱和上下文工程。其工具可以延迟发现，子 Agent 可以有独立上下文，
中间件负责摘要、工具过滤、工具结果处理和预算控制。

适合本项目的借鉴：

- 不让主模型一次看到 66 个底层工具。
- 先开放能力包，再按状态延迟加载工具。
- 视觉识别子 Agent 只接收 `assetId + version`，返回结构化事实，不获得衣橱写入或生图权限。

### Coze Studio 与 AgentScope

Coze Studio 的官方开源项目把 Agent、RAG、插件、工作流和资源管理分开组织；
AgentScope 官方定位覆盖工具、记忆、工作流、评测和 JVM 方向的 Agent 开发。

适合本项目的借鉴：

- 把工具资源、工作流状态、模型规划和评测拆开。
- Java/Spring 项目不需要整体迁移 Python 框架，可以吸收能力包、工作流和评测的设计。

## 推荐的能力包

不要让模型直接在 66 个工具里自由选择，先让它面对以下稳定能力：

```text
VISUAL_REFERENCE          识图、读取临时图片事实
TEMPORARY_GARMENT_SEARCH  临时衣物候选召回
WARDROBE_SEARCH           个人衣橱检索
CROSS_SOURCE_OUTFIT       临时/衣橱/外部跨来源搭配
OUTFIT_BOARD              真实候选拼接板
TRY_ON                    真人试穿或成品图
IMAGE_TASK_STATUS         查询异步任务、失败和重试
```

后端根据状态编译本轮工具集合。例如：

- 图片刚上传：只开放视觉事实读取和识图。
- 识别完成但没有目标：开放澄清或候选检索，不自动拼接。
- 已有临时衣物锚点和外部候选：开放临时拼接板，不开放旧个人衣橱拼接。
- 已明确授权真人试穿：才开放试穿工具。

## 推荐的结构化计划

```json
{
  "intent": "TEMPORARY_GARMENT_SEARCH",
  "action": "SEARCH_AND_SHOW_CANDIDATES",
  "references": [
    {"type": "TEMPORARY_IMAGE", "assetId": "asset_xxx", "version": 2},
    {"type": "TEMPORARY_GARMENT", "id": "garment_xxx"}
  ],
  "source": "TEMPORARY_IMAGE",
  "targetSlot": "BOTTOM",
  "constraints": {
    "category": "裤子",
    "hard": [],
    "soft": []
  },
  "steps": [
    {"id": "read_reference", "operation": "READ_REFERENCE"},
    {"id": "search", "operation": "SEARCH_CANDIDATES", "dependsOn": ["read_reference"]},
    {"id": "show", "operation": "SHOW_CANDIDATES", "dependsOn": ["search"]}
  ],
  "generateImage": false,
  "clarification": null
}
```

后端必须重新确认：

- 当前用户是否拥有引用；
- 图片是否仍在 1 小时 TTL 内；
- 版本是否匹配；
- 候选是否来自当前会话；
- 当前状态是否允许这一步；
- 该工具是否有副作用；
- 本次操作是否已经执行过。

## 分阶段实施

### A：能力包和 RoutePlan（主链已落地，仍可扩展）

`LlmToolRoutePlanner` 已输出结构化意图、动作、来源、目标、引用、能力包、步骤、
生图意图和澄清结果；`AgentToolCatalog` 与 `AgentCapabilityCompiler` 作为能力编译
和执行策略的事实来源。能力包覆盖与步骤依赖仍可继续细化。

### B：去除关键词语义授权（已完成）

`FashionToolRouteSelector`、`LlmToolCandidateRetriever` 和来源澄清工具已删除；旧关键词
黄金会话评测已由 RoutePlan 契约和结构化业务场景 fixture 替代。在线授权不再使用关键词。

### C：统一失败和修复

统一失败码：

```text
UNAUTHORIZED_TOOL
MISSING_EVIDENCE
EXPIRED_ASSET
STALE_VERSION
INVALID_CANDIDATE
WRONG_WORKFLOW_STATE
PROVIDER_TIMEOUT
PROVIDER_REJECTED
DELIVERY_FAILED
```

每次工具失败先由后端分类，再允许一次修复规划。修复失败后必须澄清或报告真实失败，
不能无限重试、不能用旧状态替代新状态。

### D：异步任务可靠性

识图和生图统一使用业务 `operationId`、幂等键、截止时间、状态事件和结果资产引用。
供应商超时、业务任务失败和微信送达失败分别记录。启动恢复只能收口运行账本，不能
凭账本重放业务写入。

### E：回放和微信验收

至少覆盖：

- 单图自动识别；
- 图片后追加文字；
- 多图和相似衣物澄清；
- 临时图片召回外部候选；
- 候选序号选择；
- 临时图 + 外部候选拼接；
- 过期图片；
- 供应商超时；
- 进程重启后继续查询。

必须分别报告：

1. 模型/工具调用成功；
2. 业务任务成功；
3. 微信消息或图片实际送达。

## 当前结论

服装 Agent 的实时请求已由 LLM RoutePlan 负责理解与规划，后端能力编译器按真实状态收缩并授权工具；旧关键词主路由和在线评测资产已清理。自动化测试覆盖 RoutePlan 合同、能力授权、失败重试与关闭工具、代表性业务计划及微信持久发件箱。

仍未达到首批生产发布条件：业务副作用与 outbox 尚未通过 operation 检查点原子绑定，后台识图任务不能从原 inbox 自动续跑，持久 Worker 尚未恢复两秒文本合并，contextToken 发送前有效期校验、outbox 资产清理/积压告警和真实微信/OSS 联调仍待完成。详细发布门槛见 [服装 Agent／微信机器人首批生产级修复计划](FASHION_AGENT_PRODUCTION_REPAIR_PLAN_20260926.md)。自动化验证不等于微信端到端验收。
