# 测试、CI 与架构门禁

本项目把验证分成三层，避免“开发机上能跑”等同于“代码可靠”，也避免默认测试偷偷连接个人数据库或付费模型。

## 1. 默认单元与契约测试

```powershell
mvn test
```

这一层覆盖领域规则、路由、Tool callback、消息批处理、generation、异步任务和协议转换。它不得要求个人 API Key、MySQL 密码、Qdrant 或微信连接。

## 2. Testcontainers 基础设施测试

`MySqlMigrationContainerTest` 使用 MySQL 8.4 临时容器：

- 从空 schema 依次执行 V1～V44；
- 断言最终 Flyway 版本为 44；
- 断言用户、会话、Outbox、衣橱、候选、任务、提醒等关键表存在；
- 断言候选删除会级联删除临时抠图任务。

Docker 可用时，它会随 `mvn test`/`mvn verify` 自动执行；Docker 不可用时按 JUnit skipped 记录，不会让纯 Java 开发环境错误失败。

只运行工程门禁：

```powershell
mvn "-Dtest=ModularArchitectureTest,MySqlMigrationContainerTest" test
```

Testcontainers 每次使用临时数据库并在 JVM 结束时清理，不读写本机 `ykd_summer` 数据。

## 3. 外部 Live Probe

文件名带 `LiveTest`/`LiveProbeTest` 的测试用于真实 Redis、Qdrant、OSS、模型 API 或业务数据验证。它们通过环境变量显式启用，默认构建会跳过。

Live Probe 不能成为普通 PR 的必需条件，因为它们可能依赖：

- 个人凭证或付费 API；
- 不稳定网络；
- 真实数据集；
- 人工审阅输出。

需要上线或发布时，应在受控环境单独执行相应 probe，并保存评测报告。

## 4. Agent 离线质量门禁

`LlmToolRoutePlannerTest`、`AgentCapabilityCompilerTest`、`SpringAiChatCompletionsGatewayContractTest` 和 `AgentAcceptance120FixtureTest` 验证结构化计划解析、后端授权、澄清与失败重试，以及离线业务场景。这些测试不调用付费模型。真实语义命中率与微信送达仍需单独验收，详见 [Agent Eval 指南](AGENT_EVAL.md)。

## 5. ArchUnit 模块边界

`ModularArchitectureTest` 当前保护三条已经真实成立的边界：

1. `fashion.domain` 只保存纯 Java 事实和策略，不依赖 Spring、AI、渠道或持久化实现。
2. `fashion.application` 不反向依赖 `admin`、`bot` 或 `fashion.tool` 入口层。
3. 状态机不依赖 Spring，保证转换可确定性单测。

当前 application 仍直接使用部分 Spring AI、图片服务和持久化类型，因此测试没有假装六边形迁移已经完成。后续每引入一个 Port，再逐步收紧规则。

## 6. CI

GitHub Actions 对 `main`、`master`、`dev`、`wangentong`、`codex/**` 和所有 Pull Request 执行：

```powershell
mvn -B --no-transfer-progress verify
```

失败时上传 Surefire/Failsafe 报告。Docker 可用的 CI 环境应实际执行 MySQL 容器测试。

## 7. 数据库版本规则

- current 的最新 migration 是 V44。
- 不允许直接合并 dev 的同名 V18～V23 migration。
- 下一个 V45 变更前，必须对真实本地数据库做私密、忽略版本控制的备份，并在副本上演练 V44 -> V45。
- Migration 测试通过只证明空库可重建，不等于真实历史数据升级已经验证。

## 8. 当前验证基线

2026-08-13 历史本地验证结果：

- `mvn verify`：832 tests，0 failures，0 errors，98 skipped；
- Agent Eval：14 个黄金会话、6 个证据检查，route/tool/task 为 100%，evidence violation 为 0，P95 约 0.32ms；
- ArchUnit：3/3 实际执行；
- MySQL Testcontainers：3/3 实际执行，空库成功到 V29；
- Flyway：空 MySQL 8.4 成功执行 29 个 migration，到达 V29；
- `git diff --check`：通过。

2026-09-26 本轮验收结果：

- `OSS_LIVE_TEST=true mvn clean verify`：1285 tests，0 failures，0 errors，95 skipped（1190 项实际执行并通过）；
- MySQL 8.4 Testcontainers：16 项实际执行，成功从空库应用 V1～V43；
- OSS live probes：图片和文档真实写入、读取、版本恢复及测试对象清理均通过；
- `ILinkApplicationContextTest`：7 项通过；应用可在禁用 iLink 时完成 Spring 上下文启动；
- Maven Spring Boot 可执行 JAR 打包成功；`git diff --check` 通过。

上述 95 项 skipped 是默认 opt-in 的外部服务、真实数据集或人工验收探针；它们不在 2026-09-26 本轮通过范围内。真实 LLM 供应商调用、微信真机送达、生产 MySQL 数据副本升级/恢复演练和 crash/UNKNOWN 运维对账仍需单独验收。

2026-09-27 阶段三、四收尾验证：

- `OSS_LIVE_TEST=true mvn -s C:\Users\14987\.m2\settings.xml -o clean verify`：1292 tests，0 failures，0 errors，96 skipped；Spring Boot JAR 打包成功；
- MySQL 8.4 Testcontainers：17 项实际执行，空库成功应用 V1～V44；
- OSS 图片和文档 live probe：真实写入、读取均通过；
- 临时衣物 MySQL 会话持久化、阶段四原图拼接、明确授权试穿、重启恢复和任务复用门控的自动测试通过；
- 真实微信消息往返未验收：本机项目服务未运行，iLink 默认关闭，需要按真机验收脚本单独确认。

96 项 skipped 是默认 opt-in 的实时模型、向量服务、外部 API、业务数据集和本地数据库集成探针，不计为通过。Full clean verify 通过不代表真实微信端到端或生产历史数据库升级已通过。

Flyway 当前会提示其已测试的 MySQL 上限低于 8.4。现有 migration 已经实测通过，但依赖升级兼容性仍应作为后续治理项。
