# Agent 本地自动验收规则

这份规则用于单人本地开发阶段。默认只使用脚本化模型、Mock/H2 和本地 Maven 依赖，不连接微信、真实模型、Qdrant、OSS 或个人业务数据库。

## 一条命令

在 PowerShell 中执行：

```powershell
cd D:\YKD-summer
powershell -ExecutionPolicy Bypass -File .\scripts\run-agent-local-verification.ps1
```

脚本会依次执行：

1. 六类核心 Agent 测试，共 39 项；
2. 全量 Maven 测试；
3. `git diff --check`；
4. 输出 `target/agent-verification-*.json` 和阶段日志。

依赖未缓存时，可以允许 Maven 下载依赖：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\run-agent-local-verification.ps1 -AllowDependencyDownload
```

只做快速核心回归：

```powershell
powershell -ExecutionPolicy Bypass -File .\scripts\run-agent-local-verification.ps1 -SkipFull
```

## 自动通过标准

| 领域 | 必须满足的规则 | 主要测试 |
|---|---|---|
| 多 Agent | Planner 只能选择白名单角色；检索角色只能读；结果带任务/证据边界；子任务和父任务预算都不能超限 | `FashionMultiAgentOrchestratorTest`、`BoundedToolCallingManagerTest` |
| 预算 | 根调用已预留时仍能按路由保留核心 Retriever + Stylist；扩容有上限；续调同时扣减父子预算 | `AgentExecutionBudgetTest`、`BoundedToolCallingManagerTest` |
| 记忆 | 近期消息、摘要和长期记忆按用户作用域加载；版本失效后旧子任务结果不得交给根模型；交接前必须再次校验 | `AiChatConversationMemoryTest`、主流程测试 |
| 推荐 | 候选必须属于当前用户或通过公共候选版本校验；推荐不能只依赖模型口头结果；硬规则失败不得继续写入 | `FashionAgentMainFlowIntegrationTest`、推荐服务测试 |
| 加入衣橱 | 候选、用户和版本必须匹配；同一 `operation_id` 只能产生一次业务写入；重复请求返回原成功回执 | `WardrobeConfirmationRecoveryChatTest` |
| 超时恢复 | 响应丢失后先查 durable receipt；查到成功回执时不得再次写入；查不到时不得盲目重放写操作 | `WardrobeConfirmationRecoveryChatTest`、主流程测试 |
| 工程质量 | 核心套件 39/39 通过；全量测试无失败/错误；跳过数不超过当前环境基线 98；`git diff --check` 通过 | 验证脚本 |

## 结果解释

- `focused_suite=true`：核心业务规则通过。
- `full_suite=true`：当前本地全量回归通过。跳过项通常来自 Docker 或显式环境变量控制的外部测试，不等于失败。
- `diff_check=true`：没有空白错误。
- 任一门禁为 `false`，脚本退出码为 1；此时把对应阶段日志和 JSON 摘要发给我即可。

## 当前规则的边界

这些规则证明本地代码契约和故障行为，不证明真实模型的审美/语义准确率、线上 P95、并发吞吐或微信网络稳定性。真实模型和 iLink 测试应在本地自动验收通过后单独进行，并使用专门测试用户和可清理的数据。
