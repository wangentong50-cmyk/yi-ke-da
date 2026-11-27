# 偏好记忆：本次筛选与长期策略

这个项目把自然语言解释交给 LLM，把写入授权和候选资格留给后端。面试时可以用同一个品类和颜色解释三个不同语境。

| 用户原话 | 语义输出 | 写入位置 | 下次找蓝色 POLO |
| --- | --- | --- | --- |
| 这次不要蓝色 POLO | 向导 `SEARCH`，`query.excluded.COLOR=["BLUE"]`，附当前原话证据 | 当前 journey 的反馈记录和查询状态；不自动写账号长期偏好 | 新 journey 不继承本次排除 |
| 以后少推荐蓝色 POLO | 向导 `OTHER`，主 Agent 调用 `remember_user_preference(COLOR, BLUE, NEGATIVE, POLO, SOFT)` | 二次语义核验后写账号偏好，来源 `USER_DECLARED_SOFT` | 蓝色仍有候选资格；匹配时排序扣分 |
| 以后不要蓝色 POLO | 主 Agent 调用 `remember_user_preference(COLOR, BLUE, NEGATIVE, POLO, EXCLUDE)` | 二次语义核验后写账号偏好，来源 `USER_DECLARED` | 先按品类范围与颜色硬过滤 |

长期写入核验器返回的 JSON 例如：

```json
{"allowed":true,"confidence":0.98,"dimension":"COLOR","value":"BLUE","polarity":"NEGATIVE","category":"POLO","strength":"SOFT"}
```

后端要求 `allowed=true`、置信度至少 0.90，且维度、值、极性、品类和强度逐项等于待写入事实。核验器只看本轮原文；引用历史、临时要求或含糊的“尽量”不能自动变为长期授权。写入前还要核对数据库里归属本轮的原始用户消息。检索时软负偏好不会进入硬过滤分支，而是参与偏好分数；同品类外的衣服不受影响。用户本轮明确点名蓝色 POLO 时，本轮要求优先，也不会弹出硬冲突追问。

现阶段这是面向面试演示的最小闭环：长短期分开、软硬强度分开、范围按品类限定、模型结果经过后端校验。为了兼容现有表，`USER_DECLARED_SOFT` 暂时同时表达来源和强度；生产级方案应把强度做独立字段，并建立更完整的变更审计。它仍依赖 LLM 正确把长期声明交给主 Agent，且长期记忆能力需要启用 `AI_CONVERSATION_MEMORY_ENABLED` 和持久化；上线前应加端到端语义评测，覆盖复合句、否定转折、引用他人话、重试以及模型不可用时不写入。这里的“记忆”是结构化偏好持久化和检索排序，**不是模型训练或微调**。

## 如何复验

`ConversationMemoryDatabaseTest` 使用临时 H2 数据库，实测软偏好写入、跨轮读取、清空聊天后保留，以及后续硬排除覆盖软来源。`ConversationMemoryWiringTest` 检查持久化和会话记忆开关；这两个测试都不调用模型。

真实模型语义探针位于 `PreferenceMemorySemanticsLiveTest`。它检查六种本次/长期、少推荐/不要、复合句和转述，分别观察门店向导 JSON 与长期强度核验 JSON；不会执行工具或写用户偏好。配置本机被忽略的 `application-local.properties`，或设置 `SPRING_AI_API_KEY`、`SPRING_AI_BASE_URL`、`SPRING_AI_MODEL` 后，在 PowerShell 运行：

```powershell
$env:PREFERENCE_MEMORY_LIVE_TEST = 'true'
mvn -q '-Dtest=PreferenceMemorySemanticsLiveTest' test
```

结果写入 `target/preference-memory-semantics-live-report.json`。这验证模型语义提案，不等于浏览器入口、工具回调和 MySQL 的完整端到端验证；后者还需要可用数据库、真实目录数据和独立测试账号。未设置开关时探针自动跳过，不能把“跳过”报告为模型通过。
