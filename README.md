# 衣刻搭 — 门店 AI 穿搭向导

基于 Java 21、Spring Boot 3.5 和 Spring AI 的模块化单体。当前主入口是网页门店工作台：顾客通过文字、照片、语音和按钮完成选款、个性化推荐、搭配拼接、单件或整套试穿。微信 iLink 作为已有适配器保留。

架构采用 **LLM 语义规划 + 后端工作流与工具校验 + 按需专家协作**。自然语言意图由模型提出结构化计划；身份、资产、约束和任务状态由后端验证。简单任务直接执行，复杂搭配可进入搭配专家与独立评审的有限修订循环。

个人展示版本使用本机专用开关启用真实专家协作，生产配置仍保持独立准入。运行与交接见 [展示交付说明](docs/features/SHOWCASE_DELIVERY_20261005.md)。

## 核心特点

- 同用户消息按 2 秒静默、15 秒硬上限合批，图片和补充文字可进入一轮回答。
- generation 抑制旧回复；持久状态机、版本和幂等阻止迟到任务覆盖业务事实。
- MySQL 保存用户/会话/衣橱事实，Qdrant 做带 owner/source 过滤的语义召回，Redis 保存短期运行数据。
- ToolCatalog 声明 domain、risk、evidence、capability 和同步/异步方式；高置信业务路由默认收缩工具范围。
- 无真实图片/Tool evidence 时禁止模型描述图片；只有引用 ID、没有媒体内容时安全降级。
- 外部媒体统一做 SSRF、类型、大小和超时门禁；MCP 默认关闭并懒连接。
- GitHub Actions、ArchUnit、MySQL Testcontainers 和机器可读验收报告提供工程证据；测试数量与真实旅程结果以带日期的交付报告为准。

## 快速开始

要求：JDK 21、Maven 3.9+。完整展示沿用本机 MySQL、Redis、Qdrant、OSS 和模型配置；视频能力额外需要 FFmpeg。

本机 secret 放在已被 Git 忽略的 `src/main/resources/application-local.properties`，可参考 `application-local.template.properties`。不要提交真实 key、iLink session 或数据库备份。

```powershell
mvn -q verify
./scripts/start-showcase.ps1
```

本机展示地址为 http://127.0.0.1:8092/storefront/ 。通用服务默认端口为 8080，管理站按配置使用 8081。只启动一种方式，避免 IDEA 和命令行同时占用端口。

不连接微信和个人数据库的隔离健康启动见 [演示与发布清单](docs/acceptance/DEMO_AND_RELEASE_CHECKLIST.md)。

## 一条请求的主链

```text
网页文字 / 照片 / 语音转写 / 明确按钮
  -> 设备身份 / CSRF / 会话归属
  -> MySQL 请求队列 / 同会话排序
  -> 会话上下文 + 资产引用 + 偏好 + 任务检查点
  -> LLM 语义规划 / 后端工具与状态校验
  -> 向量与结构化检索 / 过滤 / 探索排序
  -> 按需 STYLIST 提案 + CRITIC 独立评审
  -> Fashion 工作流 / 拼接缓存 / 异步试穿
  -> MySQL / Qdrant / OSS / Provider
  -> 结果证据校验 / 网页回传 / 历史恢复
```

iLink 适配器另有去重、2 秒静默合批和 generation 复检；网页不需要先登录微信机器人。

## 源码结构

```text
src/main/java/com/example/ykdsummer/
├── admin/         多托管机器人实例、管理站
├── ai/            ToolCatalog、路由、模型/媒体/MCP 端口、trace、Eval policy
├── bot/           iLink 消息、批处理、媒体和发送
├── common/        安全等稳定共享能力
├── fashion/       衣橱与搭配 domain/application/persistence/tool
├── persistence/   会话、资产和 Redis 运行状态
├── reminder/      提醒、恢复和幂等调度
└── weather/...    外部业务 API 适配
```

详细源码地图见 [项目结构与源码快速地图](docs/architecture/PROJECT_STRUCTURE.md)。

## 新增 Agent Tool

不能只写一个 `@Tool` 方法。完整步骤是：

1. 在领域/application 层实现真实用例和用户范围校验；
2. 用 `@Tool` adapter 暴露最小参数；
3. 在 `AgentToolCatalog` 登记工具名、domain、risk、required evidence、capability 和 execution mode；
4. 在结构化路由中决定哪些场景开放；
5. 增加重复/漏配、required/forbidden 和黄金会话测试；
6. 高风险写操作补幂等、状态机和审计。

Catalog 漏配不会回退成“全工具可用”，而是 fail-fast/fail-closed。

## 测试

```powershell
# 默认单元、契约、架构、容器（Docker 不可用时容器项按设计 skip）
mvn -q verify

# RoutePlan 与后端能力边界的离线契约测试
mvn -q "-Dtest=LlmToolRoutePlannerTest,AgentCapabilityCompilerTest,SpringAiChatCompletionsGatewayContractTest,AgentAcceptance120FixtureTest" test
```

真实模型、个人 MySQL、Redis、Qdrant 和 OSS 探针由环境变量显式启用，不作为普通 CI 的隐式依赖。

## 文档入口

- [文档导航](docs/README.md)
- [Agent 系统根因式技术导读](docs/agent-system-root-cause-and-architecture.md)
- [项目复盘与面试指南](docs/project-review-and-interview-guide.md)
- [Java + Agent 架构审计与升级路线](docs/java-agent-architecture-audit-and-roadmap.md)
- [Agent Eval 指南](docs/development/AGENT_EVAL.md)
- [演示与发布清单](docs/acceptance/DEMO_AND_RELEASE_CHECKLIST.md)

## 重要边界

- 数据库结构由 `src/main/resources/db/migration` 下的 Flyway 版本脚本管理；跨分支合并前先核对迁移编号和内容，并在隔离数据库演练。
- 微信引用只有 `refMessageId` 时，当前 SDK 不能可靠回查历史原图。
- 离线 Agent Eval 的 100% 只代表现有 policy 数据集，不是大模型回答/审美准确率。
- 正式默认仍保持单 Agent；学习版多 Agent 的角色、权限、预算和本地验证见 [受控多 Agent 穿搭演示](docs/features/FASHION_MULTI_AGENT_DEMO.md)。
