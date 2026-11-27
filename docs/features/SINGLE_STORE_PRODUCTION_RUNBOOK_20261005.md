# 单店生产部署与证据操作手册

日期：2026-10-05。当前是实施中的运行合同；模板存在不代表 TLS、恢复或门店验收已通过。

## 部署

1. 新建 MySQL 8 数据库必须指定 `CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci`。历史 V49 显式使用该规则，V56–V58 有继承数据库默认规则的表；不改已应用迁移。已有库先查默认规则与外键列定义，在副本演练升级，不直接批量转换生产表。
2. 在独立目录保存生产配置，从 `infra/production/application-prod.template.properties` 填写；凭据用宿主环境注入。日志与发布附件不包含本机配置文件。
3. 应用仅监听 127.0.0.1:8092。Caddy 在同一宿主提供实际域名 TLS；使用模板 `infra/production/Caddyfile`，设置 STORE_DOMAIN/TLS_CONTACT_EMAIL。不要在应用前再保留不可信的转发头。管理 API 与 Actuator 不经过公网代理。
4. 2026-10-10 起，项目默认启用受限专家模型审核；仍必须具备持久化日志、请求预算、真实候选池与提案哈希校验。正式投放前按本手册的质量、费用和人工验收门禁核验；未通过时显式设置 `AI_EXPERT_LLM_CANARY_ENABLED=false` 回退。
5. 使用本机 `/actuator/health/liveness` 检查进程，`/actuator/health/readiness` 检查接流量条件。MySQL/OSS 探测缓存刷新，不调用模型。OSS 凭据应能读取 bucket 状态，探测仅 HEAD，不创建图片。90秒未刷新会报告 OUT_OF_SERVICE。
6. 生产漏配持久化、OSS、清理、安全 Cookie、实际照片同意文案或足够长设备激活密钥时启动拒绝。数据库凭据绑定是 `app.persistence.password`。

需实际核验：HTTPS下安全Cookie、CSRF、照片同意、上传限制、退出/新顾客隔离、清理重试、同域相机授权、代理上传超时。不要用本机 HTTP 成绩替代这些证据。

## 货币账本

V65 增加 `ai_cost_budgets`、`ai_cost_calls`；V66 增加预算链接、暂停标志、逻辑请求哈希和持久图片任务归属。启用 `app.ai.cost-ledger.enabled=true` 与 `transport-enabled=true` 后，在 `profiles.<capability>` 显式提供 model、host、pricing-source、billing、attempt-ceiling，以及对应费率。体验、全局、每日、请求限额分别为 journey-limit、global-limit/global-scope、daily-limit、operation-limit。全局实验 scope 在整个实验期间固定，不能换 scope 重置额度。

文本路由、向导/专家、长期偏好确认沿传输层计费，避免外层重复预留；Spring AI chat/embedding 实际 HTTP 请求逐次预留，含工具续轮与重试。原生视觉、Responses、OpenAI 编辑/生成、异步媒体编辑、DashScope 图片、腾讯 ASR 和阿里 TTS 增加费用钩子。原生适配器的供应商实际回执仍需逐项核验，**代码接入与本机 fixture 测试不能替代全旅程 COST_COVERAGE 实证**。默认账本不开启；启用后无体验归属、未配置或不匹配价格会拒绝调用。

用户授权本轮真实实验总预算500元，但尚无供应商价格/账单来源，先采用 `infra/production/application-cost-simulation.template.properties` 的虚拟价格。币种 SIM_CNY；500 表示模拟总额度，不表示实际已支出或能保证供应商总费用。SIMULATED 模式仅准许 localhost/127.0.0.1/::1 的 fixture 服务，prod 启动与实际外部请求均拒绝。正式门禁只接受 VERIFIED 价格及独立哈希的价源/供应商回执，不接受模拟报告。

- RESERVED：尚未提交，只在能证明未提交时退回预留。
- SUBMITTED：请求发出，等待供应商回执。
- UNKNOWN：超时或无可靠用量，费用不是零，保留全部预留。
- REPORTED：供应商模型/用量与定价一致，实际结算一次。
- BUDGET_BREACH：实际费用高于预留；保留实际费用、报警并停止增加额度。
- RESOLVED：运维查询供应商实际账单，以操作人、理由、回执明确结束 UNKNOWN；不自动重发。

Money 账本本身不保证供应商实际费用永不超过预留；文本路径限定输出 Token 并对输入保守预留，仍记录实际超额。其他入口需先建立自己的请求上界/报价合同。

TOKENS 需要模型、输入/输出用量及请求回执；当前没有专门的缓存 Token 分项费率，收到非零 cached_tokens 时保留 UNKNOWN，不能伪称已准确核账。FLAT_RECEIPT 只能配供应商确认的固定每提交价格；若供应商按生成成功计费，提交 task_id 不足以证明实际费用，应保持 UNKNOWN 并人工核对。DURATION 的 billing-unit-ms 必须与 ASR 回执单位一致；CHARACTERS 的 TTS 仅采用供应商 usage.characters 和 request_id，缺失保留 UNKNOWN。

运维在隔离管理端口登录 ADMIN：`GET /admin/ai-cost/unresolved` 查看待核对费用；`POST /admin/ai-cost/{callId}/reconcile` 提交 owner/scope/actualCost/reason/receipt，要求 CSRF，操作人来自登录身份。SUBMITTED（进程中断）与 UNKNOWN 均可按实际回执核销，重复/越界返回409/404，不授权重放。超预留结算暂停关联预算；目前没有自动解除暂停入口，应先停新付费任务并核对合同，不能换全局 scope 绕过暂停。

专家 EXPERT_RUN 的 RUNNING/UNKNOWN 不再被30天日志清理直接删除。内部 `resolveExpert` 需要输入哈希、owner/体验/请求、操作人及外部证据；关闭并不授权重放。费用 UNKNOWN 与专家结果 UNKNOWN 是两种独立事实，要分别核对。

对应管理入口是 `GET /admin/agent-recovery/unresolved` 和 `POST /admin/agent-recovery/{runId}/resolve`，同样受 ADMIN、端口隔离与 CSRF 约束。持久衣柜抠图、试穿和效果图任务在同一事务保存原始体验/请求，后台恢复不猜测用户当前会话；缺绑定的旧付费任务拒绝执行。

## 人工真值与四策略收益

- `python scripts/fashion-evaluation-workbench.py export --out target/fashion-evaluation-20261005` 只读公共目录。
- 本轮已准备150项 `human-gold-template.json`，初值 UNREVIEWED，不能批量改成 HUMAN。真人核查原图、品类及颜色/版型/面料观感/风格；隐含成分/舒适度不标成事实。分歧项第二人复核。
- 运行 `catalog-quality-gate.py --catalog .../catalog.json --gold .../human-gold.json --out .../catalog-quality-report.json --require-passed`。未达到分层数量或95%客观品类/颜色点估计，退出2；置信区间和 UNKNOWN 单列。
- 四策略：DIRECT、DETERMINISTIC_CHILDREN、SINGLE_LLM、LLM_CHILDREN。相同最多24件合格池、保留资产、请求与目录版本；展示六件。不能把扩池的改善当成协作收益。
- 实验 manifest 需冻结 policyVersion、frozenAt、developmentDatasetHash、heldoutDatasetHash、simplifiedBaseline。预先在开发集确定最强简化基线；留出集不用于调参。每条运行绑定 caseId/sourceGroup/inputHash/poolHash/catalogHash/datasetHash/split/runAt。
- 原始运行须包含人工盲评、供应商用量、实际价源/币种/费用、端到端时间以及副作用违规数。失败/超时也要收集；确认未计费的0用量必须有 zeroUsageReceipt，未确认不能填0。
- 至少30个独立来源任务，按 sourceGroup 做10000次固定种子成对 bootstrap。与 DIRECT、冻结最强简化基线分别提升至少5个百分点，95%收益区间下界>0，延迟≤1.5倍且≤150秒，费用/请求/Token≤2.5倍。12项以上人工触发样本覆盖 DIRECT/CLARIFY/EXPERT，简单任务不增加专家调用。
- `python scripts/compare-agent-execution-modes.py --runs runs.json --development development-runs.json --manifest experiment.json --triggers triggers.json --out comparison.json --require-admitted`。policy 为 expert-admission-v3；至少10组开发来源的原始证据重算最强简化基线，其哈希冻结于 developmentRunsHash。开发、留出与触发样本不可共享开发来源；触发样本绑定目录、数据集及冻结后时间。不达标退出2，不修改运行开关。

## 发布门禁

`production-release-gate.py` 从原始证据重算质量与收益，不信任手填“已通过”总结。bundle 的 schema 为 single-store-release-v2，stage 为 ENGINEERING 或 RELEASE，绑定 policyVersion、jarSha256、sourceManifestSha256、catalogSha256；artifacts 每项 path/sha256 必须在 bundle 目录内。

必要 artifacts：catalog、gold、modeRuns、developmentRuns、experimentManifest、triggerRuns、operationalChecks、runtimeJar、sourceManifest、sourceArchive。后两种 ZIP/JAR 使用 format=binary，其他 JSON；核验实际二进制哈希和源码 ZIP 每个文件，不仅检查哈希字符串。运维附独立原始测量报告和独立哈希 trace，不能自引用 operationalChecks。容量要求1/4/8并发各至少20测量，验收 P95≤2秒、候选 P95≤15秒及队列不增长；恢复 RPO≤3600秒、RTO≤1800秒。全部启用的付费能力绑定真实价格/回执/预算测试。SIMULATION不等于生产实测。

工程门禁达标仅为 ENGINEERING_READY_FOR_HUMAN。正式运行 `python scripts/production-release-gate.py --require-release --bundle target/release-evidence/bundle.json`；缺人工现场验收或其他证据即 BLOCKED、退出2。CI始终要求 RELEASE，不将工程就绪误作上线通过。手工触发指定可信 production-evidence artifact 的 run ID，在 store-release 受保护环境重算；PR不接触真实服务凭据。脚本只判定，不执行部署。平台需配置该环境的人工审核人与分支约束。

## 事故与恢复

- readiness DOWN：停止接流量，先检查 MySQL 连通、连接池、OSS 状态权限与探测时间；不要关闭 required 保护。
- UNKNOWN增长：停止相应付费新任务，查供应商回执和请求ID，逐项核对结算/任务发布；未证实未提交不自动重试。
- 迟到/重复发布：检查 planId/revision、操作租约、候选/人物资产版本；过期结果隔离，不替换当前选择。
- 索引积压：读取持久索引任务、内容哈希与模型维度，允许现有结构化降级；Qdrant从MySQL权威数据重建。
- 图片清理失败：区分仍引用/运行任务/过期原件，重试指定过期资产；会员偏好不是照片清理对象。
- 恢复顺序：停写→恢复MySQL副本→核对OSS原件/版本→处理未知任务→重建Qdrant→版本/归属校验→恢复小流量。RPO≤1小时/RTO≤30分钟需要真实演练计时，目前未证明。
- 应用回退使用已验证包，保留向后兼容的新表；不执行盲目数据库降级，也不通过删除 UNKNOWN 来获得重试机会。

尚需完成并产出实测：全部付费入口、1/4/8完整顾客并发、告警实际送达、TLS、照片清理、备份/恢复、真实四策略盲评、十二旅程与门店人工认可。代码回归通过不能勾选这些项。
## 构建与本机运行包隔离

Windows运行的JAR有文件锁，构建不要写运行包。支持 `mvn -o -Dapp.build.directory=target/production-build-YYYYMMDD verify`。默认仍构建target，启动测试实例前复制到target/runtime的哈希命名包，后续构建不会再覆盖它。

本机测试入口：`powershell -File scripts/start-storefront-preview.ps1`；已在运行时，先让测试任务结束，再使用`-Restart`。这是LOCAL_PREVIEW，默认关闭iLink/提醒，专家审核使用项目默认配置，不是生产部署入口。生产使用上面的TLS与生产配置合同。

本轮全量测试1680项，1563通过，117条件跳过，0失败；最终打包遇到运行文件锁，改独立目录复用刚完成的测试结果打包成功，不把skipTests另算一次测试。当前运行包SHA256及PID见实施记录；实际HTTP游客7项无模型烟测已通过，业务库V65已在此次本机启动应用。
