# 规划器 JSON 输出增强（2026-10-10）

## 已落地的变化

规划器从 “提示词要求 JSON，再尽量提取” 改为 “接口 JSON Mode + 完整响应检查 + 原业务校验”。默认请求携带 `response_format: {"type":"json_object"}`，只作用于 `LlmToolRoutePlanner` 的路由、导购、照片要求、专家、恢复与记忆确认，不给规划模型增加工具权限。

后端只接收一个完整 JSON 对象，拒绝前置说明、Markdown、尾随文字 / 第二个 JSON、重复字段、非法语法及超限输入。解析器使用独立 Jackson 副本，限制 65,536 字符及 48 层嵌套，不改变应用的共享 ObjectMapper。不自动补括号、猜字段或修复截断的内容。

即使返回内容已经能解析，也先检查 `finishReason`、拒绝标记及意外工具调用。`length` 不能当作成功，拒绝不能当作普通格式错误。未知非空结束原因也拒绝；未提供结束原因的兼容接口仍执行严格完整 JSON 解析，不能因此宣称验证过供应商完成状态。

## 任务合同与严格 Schema 试点



| 任务                  | 默认 API 格式    | 本地校验                                  | 可配置严格 API Schema |
| ------------------- | ------------ | ------------------------------------- | ---------------- |
| ROUTE               | JSON\_OBJECT | 完整 JSON、精确工具授权；可选建议字段保留原容错策略          | 是                |
| GUIDE\_ACTION       | JSON\_OBJECT | 原导购动作、查询、否定证据等业务合同                    | 本轮未开放            |
| PHOTO\_REQUIREMENTS | JSON\_OBJECT | 原照片要求与查询合同                            | 本轮未开放            |
| RECOVERY            | JSON\_OBJECT | action/confidence 的封闭字段合同，再校验置信度与任务状态 | 是                |
| MEMORY\_VERIFY      | JSON\_OBJECT | 六个字段的封闭合同，再验证本轮授权、精确属性、极性、品类和置信度      | 是                |
| EXPERT\_PROPOSAL    | JSON\_OBJECT | 封闭合同，再验证真实候选、版本和排序                    | 是                |
| EXPERT\_REVIEW      | JSON\_OBJECT | 封闭合同，再验证提案哈希、判决和问题列表                  | 是；首个试点           |

Schema 名含版本，例如 `expert_review_v1`。所有封闭对象明确 `required` 和 `additionalProperties=false`。本地校验器仅支持代码内这些合同使用的 type/properties/items/enum 词汇，不是接受任意外部 Schema 的通用实现。

导购 query 中存在按需出现的多维属性映射，本轮继续使用现有业务合同，避免为了 “所有字段必填” 制造空属性或改变筛选含义。下一步若要迁移严格 Schema，先统一 “无条件” 表达和消费端规则，再对冻结语义样本做对照。

## 如何启用与回退

默认值已写入公共配置及本地模板，重新构建 / 启动后生效：



```
app.ai.structured-output.mode=JSON_OBJECT
app.ai.structured-output.strict-contracts=EXPERT_REVIEW
```

支持环境变量 `AI_STRUCTURED_OUTPUT_MODE` 与 `AI_STRUCTURED_OUTPUT_STRICT_CONTRACTS`。本地配置或部署环境的显式值可以覆盖默认值。

确认实际供应商、模型及网关支持 `response_format.json_schema` 后，可试点：



```
app.ai.structured-output.mode=JSON_SCHEMA
app.ai.structured-output.strict-contracts=EXPERT_REVIEW
```

仅名单里的合同发送严格 Schema，其余明确发送 JSON\_OBJECT。这是预先配置的任务分流，不是 API 报错后的静默降级。名单可扩展为 `EXPERT_REVIEW,EXPERT_PROPOSAL,MEMORY_VERIFY,RECOVERY,ROUTE`。不支持的合同或模式会报配置错误。

接口仅支持纯文本时可设置 `OFF`，关闭规划请求的 response\_format 参数，但后端仍严格解析完整 JSON；不会恢复旧的前后文字提取行为。OpenAI 兼容接口不代表支持严格 JSON\_SCHEMA，DeepSeek JSON Mode 也不能直接等同于此能力。

## 失败、预算和观测

失败原因区分 EMPTY\_RESPONSE、REFUSAL、TRUNCATED、CONTENT\_FILTER、UNEXPECTED\_FINISH、UNEXPECTED\_TOOL\_CALL、TOO\_LARGE、INVALID\_JSON、SCHEMA\_VIOLATION、TIMEOUT、INTERRUPTED、BUDGET\_EXHAUSTED、CAPACITY\_EXHAUSTED、PROVIDER\_ERROR。供应商不支持格式参数的失败当前归入 PROVIDER\_ERROR，不能据此单独断定为能力不支持。

每个输出结果记录 `agent.json.outputs` Micrometer 计数，标签为 contract/version/mode/outcome；日志不包含用户原文、完整模型输出、密钥或供应商错误正文。`NONE` 表示通过此层格式 / 结构校验，业务层仍可能拒绝。当前 Actuator 只暴露 health/info，本轮没有扩大端点权限；有监控导出器时可接入计数。

本次未增加解析层重试。导购原有的有限语义复核 / 修复、专家四次调用上限与共享预算仍保留；等待时间受规划超时及父请求剩余期限共同限制。SDK 的 `spring.ai.retry.max-attempts` 默认仍为 2：逻辑调用数不是 HTTP 请求数，粗略上界为逻辑调用上限乘以 SDK 最大尝试数。若希望应用统一重试，可在部署配置设为 1 并实测网络失败恢复，不能仅改逻辑预算后宣称已限制所有 HTTP 尝试。已启用的成本传输拦截器继续逐个记录 HTTP 尝试。

## 验证与边界

使用 Java 21、Maven 离线依赖和独立构建目录 `target/json-output-build-20261010`。新增坏格式、重复字段、尾随数据、截断、拒绝、工具越界、Schema 不匹配、共享预算和请求参数测试。通过本地 HTTP 模拟供应商验证 Spring AI 实际发送 JSON\_OBJECT / 严格 JSON\_SCHEMA，并验证 refusal 元数据能被拦截。

最终 14 个相关测试类共 211 项，0 失败、0 异常、0 跳过；覆盖格式处理、接口参数、导购 / 专家 / 记忆 / 恢复、授权、共享预算、成本记录与模块架构。首轮 175 项通过后又补充严格解析隔离及工具调用测试；最终结果以 211 项为准，不能将两轮测试相加当作不同测试数量。

已生成独立新版 JAR：`target/json-output-build-20261010/ykd-summer-0.0.1-SNAPSHOT.jar`。现有启动脚本的默认路径是旧构建目录，需显式选择新 JAR 或重新构建默认目录。可从项目根目录使用现有预览脚本启动到独立端口，避免替换正在运行的门店服务：



```
.\scripts\start-storefront-preview.ps1 -Port 8094 -JarPath .\target\json-output-build-20261010\ykd-summer-0.0.1-SNAPSHOT.jar
```

启动仍依赖现有本地配置和业务基础设施；端口已占用时脚本会拒绝。本轮只完成代码、离线测试和打包，未执行这个启动命令，未调用付费模型、改变现有运行进程或实测供应商。模拟接口通过不代表真实供应商验收或 100% 输出正确率。

## 面试中可以如何表达

“项目默认用 API JSON Mode 减少语法错误，后端严格检查一个完整对象并区分截断、拒绝和格式失败。专家审核、记忆确认等任务有独立版本化合同；支持严格 Schema 的接口可按任务灰度启用。Schema 通过后仍要校验候选池、版本、用户授权和评审哈希，格式正确不能证明事实正确。修复和网络重试需要共同受预算控制，不能无限重试。”

参考：[OpenAI Structured Outputs](https://developers.openai.com/api/docs/guides/structured-outputs)、[Spring AI OpenAI Chat](https://docs.spring.io/spring-ai/reference/api/chat/openai-chat.html)、[DeepSeek JSON Mode](https://api-docs.deepseek.com/guides/json_mode/)。