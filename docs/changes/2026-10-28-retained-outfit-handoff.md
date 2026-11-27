# 已选单品跨流程搭配交接

2026-10-28。触发场景：用户先选棕色上衣，再选白色裤子，要求两件搭起来，却反复被问“上衣还是裤子”。

## 已确认的原因

失败请求 565a60f9-9cdf-4d2f-aa60-f855554f2be0 的摘要为空，读取的六条消息没有被裁剪。导购输入已经有两件具体商品，但这些已选衣物没有完整交给主流程。后续使用依赖当前推荐页的 compose_external_outfit_board(optionRank=3)，当前推荐页没有原上衣锚点，因此被正确拒绝。主模型申请重规划后，generateImage=true 又被统一禁止，连本地单品拼图也无法恢复。

## 本次改变

- StorefrontRetainedOutfitService 从同一有效旅程的已选记录读取图片版本快照；RetainedGarmentContext 在请求内传递，账号、旅程和请求必须一致。最多在提示中展示最近 30 件，完整有效已选列表可通过 list_retained_garments 查询。
- 规划器和主模型均收到明确的候选编号、图片编号、图片版本、部位和颜色。普通跨流程组合使用 compose_retained_outfit，按两到三件确切衣物执行，不再使用后来候选页的序号猜原上衣。
- 拼图前再次核对旅程记录、目录版本、原图内容哈希与部位。成功生成真实本地拼图后才发布新选款、图片凭据和后续按钮；失败保留原选款。本轮重复同一组合只渲染一次。
- 新找互补单品时，可将已验证的 EXTERNAL_CANDIDATE 引用重新绑定为检索锚点，避免后来选的裤子覆盖此前点名保留的上衣。
- 有限重规划允许指定的本地拼图工具使用图片标志，仍保持原任务来源、动作、部位、引用和约束，仍只允许一次重规划。付费生图、试穿及可能创建抠图任务的工具不在例外中。
- 引用图片请求沿用引用专用链路，不能调用普通已选拼图来操作其他对象。此次没有新增数据库表或迁移，没有改变长期偏好、本人原照片、颜色确认或付费任务授权。
- 原话真实验收额外发现：导购已经返回正确的棕色衬衫编号，但名称核对把“棕色的这个衬衫”和“棕色衬衫”当成不匹配，导致重复追问。现在仅在已选商品名称比较时忽略“的／这个／那件”等连接和指代词，不改原话，不改变颜色、品类或否定词；两个同名衣物或颜色不符仍须澄清。补测覆盖棕、蓝、绿、白及颜色不符、同名歧义。

## 验证入口

单元回归：StorefrontRetainedOutfitServiceTest、RetainedGarmentCapabilityTest、AgentReplanControlCapabilityTest，以及原引用、工具目录、结果证据和互补检索测试。StorefrontRetainedGarmentDatabaseTest 使用临时 MySQL schema 验证早期上衣仍可读取、外部账号和失效旅程不能授权。

真实 HTTP 验收脚本：scripts/test-retained-outfit-handoff-live.py。使用隔离测试设备和账号，先独立选棕色衬衫及白裤，再组合确切两件、检查主模型和规划器输入、拼图、后续按钮及再次互补检索的上衣锚点；不得创建付费图片任务。

本次证据保存在 target/retained-outfit-handoff-20261028/；最终执行结果另记在本任务进度文件。

验证边界：额外运行的旧 StorefrontVisualGuideServiceTest 有 106 条已有用例，其中 85 条失败。使用首次部署前的不可变运行 JAR 中原类作对照，85 条失败完全相同，没有新增失败。旧桩包含缺失 searchScope／queryUpdateMode、颜色匹配数据为空等问题，未在此次跨流程修复中批量重写。专项回归使用完整现行合同；不得据此宣称全库所有测试通过。对照证据：legacy-guide-comparison.json、guide-current-legacy.xml、guide-baseline-legacy.xml。

## 最终验收

258 条针对性用例通过（18 类，两轮验证合并去重；含临时 MySQL 测试）。首次显式搭配要求通过真实接口验收；修正名称核对后，用顾客原话完整复测 10 项检查全部通过，包括两件精确单品拼图、规划器和主模型收到两件编号、试穿按钮、继续给原棕色衬衫找浅裤、没有重复追问和没有付费图片任务。未操作顾客会话。

最终本地运行版本 623a97e3b83b，PID 39976，2026-10-28 10:44 重启；门店 8092 健康 UP，页面 HTTP 200，任务队列已排空。无需新增数据库迁移。最终凭据：deployed-runtime.json、final-test-summary.json、live-natural-fixed/report.json。
