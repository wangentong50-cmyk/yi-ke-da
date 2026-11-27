# 演示、验收与发布检查清单

## 1. 本地无外部依赖演示

### 1.1 工具链

```powershell
java -version
mvn -version
git branch --show-current
git status --short
```

要求 Java 21、Maven 3.9，分支为目标分支。不要把 `application-local.properties`、`.ilink/`、日志和真实数据加入 Git。

### 1.2 全量工程证据

```powershell
mvn -q verify
```

检查：

- failures/errors 为 0；
- Docker 可用时 `MySqlMigrationContainerTest` 17 项必须执行；不可用时应明确显示 skipped，不能声称本轮验证了容器；
- RoutePlan、后端能力边界、澄清与失败重试的离线契约测试通过；
- 真实 LLM 语义路由及微信送达需在人工验收中分别记录。

只运行路由契约测试：

```powershell
mvn -q "-Dtest=LlmToolRoutePlannerTest,AgentCapabilityCompilerTest,SpringAiChatCompletionsGatewayContractTest,AgentAcceptance120FixtureTest" test
```

### 1.3 隔离健康启动

不连接微信、不连接个人数据库、不读取 local profile，在独立 18080 端口启动：

```powershell
mvn -q -DskipTests package
$demoJar = (Resolve-Path .\target\ykd-summer-0.0.1-SNAPSHOT.jar).Path
$demoProcess = Start-Process -FilePath java -WindowStyle Hidden -PassThru -ArgumentList @(
  '-jar', $demoJar,
  '--server.port=18080',
  '--spring.profiles.active=acceptance',
  '--ilink.enabled=false',
  '--app.persistence.enabled=false',
  '--app.admin.enabled=false'
)
Invoke-RestMethod http://127.0.0.1:18080/actuator/health
Stop-Process -Id $demoProcess.Id
```

只停止 `$demoProcess.Id`，不要按名称批量结束所有 Java 进程。

## 2. 微信真机演示脚本

真机前确认只运行一个目标分支进程，8080 不被旧实例占用。推荐演示顺序：

| 步骤 | 用户输入 | 期望行为 | 重点讲解 |
| --- | --- | --- | --- |
| 1 | “你好，今天杭州适合穿什么” | 正常文本/天气回复 | 普通 Agent Tool Calling |
| 2 | 连发一张衣物图 + “提取里面的裤子” | 一轮综合回复，不出现两条冲突消息 | 2s/15s batch + generation |
| 3 | 选择裤子并提交抠图 | 候选进入任务，不直接入正式衣橱 | 持久状态机 |
| 4 | 要求“深色一点”，再生成一版 | 显示第 N 版，保留源版本 | 版本身份/幂等 |
| 5 | 明确“确认第 2 版加入衣橱” | 只确认指定版本 | 不让模糊“原版/最新版”猜测 |
| 6 | “给这条裤子从我的衣柜配上衣” | 个人来源搭配 + 真实图片 | owner/source 约束 |
| 7 | “改从外部候选换三件上衣” | 固定个人裤子，外部找上衣 | 跨来源 route |
| 8 | “看看我的衣柜”并连续下一批 | 每页最多 4 张、最多 5 页/20 件 | 分页状态 |
| 9 | 引用一张真正带嵌套图片的消息提问 | 能取得真实媒体时分析 | 引用 evidence |
| 10 | 仅有 refMessageId 的历史引用 | 明确要求重发，不猜图片 | SDK 能力边界 |

### 2.1 批处理专项

在机器人尚未回复时快速发送：

```text
消息 1：帮我搭一套
消息 2：夏天穿
消息 3：裤子要深色
```

期望：同一输入批次只得到一个综合回答；若第一批已封口/进入处理，后续输入进入下一轮并使旧 generation 结果不发送。不要承诺物理取消上游请求。

### 2.2 版本与迟到任务专项

- 连续对同一源版本点击/发送提交，不得产生重复业务版本；
- 取消候选后，即使旧 worker 晚到成功，也不得恢复候选；
- 说“确认原版”或“确认第 2 版”必须按明确版本执行；
- 只说“提交这个”且存在多个版本时，应澄清而非擅自选最新版。

### 2.3 提醒恢复专项

仅在测试实例执行：创建一次未来提醒，正常停止/重启应用，确认同一 delivery 不被 scheduler 和 recovery 各发送一次。不要用生产用户做破坏性测试。

### 2.4 阶段三、四：临时衣物到真人试穿

在专用测试微信用户和测试实例执行，确保公共候选库、MySQL、图片存储和人物试衣模板均可用：

1. 发送一张上衣或下装原图，要求 Agent 识别并搜索另一搭配部位；检查候选回复带有当前选择会话 ID、稳定序号和图片版本。
2. 选择候选后再发送上轮过期会话里的序号；系统应要求重新选择，且当前候选页仍可继续选择。
3. 按当前会话 ID 选中候选并生成搭配板；核对临时上传衣物和公共候选的源像素都保留，图片仅被等比例缩放和排版，没有把 cutout/白底图冒充原图。
4. 重启应用后继续查询同一会话，再选择另一个候选；选择顺序、锚点图片版本和当前选项应从 MySQL 恢复，过期会话不得恢复。
5. 只有先保存并启用人物模板、锁定当前候选，再明确请求“用这个模板试穿这套衣服”时才提交试穿。确认回复先给任务状态，之后能查询同一任务并收到审核通过的结果图。
6. 在同一任务运行期间重复提交或重启后重试同一会话；应复用同一任务，不新增重复图片任务，不覆盖用户当前上传，也不把公共候选写进个人衣橱。
7. 使用另一微信用户发送相同序号/会话 ID；不得看到、选择或试穿原用户的临时衣物和候选。

记录测试微信用户、bot instance、消息时间、选择会话 ID、任务 ID、最终图片送达状态和失败重试结果；截图与日志避免包含密钥、完整用户标识或图片签名 URL。

## 3. 发布前配置

- [ ] `prod` profile 能通过 `ProductionSecretValidator`，没有 `not-configured`/示例 URL。
- [ ] `/api/**` 若要非本机访问，已增加正式认证与可信代理；否则保持 localhost-only。
- [ ] Admin 仍绑定 127.0.0.1 或处于受控反向代理后。
- [ ] MCP 不使用则保持关闭；使用时 base URL、deadline 和服务端权限已审核。
- [ ] 远程媒体出网有 allowlist/egress 策略，不能只依赖应用层 DNS 检查。
- [ ] Redis 只保存短期运行数据，key 不包含原始用户 ID。
- [ ] 日志和 metric 不记录消息正文、secret、完整 userId、图片 URL token。
- [ ] 外部 API timeout、重试和降级已按幂等性核对。

## 4. 数据库发布

当前 schema 为 V44。任何 V45+：

1. 用数据库原生工具把真实 V44 备份到 Git ignored 的安全位置；
2. 在副本演练 V44 -> 新版本，不只验证空库；
3. 检查行数、外键、owner、候选/任务状态和索引；
4. 验证应用新旧版本的滚动兼容范围；
5. 准备恢复步骤和最大可接受停机时间。

禁止直接合并 dev 同名 V18～V23 migration。版本号相同但 SQL 含义不同，Flyway 不会替你解决业务冲突。

## 5. Git/CI 发布门禁

```powershell
git diff --check
git status --short
git log --oneline -n 10
```

- [ ] 只包含本次范围文件，用户已有未跟踪文件没有被误提交。
- [ ] 没有 `.env`、local properties、token、日志、图片数据和数据库 dump。
- [ ] GitHub Actions 在目标 commit 上绿色。
- [ ] Surefire/Failsafe 与 Agent Eval artifact 可下载。
- [ ] PR 说明列出数据库变化、配置变化、能力边界和真实 skipped 项。

## 6. 回滚原则

- 应用代码：回到上一已验证 jar/commit；不要用 `git reset --hard` 清理开发者工作区。
- 数据库：优先使用前向兼容 migration；只有演练过的备份恢复才可作为灾难回滚。
- MCP/多 Agent/新 provider：feature 默认关闭，先关闭能力再排查。
- 外部图片/模型故障：降级文字说明或要求重试，不把内部异常和 Agent 循环上限发给用户。
- 旧 generation：即使旧调用完成也不得发送；已发生的业务写入按幂等/状态审计处理。

## 7. 当前发布边界

- 当前正式路径是单 Agent，不要在演示或简历声称多 Agent 已上线。
- 微信历史引用只有 refMessageId 时仍不能可靠回查原图。
- 离线 Agent Eval 的 100% 是 policy 数据集，不是审美/回答端到端准确率。
- Docker 停止时本地容器测试会 skipped；Phase 14 有真实 MySQL 8.4 3/3 证据，最终 CI 仍应真执行。
