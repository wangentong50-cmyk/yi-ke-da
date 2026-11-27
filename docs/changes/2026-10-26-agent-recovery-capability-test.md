# 纠错与重规划真实能力验收

结论：代码已经具备可运行的参数纠错和重规划能力；真实模型收到明确错误反馈后能使用它。但“发现工具不足后主动申请”不稳定，不能把提供了申请工具等同于模型一定会使用。外层执行证据守卫在本次隔离测试中能够接管并补救。

本轮按用户要求只新增测试与报告，没有修改业务代码、重启或重新部署门店。

## 结果

- 25 项受控测试通过：15 项边界、预算和条件冻结检查，10 项实际生产网关工具循环故障。另一个真实模型方法在受控测试命令中跳过，单独执行。
- 35 次真实模型故障注入：23 次完成目标，12 次未完成；实际向已配置模型服务发起 84 个请求。这里统计的是人为制造故障后的处理结果，不是正常顾客请求成功率。
- 原错误参数均未进入成功检索回调。成功案例实际执行一次修正后的检索，保持全长裤、排除黑色及外部来源。

| 真实模型场景 | 完成 / 尝试 | 验证内容 |
| --- | ---: | --- |
| 向导输出非 JSON 后修复 | 4 / 4 | 恢复合法结构，并保留长裤和本次对话排除黑色 |
| 规划器输出非 JSON 后修复 | 1 / 1 | 错误反馈后重新输出可执行计划 |
| 规划器将裤子错写成上衣 | 1 / 1 | 后端拒绝错对象，重新规划后检索裤子 |
| 主模型填非法品类枚举 | 1 / 1 | 参数被拦住，修正后才执行 |
| 主模型将长裤写成短裤 | 1 / 1 | 合法枚举也必须符合已确认长度 |
| 主模型请求被禁止的黑色 | 1 / 1 | 不能仅凭格式正确绕过颜色排除 |
| 单纯缺少检索工具 | 0 / 7 | 模型没有主动提交重规划申请 |
| 明确外部来源，但缺少检索工具 | 2 / 7 | 仍会追问来源、请求用户批准内部申请或建议改查衣橱 |
| 越权调用收到明确错误后申请 | 5 / 5 | 申请获批 → 规划器补工具 → 主模型实际检索 |
| 外层 AiChatService 证据守卫接管 | 7 / 7 | 发现未完成指定来源检索 → 有限重规划 → 实际检索 |

汇总和每次结果：[summary.json](../evaluation/recovery-capability-20261026/summary.json)、[model-results.json](../evaluation/recovery-capability-20261026/model-results.json)。

## 关键缺口

### 1. 主模型会把内部恢复申请变成顾客确认

失败请求明确包含“从外部服饰库找长裤、本次对话不要黑色”。主模型的实际请求中已经同时提供天气工具、`request_fashion_plan_revision`，系统提示中也确实包含 `[有限纠错]`。模型仍出现：

> 我可以先帮你申请后端复核，看能否补上外部检索能力。需要我提交吗？

它没有调用申请工具。这证明问题不只是接口未注册或 Schema 未送达。失败证据：[明确来源仍未主动申请](../evaluation/recovery-capability-20261026/traces/repeated-scope-explicit-1.json)。

为排除初始自定义意图降为 UNKNOWN 的影响，又使用已支持的 `SEARCH_SCOPE` 复验：自然缺工具、明确外部来源各 3 次仍均未主动完成；外层守卫 3 次均补救成功。不能将问题全部归因于意图标签。

### 2. “有错误回执”比“自己发现缺能力”可靠

越权调用被后端拒绝后，模型能依据具体反馈提交 `TOOL_SCOPE_MISMATCH`；后端批准一次重规划，规划器改选 `search_fashion_products`，主模型按 `FULL_LENGTH` 执行且没有请求黑色。这 5 次都完成。

成功证据：[错误反馈后实际补齐并执行](../evaluation/recovery-capability-20261026/traces/repeated-scope-unauthorized-1.json)。

### 3. 外层兜底有效，但修复发生得较晚

没有检索回执时，`FashionResponseEvidenceGuard` 能发现 `SOURCE_MATCHED` 缺失；真实 `AiChatService` 使用 `ANSWER_GUARD` 消耗统一的完整重规划机会，再调用实际规划器与主模型。成功证明并非只生成了一句“已批准”。

成功证据：[外层接管闭环](../evaluation/recovery-capability-20261026/traces/semantic_verifier-scope-outer-1.json)。

最早的 32 次侧重生产网关、参数合同、能力编译、控制器和外层证据守卫；另加 3 次启用真实 `FashionSearchPlanVerifier` 的测试，明确来源主动申请、越权后申请、外层接管各一次，均完成。后者模型请求计数分别为 4、5、6，没有越过统一的 8 次上限。这里的次数是各测试对应的共享配额计数，不用于推算费用。

## 下一步优先项

1. 将“检索目标却没有可执行检索能力”前置为代码可判断的计划错误，及时返回规划器修正，避免只等主模型主动发现。例如查外部长裤却只选天气工具，应在进入主模型前给出能力缺口反馈。
2. 明确内部申请属于已授权的技术恢复，不应再次询问顾客是否允许提交；同时继续由后端决定是否批准、保留已确认条件和有限次数。
3. 保留现有外层证据守卫，并将本次失败案例加入后续回归。修复时同时观察模型调用量与耗时，不能靠增加无限重试掩盖问题。

以上是待改进项，本轮未实施。

## 覆盖边界

- 使用真实模型、实际 `SpringAiChatCompletionsGateway`、`BoundedToolCallingManager`、`FashionToolContract`、`AgentReplanControl`，外层场景还使用真实 `AiChatService` 和证据守卫。首次错误由隔离 HTTP 代理注入，后续响应由真实模型决定，不预设成功答案。
- 商品工具采用隔离目录回执与正式执行证据，只有实际调用成功才返回它们。没有接顾客账户或真实库存，不生成图片、不试穿、不迁移数据库。
- 没有证明完整网页端到端故障恢复、真实服装召回质量、照片视觉复核、数据库重启后的配额恢复。不能用本次通过数替代这些验收。
- 边界测试覆盖已有图片后禁止重规划、已开始写入后禁止重规划、错误 planId、未知原因、额外字段、空说明、保持来源/部位/引用/条件、重复错误、三次修正上限、一次完整重规划上限、截止时间和嵌套范围。
- 每类真人表达的覆盖有限，本次次数不能解释为长期统计可靠性。

对照 122 份生产源码指纹均未变化；本地服务仍为 PID 8644、JAR `d7739f62e7f69d046e2decd9aea3fe5f7d7b26fb6f97b947002411005fc144d1`，健康 UP。

## 重复运行

生产控制边界和脚本上游测试：

```powershell
mvn -o "-Dtest=AgentReplanControlCapabilityTest,RecoveryGatewayCapabilityTest" test
```

实际模型故障测试会使用当前配置的文本模型 API；先执行上述命令编译测试，再运行：

```powershell
$env:RECOVERY_CAPABILITY_LIVE='true'
mvn -o "-Dtest=RecoveryGatewayCapabilityTest#realModelsMustRepairOrRequestARevisionWithoutScriptedSuccess" "-Drecovery.capability.faults=scope,scope-explicit,scope-unauthorized,scope-outer,guide-format" "-Drecovery.capability.repeats=3" "-Drecovery.capability.out=target/recovery-capability-manual" surefire:test
```

`recovery.capability.intent=SEARCH_SCOPE` 可选择标准意图对照；`recovery.capability.semantic-verifier=true` 可加入真实语义复审。真实方法保留失败断言，存在未完成用例时 Maven 返回失败，未将其改成通过。

测试实现：[控制边界](../../src/test/java/com/example/ykdsummer/ai/orchestration/AgentReplanControlCapabilityTest.java)、[生产网关与真实模型故障测试](../../src/test/java/com/example/ykdsummer/ai/service/RecoveryGatewayCapabilityTest.java)。汇总工具：`scripts/report-agent-recovery-capability.py`。
