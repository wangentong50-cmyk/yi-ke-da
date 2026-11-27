# 门店检索合同、续聊与图片任务自动验收

## 本次范围

从“白色上衣＋深色裤子没有返回”出发，覆盖导购、工具规划、主模型、按钮续接、颜色替代、图片展示、会员记忆、试穿和图片引用。使用隔离测试设备、一次性会话和公开人物样本；没有复用顾客照片或修改顾客偏好。真实付费 API 已经用户授权。

## 已修复的实际断点

| 断点 | 修复 |
| --- | --- |
| 整套计划的 `garments/hard/soft` 被送到单品 Query 的字段名单核验 | 拆分 `PLAN_FILTER_VERIFY` 与 `FILTER_VERIFY`，严格核验各自字段 |
| JSON 格式失败后反复重做整个计划 | 在同一合同内提供具体字段错误和 Schema，最多局部修复一次，共享整轮预算 |
| “再来一套”丢失上一请求的条件证据 | 保存同用户、同旅程、带请求来源的检索单；逐项验证未改变的条件；草稿与已核验条件分开标记 |
| 计划通过后提交颜色，再次核验却随机否决同一提案 | 同请求、同提案复用核验结果；提案发生变化仍重新核验 |
| 清空字段没再写进 changedFields 被当成错误 | 后端将明确 clearedFields 并入 changedFields，不添加其他字段 |
| 换批动作在规划器合法、执行工具却拒绝 | 共用外部检索动作白名单；权限等待态仍要求明确确认 |
| “牛仔长裤”被认成泛指裤子；Polo 品类别名被拒 | 补齐复合牛仔品类词；允许合法品类子集，继续拒绝把牛仔裤扩大成普通下装 |
| 整套模式标记 OUTFIT 被当成服装品类 | 仅在已有完整合法分部位条件时规范为无总品类，保留每个部位的全部条件 |
| 临时上下文带着上一任务条件进入展示 | 检索、排序和图片交付使用同一份已核验检索单 |
| 近色／同系／辅色召回成功，最终展示却按准确色拒绝 | 先从后端推荐回执恢复匹配类型，再做最终目录和条件校验 |
| 大模型把淡红解释成粉／珊瑚等跨系建议 | 普通正向解释候选保持已声明色系；硬条件不走这个规范化路径 |
| 已保存的会话颜色排除被重新写进 Query 时遭拒 | 允许重新表达已有同范围硬排除，拒绝跨品类借用及新增未授权条件 |
| 删除长期偏好后，本旅程还残留该声明的颜色镜像 | 依据用户、品类、颜色、方向与原声明证据同步清理；不删除独立的临时限制 |
| 试穿照片附带说明文字后误入衣物识别 | 显式 TRY_ON 照片继续已绑定的试穿任务；原有来源、版本和搭配指纹校验保留 |
| 改图工具成功提交后主模型又重复提交 | 生成／改图任务提交后终止普通模型工具循环；同请求、同图片的改图复用原回执 |
| 图片已生成，回复却说没有成功提交 | 为单图修改补上结构化任务证据；复用回执也提供真实证据 |
| 核验器建议数据库不存在的属性值 | 核验器也接收统一属性字典；不支持的特点保留为 unverifiable，由用户确认是否放宽 |
| 泛指门店推荐偶尔追问商品来源 | 根据服务器会话提供默认外部候选来源，同时保留明确的本人衣物意图 |
| 无法区分召回失败和交付失败 | 补充执行异常、展示条件、偏好、颜色证据等阶段的诊断记录 |

## 可重复运行

以下真实验收会调用当前本地服务及已配置的模型／图片 API，使用隔离测试设备：

```powershell
python scripts/test-search-contract-live-matrix.py --suite matrix --workers 2 --out target/search-contract-live/manual-matrix
python scripts/test-search-contract-live-matrix.py --suite memory --out target/search-contract-live/manual-memory
python scripts/test-search-contract-live-matrix.py --suite guard --out target/search-contract-live/manual-guard
python scripts/test-search-contract-live-matrix.py --suite media --out target/search-contract-live/manual-media
python scripts/test-search-contract-live-matrix.py --suite ownphoto --out target/search-contract-live/manual-ownphoto
```

`matrix` 包括单件、整套、任选颜色、各部位条件、天气、换批、跨任务、硬排除、未知颜色及无法核实的特点。`media` 实际完成选套、返回候选、上传公开人物照、试穿、引用结果改图和浏览器检查。`guard` 检查重复请求不重复调用模型，以及不同用户不能选择彼此的候选。`memory` 验证长期／临时限制及删除。

离线报告比对：

```powershell
python scripts/report-search-contract-regression.py --baseline target/search-contract-baseline-run-20261024/target/surefire-reports --current target/surefire-reports --out target/search-contract-offline-diff.json
```

## 验收结果与边界

最终运行版本：`7e98997bbb891f1aeddf56e1249ba37975e0402ad0bc5ff8665dd7ddd923802e`，本地进程 `42952`，2026-10-24 02:37:31 启动。门店地址为 http://127.0.0.1:8092/storefront/ 。数据库现有迁移版本 V77，本次没有新增迁移。

| 验收 | 最终结果 | 证据 |
| --- | --- | --- |
| 后端重点合同／组合测试 | 1148 项，全部通过，无跳过 | [汇总](D:/YKD-summer/target/search-contract-focused-summary.json) |
| 前端离线测试 | 98 项，全部通过，无跳过 | [运行日志](D:/YKD-summer/target/search-contract-final-frontend.log) |
| 真实模型检索组合 | 25 个场景全部按预期处理 | [请求与结果](D:/YKD-summer/target/search-contract-live-20261024/matrix-final/matrix-report.json) |
| 会员记忆与临时限制 | 保存、临时不落长期、删除、换任务均通过 | [报告](D:/YKD-summer/target/search-contract-live-20261024/memory-final/memory-report.json) |
| 本人照片配浅色上衣 | 保留下装，按确认流程继续，返回 6 件浅色上衣；来源保持 TEMPORARY_IMAGE | [报告](D:/YKD-summer/target/search-contract-live-20261024/ownphoto-run2/ownphoto-report.json) |
| 幂等、身份隔离与浏览器 | 重复请求未新增模型调用，跨用户选择被拦截；4 套均有按钮，语音提示自动消失，输入框增高至 164px；无浏览器 JS 错误 | [报告](D:/YKD-summer/target/search-contract-live-20261024/guard-final/guard-report.json) |
| 真实试穿与引用改图 | 两张图片实际生成且受保护地交付，提交回复与后台状态一致 | [报告](D:/YKD-summer/target/search-contract-live-20261024/media-final/media-report.json) |
| 全仓库测试 | 共 4125 项，318 个断言失败、92 个错误、201 项跳过，**全量仍未通过** | [与修改前比较](D:/YKD-summer/target/search-contract-final3-baseline-diff.json) |

真实 HTTP 验收总计 29 个最终场景通过。25 个检索场景中，“上衣不要黑色”和“本次对话上衣不要黑色”的三个步骤因商品颜色证据不足返回零件，保留限制并说明原因；它们通过的是严格过滤验收，**不是找到商品**。冲突、未知必须色和未标注破洞也分别验证了必要的澄清／确认。

全量比较以修改前隔离副本为基准：未发现新增失败方法，12 个原失败方法转为通过。该比较按类＋方法进行，具体失败及参数化用例保存在报告里；它不意味着旧测试问题已经全部修复。

最终图片任务：试穿 `imgtask_089464c60d584a61`，引用修改上衣为蓝色 `imgtask_2b7b42d3807047d8`。结果见 [试穿图片](D:/YKD-summer/target/search-contract-live-20261024/media-final/whole-outfit-real.png)、[引用改图](D:/YKD-summer/target/search-contract-live-20261024/media-final/quoted-result-real.png)。生成结果存在正常的构图变化，颜色和大致穿着效果可供检查，不作为实物色彩测量或像素不变证明。

整个调试及重复验收阶段，隔离测试设备记录了 915 次同步模型请求计数（预算日志口径，后台观察另计），7 个图片父任务启动事件，使用事件表记录 8 次 IMAGE_EDIT 操作。早期失败和重复任务也计入这些调试数字；这些数字不能直接换算为供应商账单。明细见 [链路统计](D:/YKD-summer/target/search-contract-pipeline-summary.json) 和 [使用记录](D:/YKD-summer/target/search-contract-real-usage.json)。最终版同一请求的改图仅提交一次。

早期失败报告保留，用于复现修复依据。首次并发验收错误地共用了同一物理设备，被“一台门店终端一个活动用户”的保护拦截，已改为每个并发用例独立设备；这些早期结果没有当作最终通过证据。

- 严格颜色排除时，商品颜色证据不足会少返回或不返回；不会把未知颜色当作合格。
- 衣库没有某个部位的合格单品时，不用其他品类拼成一套。
- 当前未标注“是否破洞”，不能承诺已经筛掉破洞；应具体解释并让顾客决定是否只按可核实条件选款。
- 自动测试覆盖确定的合同和代表性组合，不能证明自然语言的全部表达都不会出错。
- 修改前全量测试已有失败：3055 项，320 个断言失败、102 个错误、202 项跳过。须结合保存的基线比较，不能将“重点测试通过”写成“仓库全部测试通过”。参数化用例顺序不稳定，报告按类＋方法比较，并保留具体失败记录。
- 本次无需新增数据库迁移，复用现有检索单 JSON、颜色策略和任务记录。
