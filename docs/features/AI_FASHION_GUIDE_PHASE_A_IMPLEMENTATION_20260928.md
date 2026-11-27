# AI 穿搭向导：实现与发布就绪状态

更新日期：2026-09-29。本文覆盖阶段 A–D 已进入代码的能力、可靠性门禁和单店人工验收边界。它不代表已经部署到公网或完成门店试点。

## 已实现

### 网页业务入口与 Agent

- `/storefront/` 提供游客/会员入口、挑上衣、挑下装、以上衣找下装、以下装找上衣；支持图片拖放、文字、浏览器在线语音转写、候选卡片点击、搭配板和试穿动作。
- Web 与 iLink 共用 Agent 与服装领域服务；iLink 默认关闭，不是 Storefront 必需依赖。
- 自然语言工具路由由 LLM 输出结构化 RoutePlan；旧 `FashionToolRouteSelector`、来源关键词澄清工具、关键词在线评测和相关生产死链已清理。能力目录/编译器只按工具元数据、身份、证据、状态、风险和权限决定能否执行，不解析用户措辞。
- RoutePlan 生成不可用时，在请求预算内重试一次；仍失败就不开工具，回复可继续对话的提示。没有关键词回退。用户可以在同一会话重试，历史与任务状态不会被清空。
- 候选选择是结构化 Web action；Agent 仍可用自然语言解释和规划下一步。服装识别、目录/临时衣物检索、搭配板、人物模板和试穿复用现有领域服务。

### 身份、任务与持久化

- MySQL/Flyway V49–V54 建立门店设备、游客/会员会话、Journey、偏好、Web 时间线、照片草稿、持久操作、媒体清理标记与照片同意表。
- 浏览器仅持有 HttpOnly token；数据库保存哈希。每个请求由当前设备/会话推导用户作用域，不能由客户端传 userId。
- V50–V52 对消息、候选动作、Workflow 操作按 UUID 幂等；Journey 内 FIFO；持久租约与有界 Worker 限制并发。超时且结果不确定的操作标为 UNKNOWN，不自动重放可能有副作用的生图/写入。
- 图片原件、候选/生成图片保存到配置的资产存储；生产门禁要求 OSS。MySQL 存放所有权、状态、授权、版本和资产引用；Qdrant 是可重建的召回索引，不作为图片存储。
- V51 把纯图片与等待补文字窗口写入 MySQL/资产存储；服务重启后可恢复草稿，补充文字仍作为同一轮多模态请求。
- V53 按配置的保留期删除 Storefront 媒体与聊天内容，保留最小 Journey 审计状态。生产可靠性门禁要求自动清理开启。

### 照片处理授权

- V54 以 Journey + 告知版本保存授权和原文快照。前端在用户上传/拖放照片时展示告知和勾选；恢复会话不会自动弹框。
- `/messages` 与 `/photo-drafts` 后端重复校验授权；未同意返回 `428 PHOTO_CONSENT_REQUIRED`，不会把图片排入 Agent 队列。
- 生产启动拒绝 LOCAL-TEST 默认告知。部署方必须通过环境变量提供经业务/合规核阅的版本和说明，准确描述实际模型服务商、处理目的/区域、保留期和撤回方式。

## 自动化与联调证据

- 已有本机浏览器 E2E 覆盖候选推荐与点击、互补搜索、搭配板图片生成与回显、刷新恢复、图片与后续文字合并、缺少人物全身照时追问。
- 以前的 OSS live probe 已验证图片和文档真实 put/get/delete；临时随机对象在测试结束时清理。
- 当前轮 RoutePlan/Storefront/生产门禁相关定向测试：53 tests，0 failures/errors。
- 当前轮 MySQL 8.4 Testcontainers：29 tests，空库迁移到 V54；授权表/字段、Journey 隔离、告知版本和 grant/revoke 均通过。
- 最终干净全量 `mvn clean test`：1358 tests，0 failures、0 errors、99 skipped，BUILD SUCCESS；跳过项为要求真实外部服务/凭据的 live 用例。
- MySQL 8.4 Testcontainers 从空库通过 V1–V54；定向 RoutePlan/Storefront/生产门禁 53 tests 通过。
- JavaScript 语法检查、`git diff --check`、照片告知 Unicode 属性解码检查通过。最终网页和健康检查均 HTTP 200。
- 本轮桌面浏览器自动化接口连续超时，因此未重新录制授权弹窗的可视点击证据；当前测试台已运行，供人工验收。
- 最终发布包不包含 `application-local.properties`（检查为 0 份），安全模板保留 1 份；本机启动脚本从包外加载忽略配置。

## 本机人工验收

1. 在忽略文件 `src/main/resources/application-local.properties` 中配置本地 MySQL、模型服务和 OSS。不要把 Secret 写进仓库或聊天日志。
2. 首次运行可通过环境变量设置随机设备激活码；已预置本地设备时 `scripts/start-storefront.ps1` 会复用设备而不轮换密钥。
3. 启动 `scripts/start-storefront.ps1`，浏览器访问 `http://127.0.0.1:8092/storefront/`。
4. 依次验收游客开始、纯文字推荐、候选卡点击、互补搜索、拖放照片、照片授权、图文同轮、搭配板和“缺少全身照先追问”。试穿真实质量需另传本人或获授权的清晰全身照。

## 公开生产部署前的硬门槛

- 配置正式 MySQL、OSS、LLM endpoint/API key 和足够额度；此次历史回放中模型服务曾返回 `401 额度不足`，当前生产凭据/额度必须由部署方确认。该限制不影响离线自动化测试。
- 设置 `app.production-reliability.required=true`、`STOREFRONT_ENABLED=true`、`STOREFRONT_RETENTION_ENABLED=true`，并配置 `STOREFRONT_SECURE_COOKIE=true`、32 字符以上随机设备激活码、非默认门店与设备 ID、正式照片告知版本/正文。
- 在 TLS 反向代理和实际门店网络下验证 cookie、安全头、限流、备份/恢复、监控/告警、任务 UNKNOWN 运维流程和设备吊销；这些依赖真实生产基础设施，不能由本机测试替代。
- 由业务/合规负责人核阅照片告知文本；人物试穿与会员数据的门店现场验收由用户执行。
- ERP/库存、商品价格和购买链接、微信小程序会员绑定、摄像头采集不在当前首批代码范围。当前候选仅基于导入图片/描述，不应显示实时库存或可购买承诺。

因此，当前版本可供本机人工验收，并具备单店服务的可靠性代码基础；网页目前运行于 `http://127.0.0.1:8092/storefront/`。公网上线部署仍须满足上述环境、政策和现场门槛。MySQL 8.4 的实测迁移通过，但 Flyway 当前版本仍会提示其官方已验证范围止于 MySQL 8.1，生产升级前应纳入兼容性评估。
