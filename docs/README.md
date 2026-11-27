# 项目文档导航

按下面顺序阅读即可，不需要一次看完所有资料。

| 你想做什么 | 先看哪里 |
| --- | --- |
| 第一次运行项目 | [入门运行指南](getting-started/ILINK_GUIDE.md) |
| 看懂代码从哪里启动、消息怎样流转 | [代码导读](getting-started/ILINK_CODE_WALKTHROUGH.md) → [完整时序图](architecture/ILINK_PROJECT_SEQUENCE_GUIDE.md) |
| 系统学习 Agent、动态路由、状态机、用户隔离、RAG 与历史 Bug | [Agent 系统根因式技术导读](agent-system-root-cause-and-architecture.md) |
| 查看 2026-08-13 全仓 Bug 审计、修复证据与剩余边界 | [全仓 Bug 审计与稳定性报告](full-project-bug-audit-2026-08-13.md) |
| 比较当前线与远程 dev，并选择 Java + Agent 架构升级路线 | [Java + Agent 架构审计与升级路线](java-agent-architecture-audit-and-roadmap.md) |
| 理解 52 个工具怎样注册、分级并被动态路由 | [Agent ToolCatalog 与结构化路由](architecture/AGENT_TOOL_CATALOG.md) |
| 理解 batchId、generation、traceId、逻辑中断与工具状态 | [Agent TurnContext 与执行追踪](architecture/AGENT_TURN_CONTEXT_AND_TRACING.md) |
| 理解外部端口、MCP 懒连接、SSRF 与生产安全门禁 | [外部端口、MCP 与安全边界](architecture/EXTERNAL_PORTS_MCP_AND_SECURITY.md) |
| 运行 Agent 离线评测并理解五项质量指标 | [Agent Eval 指南](development/AGENT_EVAL.md) |
| 理解为什么当前不盲目引入多 Agent，以及未来准入标准 | [多 Agent 评测准入 ADR](decisions/ADR-001-EVALUATION-GATED-MULTI-AGENT.md) |
| 学习版受控多 Agent 穿搭主链路、开关与本地验证 | [受控多 Agent 穿搭演示](features/FASHION_MULTI_AGENT_DEMO.md) |
| 面试前系统复盘、准备追问和简历表述 | [项目复盘与面试指南](project-review-and-interview-guide.md) |
| 真机演示、发布配置、数据库和回滚验收 | [演示与发布清单](acceptance/DEMO_AND_RELEASE_CHECKLIST.md) |
| 了解每个包和扩展点 | [项目结构说明](architecture/PROJECT_STRUCTURE.md) |
| 开发视频理解功能 | [视频分析指南](features/ILINK_VIDEO_ANALYSIS_GUIDE.md) |
| 复刻或迁移 iLink AI 机器人 | [AI 复刻任务书](features/ILINK_AI_REPLICATION_GUIDE.md) |
| 学 Git、分支和合并 | [Git 协作指南](development/GIT_GUIDE.md) |
| 运行测试、容器验证和架构门禁 | [测试与 CI 指南](development/TESTING.md) |
| 查看历史方案或分支整合决策 | [历史资料](history/) |

目录说明：

- `getting-started/`：如何启动和读代码。
- `architecture/`：项目结构、模块边界和时序。
- `features/`：某一项具体能力的实现说明。
- `development/`：开发协作工具说明。
- `history/`：保留决策记录，不是日常开发的第一阅读入口。
