# Agent 路由评测

当前主链由 LLM 生成结构化 RoutePlan，后端按状态、证据、用户范围和风险编译工具集合。旧关键词选择器及其黄金会话路由评测已删除。

## 离线契约测试

| 测试 | 验证内容 |
| --- | --- |
| `LlmToolRoutePlannerTest` | RoutePlan JSON 解析、引用与步骤约束、无效工具拒绝 |
| `AgentCapabilityCompilerTest` | 状态、证据和风险边界；计划不能自行授予工具权限 |
| `SpringAiChatCompletionsGatewayContractTest` | 主链工具授权、澄清、最多一次规划重试和持续失败时关闭工具 |
| `AgentAcceptance120FixtureTest` | 显式结构化计划的离线业务场景回放 |

使用 `mvn test` 运行离线测试；已有 Maven 缓存且网络不可用时，可用本机 Maven settings 离线运行：

```powershell
mvn -s <本机 settings.xml 路径> -o test
```

离线测试验证代码契约，不衡量真实 LLM 对用户话术的判断准确率。上线前还需用匿名化微信会话覆盖信息不足时追问、图后文字、候选选择、跨来源、图片生成和服务暂时不可用等场景；分别记录 RoutePlan、后端授权、工具结果和微信送达。不要把模型输出或工具调用成功等同于用户已收到结果。
