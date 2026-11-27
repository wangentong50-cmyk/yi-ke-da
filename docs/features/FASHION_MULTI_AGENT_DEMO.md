# 受控多 Agent 穿搭演示

这是当前项目的学习版多 Agent 路径，不改变默认的单 Agent 兼容路径。打开
`AI_MULTI_AGENT_ENABLED=true` 后，仅对已经完成意图确认的 `RECOMMEND_OUTFIT` 复杂请求启用委派。

## 主链路

```text
用户需求
  -> 现有规则/意图分析与澄清
  -> Planner（无工具，只选择角色）
  -> Wardrobe Retriever ─┐
                         ├─ 并行只读检索
     Reference Retriever ┘
  -> Stylist（基于检索事实生成候选）
  -> Critic（只读评审，最多一次修复由业务服务负责）
  -> 主模型汇总
  -> 现有推荐/试衣/入柜工具
```

子 Agent 使用独立消息输入、`AgentTaskContract`、单独角色提示词和局部预算。检索 Agent 只能收到
`READ_ONLY` callbacks；写工具不会因为模型返回了工具名而被下放。模型输出只作为 advisory context，
衣物归属、版本、证据、用户确认、业务键、幂等和回执仍由后端业务服务决定。

当 `app.fashion.outfit-recommendation.llm-soft-critic-enabled=true` 时，权威软评审由
`OutfitRecommendationService` 执行，编排器跳过子 Critic，防止同一次推荐重复做语义评审。默认关闭时，
子 Critic 用于演示父子协作和降级轨迹；硬 Critic 始终保留。

## 本地验证

```powershell
cd D:\YKD-summer
mvn -q '-Dtest=FashionMultiAgentOrchestratorTest,BoundedAgentTaskExecutorTest,AgentTaskContractTest,AgentExecutionBudgetTest,BoundedToolCallingManagerTest,OutfitRecommendationServiceTest' test
mvn -q -DskipTests compile
git diff --check
```

上述测试使用脚本化 `ChatModel`，属于 Mock 流程验证，不代表真实模型的语义命中率。结构化计划与后端授权的离线契约测试可单独运行：

```powershell
mvn -q '-Dtest=LlmToolRoutePlannerTest,AgentCapabilityCompilerTest,SpringAiChatCompletionsGatewayContractTest,AgentAcceptance120FixtureTest' test
```

需要接真实模型时，在已有 API 配置可用的前提下打开开关：

```powershell
$env:AI_MULTI_AGENT_ENABLED="true"
```

真实模型调用会增加延迟和 token 成本；父请求共享预算、有界线程池、子任务深度和主工具轮数仍然生效。

## 面试一句话

“我做的不是把所有工具复制给多个模型，而是让主 Agent 按需委派只读检索和搭配角色。每个子任务有独立上下文、角色权限、父子任务 ID 和局部预算；结果回到主 Agent 后，最终写操作仍经过后端的来源、版本、确认、幂等和回执门禁，推荐还保留硬校验并最多一次定向修复。”

## 明确边界

- 当前是单实例学习演示；跨实例数据库 generation/CAS、分布式任务恢复和线上压测未纳入本轮。
- `Future` 超时只代表本地不再等待，不等于供应商 HTTP 请求一定已经停止。
- 没有真实模型调用时不报告语义准确率、真实延迟或精确费用。
