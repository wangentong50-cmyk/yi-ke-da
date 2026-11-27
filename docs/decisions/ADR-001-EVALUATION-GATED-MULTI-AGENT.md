# ADR-001：多 Agent 必须通过评测准入，当前保持单 Agent

- 状态：已接受
- 日期：2026-08-13
- 决策：不把 `origin/dev` 的 Stylist/Critic/Trend/Coordinator 直接移植到当前运行链；保留单 Agent + 混合路由 + 受控工具循环。

## 1. 背景

远程 dev 的多 Agent 不是空目录。复杂请求大致执行：

```mermaid
flowchart LR
    Q["Query Analyzer"] --> S["Stylist"]
    S --> C["Critic"]
    S --> T["Trend"]
    C --> G["Coordinator"]
    T --> G
```

Critic 与 Trend 并行，Coordinator 失败可回退 Stylist 首选。这个结构适合展示角色分工，但一次复杂请求会增加多次模型调用、token、延迟和故障点。dev 还需要在 Coordinator 输出的 `referenceOutfitId` 不存在时回退 Stylist/RAG ID，说明多一个模型角色也会多一个事实身份漂移位置。

当前线解决过的主要真实故障是来源边界、图片证据、引用媒体缺失、消息批处理、旧 generation、候选状态和迟到异步结果；它们依靠确定性状态、持久 ID、幂等和工具门禁修复，并不是“再加一个 Agent”能自动解决。

## 2. 为什么当前不移植

Phase 18 的离线 Agent Eval 在 14 个 policy 场景上达到 route/tool/task 100%、证据违规 0，但它只评测路由策略，不评测回答审美。当前没有在同一批端到端样本上得到 single 与 multi 的配对结果，也没有真实 token/模型调用次数和端到端 P95 数据。

因此现在启用多 Agent只能证明“代码里有多个 Agent 类”，不能证明用户得到更好的搭配。把它接入正式聊天还会让已稳定的工具、generation 和证据链承担新风险。

决策是：**没有同口径候选评测，就不启用，也不保留没有流量的 feature flag 死代码。**

## 3. 可执行准入标准

`MultiAgentAdmissionPolicy` 固化了未来 A/B 的最低条件。single 与 multi 必须使用同一端到端数据集和运行环境：

| 条件 | 门槛 |
| --- | ---: |
| 每组有效配对样本 | 至少 30 |
| task success 绝对提升 | 至少 3 个百分点 |
| evidence violation | 必须为 0，且不得劣于 single |
| P95 latency | 不超过 single 的 2 倍 |
| 平均模型调用数 | 不超过 single 的 2.5 倍 |

`QUALITY_GAIN_TOO_SMALL`、`EVIDENCE_VIOLATION`、`LATENCY_BUDGET_EXCEEDED` 等 reason code 可直接进入评测报告或发布审批，而不是由开发者口头解释。

## 4. 未来候选必须满足的架构合同

如果收集到足够失败样本，再实现最小 `Stylist -> Critic` reviewer，而不是一次搬入五步大管道：

1. 只处理开放式、多约束且高价值的搭配建议；保存、确认、取消、版本选择等确定性命令永远不进多 Agent。
2. 子 Agent 不能直接调用数据库写工具；事实只来自同一个 TurnContext 的 Evidence Ledger。
3. Coordinator 输出只能引用 Ledger 已存在且属于当前 `app_user_id` 的 wardrobe item/outfit/asset ID；代码 validator 校验，不让另一个 LLM“判断是否合法”。
4. 使用独立 deadline；超时或任一 reviewer 失败立即回退当前单 Agent，旧 generation 的结果仍禁止发送。
5. feature flag 默认关闭，先 shadow 记录匿名指标，不向用户发送候选结果。
6. 通过 `MultiAgentAdmissionPolicy` 后才允许小流量开启；任一证据违规自动回退并关闭候选路径。

## 5. 面试时怎么表达

不建议说“我没做多 Agent”。更准确的说法是：

> 我审计过一个真实 Stylist/Critic/Trend/Coordinator 实现，但没有为了名词直接合并。项目先建立 golden conversations、证据门禁和成本/延迟指标；只有同口径 A/B 至少提升 3 个百分点、证据违规为 0 且延迟与调用预算可接受，候选才允许上线。当前没有可比端到端证据，所以保持单 Agent。这避免把架构复杂度当成业务收益。

这体现的是架构取舍、实验设计、稳定性和成本意识，比单纯列出四个 Agent 名字更适合 Java 后端与 Agent 应用岗位。
