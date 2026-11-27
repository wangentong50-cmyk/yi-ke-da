# Agent 全流程下一阶段优化路线

日期：2026-09-19  
范围：Master、Intent、Planner、Retriever、Stylist、Critic、记忆、衣橱添加、推荐、试穿、图片、提醒、恢复和 iLink。  
原则：基于当前已修复版本继续推进，不把旧 120 场景的 HTTP 结果直接当作当前业务通过率。

## 1. 当前基线

已经完成并应作为回归门禁保留：

- acceptance 配置下 59 个工具完整注册。
- 天气、时间、档案、个人衣橱、公共参考、双来源、长期/临时偏好和手工添加的核心 9 场景已复测通过。
- 手工添加只产生一次真实写入；重复修复轮造成的测试重复数据已清理。
- 父子 deadline 上限、共享执行预算、记忆版本隔离和交接前复核已有代码与测试覆盖。
- 使用账号真实 READY 人物模板及真实衣橱图片完成整套、上衣、下装替换；模糊请求会澄清，精确衣物名称可命中真实单品。
- 最新新鲜回归为 947 tests、0 failures、0 errors、95 个环境控制跳过；`git diff --check` 通过。

仍不能宣布完成：

- 旧 120 场景虽然全部触发且 HTTP 200，但其中包含已修缺陷、抽象提示、环境阻塞和真实业务失败，必须按当前版本重新分类。
- 天气转穿搭、记忆回读、历史查询等跨轮连续性没有在修复后完整复测。
- `AgentRoundLimit`、异常运行终态、恢复关联、提醒真实投递和 iLink 入站媒体/重复消息仍缺完整闭环。
- 最新一次上衣替换遭遇图片供应商 502；单件试穿尚没有与整套试穿一致的自动视觉质量门禁。
- Critic 有组件测试，但缺少足够真实样本证明触发率、修正效果、误拒率和成本收益。

## 2. 优化顺序

### Phase 0：冻结当前基线并重分类旧结果（P0）

目标：先知道哪些旧失败在最新代码上仍可复现。

工作：

1. 保存当前改动清单、运行配置、测试账号衣橱/记忆/提醒/任务快照，不改动其他账号。
2. 从旧 120 场景抽取受影响的小集合，优先重跑：
   - 天气后继续搭配；
   - 保存偏好后回读；
   - 普通/精准/摘录历史查询；
   - 未完成 Agent 任务的继续与恢复；
   - 提醒创建、查询、取消；
   - 图片任务失败后的状态查询和重试。
3. 将每例状态改为 `PASS / FAIL / BLOCKED_ENV / NOT_APPLICABLE`，分开记录 `httpPassed`、`businessPassed`、`evidencePassed`、`sideEffectsPassed`。
4. 报告只读取本次运行生成的结果文件，禁止混入旧 Surefire XML 或旧 JSONL。

退出标准：每个旧缺口都有“已修复、仍失败、环境阻塞”中的唯一结论；未复现的问题不进入后续代码改造。

### Phase 1：统一多轮任务与指代状态（P0）

目标：让“继续、刚才那个、换裤子、按刚才天气搭配”等自然表达绑定正确任务，而不是靠大范围关键词猜测。

工作：

1. 引入结构化 continuation state，至少保存任务域、动作、目标实体、来源、候选/套装引用、operation/task/run ID、版本和有效期。
2. 明确优先级：当前显式指令 > 当前图片/选中对象 > 待确认业务操作 > 未完成只读任务 > 会话摘要。
3. 天气结果只作为穿搭约束，不允许下一轮直接返回原始天气 JSON。
4. 长期偏好写入后以偏好回执/档案读取验证；普通历史问题不再进入衣物确认恢复。
5. 模糊指代只有在存在多个合法目标时追问；唯一目标可直接继续。

关键测试：天气→搭配、整套→换上衣→换下装、记住→回读→临时覆盖、添加→查询回执、话题切换后说“继续”、两个未完成任务并存。

退出标准：跨任务误绑定为 0；唯一指代直接完成；多目标歧义必问；所有写入查询都绑定原 operation ID。

### Phase 2：Master/多 Agent 生命周期、循环和恢复（P0）

目标：每个运行都有终态，工具循环不会靠简单提高上限掩盖，失败可安全恢复。

工作：

1. 统一 run 创建、prepare、子任务、主模型和收尾的生命周期；任何异常都落到 `COMPLETED / FAILED / TIMED_OUT / CANCELLED / DEGRADED`。
2. 记录真实阶段开始/结束、模型调用、工具轮、预算裁剪原因、Critic 策略跳过原因。
3. 对连续相同工具+相同参数、无新证据的重复调用做循环检测；在耗尽前返回可解释的部分结果或澄清。
4. 不全局提高 4 轮上限。只有测得合法业务确实需要更多轮时，才按意图分配局部预算。
5. 恢复只自动重跑只读步骤；添加、确认、图片提交、提醒创建等副作用操作必须先查权威回执并保持幂等。
6. 启动恢复扫描过期 RUNNING 记录，使用 CAS/版本完成收尾，避免重复 worker 覆盖新状态。

关键测试：Planner/检索/Stylist/Critic 分别超时、非法 JSON、供应商失败、客户端中断、重复恢复、并发恢复、round limit、模型完成但子流程降级。

退出标准：无长期 RUNNING 孤儿；重复恢复不重复写；round-limit 场景有稳定终态和用户可理解回复。

### Phase 3：提醒与真实 iLink 入口（P1）

目标：补齐目前“工具存在但主路由不稳定”的提醒流程，并验证微信入口特有行为。

工作：

1. 为创建、查询、取消提醒增加独立确定性路由和原因码，优先于服装 broad fallback。
2. 使用固定时钟验证一次性、周期性、取消、重复取消、逾期恢复和发送失败重试。
3. 调度测试只允许目标测试账号；启动时禁止恢复其他实例的真实提醒。
4. 分层测试真实 iLink：文本、图片+文字、引用已发图片、文字图片分开发送、重复 message ID、过期 reply context。
5. 将“任务执行成功”和“微信发送成功”分开记账，禁止 SDK 接受即视作用户可见。

退出标准：提醒创建/列表/取消/到期投递全闭环；重复入站不重复业务写或发送；其他账号零变化。

### Phase 4：图片供应商韧性与视觉质量（P1）

目标：把“意图正确但 provider 失败”和“生成成功但视觉不合格”分别处理。

工作：

1. 对 429、502、503、超时和短暂传输错误增加有限次数指数退避；认证失败、无效输入和内容错误不重试。
2. 使用 task/operation 幂等键，重试不得生成多个并行任务或重复发图。
3. 用户可见状态区分“排队、生成、重试中、已失败、已完成但质检不通过”。
4. 把整套试穿已有视觉审计抽成公共门禁，并用于单件试穿。
5. 视觉门禁分别检查：人物身份、脸、姿势、身体比例、背景、非替换衣物、目标衣物类别/颜色/纹理、配饰、水印和裁切比例。
6. 容许轻微构图变化；严重裁切、脸部改变、替错部位或擅自增加配饰必须失败。质检失败最多触发一次带明确修正约束的重生成。

退出标准：瞬时 502 可自动恢复或明确失败；无假成功；整套/上衣/下装均有审计记录；人工抽检与自动门禁的一致率达到预设阈值后再自动发图。

### Phase 5：Retriever、Stylist、评分与 Critic 质量（P1）

目标：从“角色出现”升级为“角色确实改善结果”。

工作：

1. 建立不少于 30 个标注推荐样本，覆盖个人衣橱、公共参考、双来源、缺件、冲突偏好和信息不足。
2. 先验证 Retriever 的召回、来源和版本，再验证 Stylist 只能使用真实候选。
3. 确定性硬门禁始终先执行；记录业务软 Critic 与子 Critic 的责任边界，避免重复评审。
4. 对 Critic 记录 `required / policy-skipped / budget-skipped / started / PASS / REVISE / ABSTAIN / invalid`。
5. 最多允许一次定向修复；比较修复前后硬约束、八维评分和用户指令满足度。
6. A/B/C 使用同一 fixture：单 Agent、完整多 Agent、软 Critic 模式。通过现有 admission policy 判断是否值得启用，而非凭架构复杂度决定。

退出标准：来源违规和虚构候选为 0；应执行 Critic 的完成率可计算；误拒率、检出率、修复成功率有真实分子分母；多 Agent 至少满足质量提升、延迟和调用量门槛。

### Phase 6：性能、成本和降级策略（P2）

目标：在正确性稳定后减少延迟与模型调用。

工作：

1. 统计按意图和角色分组的 P50/P95、模型调用、工具轮、token 和 provider 耗时。
2. 简单精确查询走确定性/单 Agent；复杂推荐才启动 Planner 和完整子角色。
3. 并行执行独立 Retriever；串行保留 Stylist→Critic 的证据依赖。
4. 缓存只读且带用户、来源、版本和 TTL 的结果；写入、忘记偏好和衣橱版本变化后精准失效。
5. 定义降级矩阵：检索不可用、Critic 不可用、图片 provider 不可用时分别能做什么、不能声称什么。

退出标准：关键质量不下降；证据违规仍为 0；多 Agent P95 和平均模型调用满足 admission policy。

### Phase 7：最终全量验收与收尾（P0）

目标：用当前版本重新跑全量，而不是继承旧 120 场景结论。

工作：

1. 先跑组件和数据库集成，再跑目标小集合，然后跑 120 主矩阵和 A–E 多轮脚本。
2. 对环境依赖用例提前做门禁；条件不满足标记 `BLOCKED_ENV`，不伪装 PASS。
3. 保存工具/角色覆盖、数据库前后差异、资产哈希、业务回执、视觉审计、投递结果和清理清单。
4. 对测试账号保留用户允许的衣物，其余临时 fixture 按精确 ID 清理；不触碰其他账号。
5. 输出最终报告，明确通过、失败、环境阻塞和未适用，不只给一个总百分比。

最终门槛：

- 关键硬约束 100%：不串账号、不重复写、不伪造成功、不接受错误来源证据、运行都有终态。
- 适用自然语言业务场景成功率至少 95%，并按功能分项展示。
- acceptance 配置的 59 个工具都有至少一个成功断言和一个缺条件/失败边界。
- 整套、上衣、下装试穿均通过自动门禁和人工抽检；provider 可用率与 Agent 语义正确率分开报告。
- 全量本地回归无非预期失败；跳过项逐条有环境原因，不能只比较跳过总数。

## 3. 推荐实施批次

1. 批次 A：Phase 0–1，只做最新版本复现和多轮连续性，先消除错误任务绑定。
2. 批次 B：Phase 2，完成运行终态、循环和恢复；这是后续稳定测试的基础。
3. 批次 C：Phase 3–4，处理提醒/iLink 和图片外部依赖。
4. 批次 D：Phase 5，冻结数据集后评估 Critic 与多 Agent 是否真正增益。
5. 批次 E：Phase 6–7，优化成本并进行最终全量验收。

每个批次都遵循：先固定失败样本和数据库快照，再改代码，再跑目标测试，最后跑完整回归；不在一次提交中同时改路由、状态模型和评分权重。

## 4. 暂不建议的做法

- 不直接把 Agent 最大轮数从 4 调大来绕过循环。
- 不因最新图片 502 就更换整套意图/检索链路；先做瞬时失败重试和任务幂等。
- 不把所有“刚才/继续”交给一个恢复正则；必须依赖结构化任务关联。
- 不在路径仍不可达时调 Critic 提示词或评分权重。
- 不再用 120/120 HTTP 200 作为完成证据。

## 5. Latest verification update (2026-09-19)

- The configured image provider is usable in the current environment. A fresh test-account run exercised real whole-outfit, top-only and bottom-only try-on tasks; all durable tasks succeeded and the returned images passed manual visual inspection. Provider retry remains a resilience enhancement, not the current acceptance blocker.
- Retriever handoff hardening now includes one evidence-gated structured-output repair, and Critic payloads are schema-validated. The live role-quality rerun still records `RETRIEVER=INVALID_OUTPUT`, so candidate retrieval/tool argument observability must be improved before claiming Stylist/Critic quality.
- The current full regression baseline is 980 tests, 0 failures, 0 errors and 95 environment-controlled skips. The report is based on the fresh Surefire files from the latest run.

## 6. Latest optimization execution update (2026-09-20)

- Wardrobe Retriever evidence is now deterministic and account-scoped: delegated identity fallback, durable-item validation, candidate/asset-version mapping, bounded evidence capture and tool-evidence registration are covered.
- The bounded multi-Agent chain now reaches `PLANNER=SUCCESS`, `RETRIEVER=SUCCESS`, `STYLIST=SUCCESS`, and executes Critic with `ABSTAIN` on a real long recommendation. Three real wardrobe artifacts were returned with HTTP 200. This closes the previous Retriever/Stylist reachability defect but not Critic quality calibration.
- Recommendation budget and deadlines were raised only within the bounded acceptance policy: recommendation floor 8 calls, root deadline 150 seconds, child deadlines 110–130 seconds. No unbounded loop or provider change was introduced.
- Remaining priority order: (1) calibrate Critic to produce reliable `PASS/REVISE` decisions with labelled cases, (2) add startup/heartbeat reconciliation for orphan `RUNNING` runs, (3) add shared visual-quality gating for single-item try-on and bounded transient-provider retry, then (4) rerun the current-version 120-case matrix.
- Fresh regression after this update: 1009 tests, 0 failures, 0 errors and 95 environment-controlled skips. The older 980-test figure in the historical verification note is superseded.
