# 颜色任选条件与请求诊断交付

## 范围

用户授权实现全链路诊断与同一部位颜色任选，并构建、重启本地门店供人工验收。本批未新增或运行测试、未发送真实模型或服装检索请求。构建、语法和服务可用性检查不能证明复杂语义已正确执行。

## 颜色合同与执行

- ColorConstraint新增anyOfGroup，旧12字段JSON、旧构造器保持兼容。新计划要求完整13字段；ROUTE v5，GUIDE_ACTION v3。
- 同一anyOfGroup内任选其一，不同组及未分组条件全部满足。组只允许INCLUDE HARD PRIMARY，同组品类/期限一致，最多4个分支；适用于同一品类的交叠组合最多8条执行分支。硬排除不能放进任选组。
- 新增matchScope=TONE，value只能DARK/LIGHT；不是往标准调色盘加DARK色码。深浅沿用明确目录色名定义，并扩展到已知DARK_/LIGHT_代码；不将此标作实测布料明度。普通正向可使用既有估计资料；必须/硬排除仍要求严格颜色证据。
- 用户的任选色与未知细色的interpretedAlternatives分开。后者仍是最多3个同色系解释，不用于承载白/蓝等跨系任选。
- FashionDatasetCandidateService在共享查询入口执行有界分支，分别绑定分支颜色、保留其余共同条件、执行既有精确/近似/同系/辅色策略，再合并去重。分支共享本次请求时限，没有绕过标准色/图片版本/品类或排除检查。
- 导购单件、互补和整套均经过共享检索入口。导购query.color/query.palette在任选/TONE时留空，以免旧代表字段再次缩窄条件；后端校验并要求修复不一致计划。整套仍逐部位查询，允许跨Look，最终按相同分组合同检查。
- 新规划保存在原有颜色策略JSON中，没有新表、服装重标、索引重建或历史请求重放。

示例：白色或宝石蓝宽松上衣，搭黑色或深色牛仔裤。

```text
TOP：版型宽松 AND (WHITE OR 合法宝石蓝解释)
JEANS：(BLACK OR TONE:DARK)
TOP与JEANS分别找候选，然后组合。
```

宝石蓝由规划器按当前色盘给合法解释，不添加未经定义的SAPPHIRE_BLUE；如果是必须未知细色仍需澄清。具体是否能找到合格结果由真实目录、颜色证据、图片和预算决定。

## 诊断事件

复用fashion_recommendation_decisions及现有按请求读取接口。PipelineDiagnostics提供请求内关联、序号、有界快照和故障隔离；门店入口建立AgentTurnContext，文本跟踪与数据库使用同一个requestId。子任务继承诊断作用域，后台图像任务保留原请求绑定。

| 事件 | 内容 |
| --- | --- |
| REQUEST_ENQUEUED / INPUT_STORED（文本日志） | 请求/旅程、状态、重用、原文哈希、字符和附件数量；原文仍保存在请求行 |
| REQUEST_CLAIMED | 入库/领取时刻、排队时间、尝试、worker及租约 |
| STOREFRONT_CONTEXT / GUIDE_CONTEXT / CHAT_CONTEXT / MEMORY_CONTEXT | 输入来源、近期消息、历史/摘要版本与覆盖、偏好和状态，以及预算裁剪信息 |
| MODEL_INPUT / MODEL_OUTPUT | callId、角色、合同/模型、实际输入消息、结构化输出、供应商回执、用量及耗时 |
| PLAN_PARSED / PLAN_REJECTED / PLAN_REPAIR / PLAN_HANDOFF | 解析计划、具体字段路径/原因/代码、脱敏提案及反馈修复、规划到执行的交接 |
| TOOL_INPUT / TOOL_OUTPUT / TOOL_FAILURE | toolCallId、参数、结果、耗时和异常；RETRIEVAL_INPUT额外记录后端绑定后的查询 |
| RETRIEVAL_CONDITIONS / RETRIEVAL_FUNNEL | 生效条件、冲突、各路召回与硬过滤计数、匹配档位、扫描完整性、最终商品ID |
| COLOR_BRANCH_RETRIEVAL / COLOR_ALTERNATIVES_MERGED | 每条颜色分支的条件、数量、扫描状态及合并去重结果 |
| OUTFIT_COMBINATION_DIAGNOSTICS | 各槽位数量、组合尝试及拒绝原因、请求和返回套数 |
| CHILD_TASK_START / END / FAILURE，TASK_START / END | 子任务角色/父任务/预算/结果、后台任务原始请求及来源资产版本 |
| RESPONSE_COMMITTED / RESPONSE_NOT_PUBLISHED | 持久化结果、独立businessOutcome、附件数量和摘要；后台过期/被取代不冒充已发布 |
| CLIENT_PRESENTATION | 浏览器报告已渲染或渲染失败，仅用于展示排查，不作为业务成功或用户授权证据 |

规划重试现在带具体校验反馈，不再原样重复。字段错误可定位到constraints.colors[序号].value/matchScope/缺失字段、garments、hard/soft等；供应商/JSON失败另记MODEL_CONTRACT_FAILURE。无法执行时保留原有失败边界，不扩大工具权限。

OPERATION_END增加businessOutcome。PLAN_INVALID、NEEDS_CLARIFICATION、NO_MATCHING_PRODUCTS、SEARCH_INCOMPLETE、WAITING_ASYNC_TASK等与请求COMPLETE分开；未分类文本使用REPLY_RETURNED，不宣称业务成功。

## 大小、访问与失败处理

诊断文本单项上限16000字符，文本总预算约60000字符，数组最多200项、对象最多100字段、最大深度16；超出明确标记并为截断文本保留哈希。常见凭据字段、Bearer与密钥格式脱敏，二进制省略。常规文本日志只打印关联摘要，诊断快照进入现有证据库，沿用其清理和归属控制，不采集模型内部思维链。

浏览器上报使用当前会话验证请求归属，限制状态、数量和版本，按请求/状态/版本去重；失败不阻塞页面。诊断读取/序列化失败也不改变已提交的业务结果。未新增独立队列或另一套任务真相。

## 构建与部署记录

Maven package使用-Dmaven.test.skip=true；Node --check通过。原23个无关脏文件哈希保持一致。部署前状态备份：target/or-logging-state-backup-20261023-113352.json。MySQL V74，无新迁移。

最终运行证据保存为target/or-logging-deployment-20261023.json。实际模型语义、分支结果与前端显示需用户刷新网页后人工验收，未自动重放此前f9ed90ea失败请求。

旧运行包不能读取新产生的TONE枚举。若未来回退到旧包，需先停止在途工作并审查恢复相应状态备份，不能仅切回JAR后沿用新策略JSON。本次未执行回退或覆盖历史状态。

部署完成：2026-10-23 11:35:19（北京时间），PID17236，运行包5c29eb5ad0a74abba4036fba39ead5d171c7ae5b461b80a97e8eaed373792cfc。健康UP、门店8092和管理登录8081均200，新版资源or-diagnostics-1已生效，运行包指纹与元数据一致。
