# 全仓 Bug 审计与稳定性报告（2026-08-13）

## 1. 结论

本轮审计覆盖当前 `codex/route-b-foundation` 分支的配置启动、iLink 消息并发、Agent 路由与 Tool Calling、用户资产隔离、工作区文件安全、衣橱状态与 MySQL 并发、缓存生命周期和测试基础设施。

最终确认并修复了 12 组可复现问题。其中优先级最高的不是“模型回答不好”，而是三类传统后端问题：

1. `String.hashCode()` 作为用户资产目录，理论上和实际上都会碰撞，可能跨用户读到同一命名空间。
2. 工作区文件服务缺少严格根目录和配额执行，调用者可以越过预期的 session 子目录。
3. 真实 MySQL 集成测试直接使用日常数据库，全局提醒领取 SQL 会读到甚至改变真实提醒状态。

Agent 侧最重要的修复是：空工具白名单从 fail-open 改为 fail-closed、衣橱路由拆成“首次采集”和“草稿复核”两个能力、旧 generation 不能再借用新票号发送、相同抠图重试在数据库锁内复用同一活动任务。

审计后的验证证据：

- 默认全量 `mvn verify`：832 tests、0 failures、0 errors、98 skipped；
- 真实 MySQL 仓储联跑：27 tests、0 failures、0 errors、0 skipped；
- Agent Golden Eval：route accuracy 1.0、tool precision 1.0、task success 1.0、evidence violation 0；
- 隔离启动：18080 `/actuator/health` 返回 `UP`，随后精确停止，端口无遗留；
- `git diff --check`：通过。

## 2. 审计方法

这次没有把静态扫描结果直接等同于 Bug。判断流程是：

```mermaid
flowchart LR
    A["编译、测试、SpotBugs、PMD"] --> B["源码调用链复核"]
    B --> C["构造最小反例"]
    C --> D["先得到失败测试"]
    D --> E["最小修复"]
    E --> F["定向回归"]
    F --> G["全量测试、真实 MySQL、隔离启动"]
```

采用这个方法的原因是：SpotBugs 共报告 576 项，其中 401 项是 record/list 的可变对象暴露；PMD 报告 81 项，多数是未使用变量、导入或硬编码回环地址提示。它们适合发现线索，但不能证明线上一定会错。只有能从源码路径、失败测试、数据库并发或真实启动复现的问题才进入本轮生产修复。

## 3. 已修复问题

### 3.1 iLink 默认意外联网

现象：注释和部署契约都要求 iLink 显式开启，基础配置却把默认值设成 `true`。没有配置环境变量时，开发或测试进程可能直接尝试连接微信。

根因：配置默认值与安全契约不一致。

修复：`ilink.enabled=${ILINK_ENABLED:false}`，并增加默认配置契约测试。真实运行必须显式给 `ILINK_ENABLED=true`。

价值：这是安全默认值（secure by default），避免“启动单测等于连接外部账号”。

### 3.2 资产用户目录发生 32 位哈希碰撞

现象：图片和文档的本地/OSS 存储都用 `externalUserId.hashCode()` 生成用户前缀。Java 字符串 `Aa` 与 `BB` 的 `hashCode()` 相同，测试可以稳定复现两个用户落到同一路径。

根因：32 位散列只能用于哈希表定位，不能作为安全命名空间或租户身份。

修复：新增 `OpaqueUserKey`，对非空用户 ID 计算完整 SHA-256 十六进制值；本地图片、OSS 图片、本地文档和 OSS 文档统一使用这一键。

迁移边界：旧的 hash 前缀没有足够 owner 证据，不能自动猜测归属后搬迁。新写入立即使用强键；历史对象若要迁移，必须从 MySQL 资产 owner 元数据生成清单后执行。

### 3.3 工作区路径越界、session 碰撞和配额未执行

现象：`FileStorageService` 的公共读写入口可以接收不安全路径；session ID 会被静默替换字符，两个不同原值可能落到同一目录；配置的 500 MiB 会话配额没有真正校验。

根因：路径“清洗”替代了输入验证，而且根目录约束没有放在统一入口执行。

修复：

- 用户目录改用 `OpaqueUserKey`；
- session ID 必须匹配 `[A-Za-z0-9_-]{1,128}`，不再静默改名；
- 规范化后的路径必须处于 workspace root 下；
- 只允许直接文件名，不允许子路径穿越；
- 在分段锁内计算 session 总量，覆盖同名文件时扣除旧文件大小；
- 目录与普通文件冲突不再吞掉异常。

这部分是典型 Java 后端亮点：输入校验、路径规范化、租户隔离、并发配额必须在同一个可信边界内完成。

### 3.4 会话终态内存泄漏和 generation 借号竞态

现象一：`ConversationTurnStateMachine` 把 `COMPLETED`、`FAILED` 等终态一直留在 Map 中，用户越多，进程内状态越大。

修复一：终态转换原子返回最终 snapshot，同时从内部 Map 删除。

现象二：批处理回调开始执行时重新读取“当前 generation”。如果用户已经发了下一轮消息，旧批次可能拿到新票号，被误认为最新任务。

修复二：提交批次时捕获 generation，异步任务始终携带自己的票号；模型返回和发送闭包都检查该票号是否仍是当前值。

必须准确理解：generation 是逻辑作废票，不保证强杀已经发出的模型 HTTP 请求，也不会回滚已执行的数据库写入。持久副作用仍靠状态机、版本和幂等条件保护。

### 3.5 多个长期 Map 无容量上限

现象：图片/文档 current 版本、已发送候选绑定和用户 TTS 音色都使用无限增长 Map。长时间运行、用户不断变化时会持续占用堆。

修复：

- 可从持久化或文件层恢复的资产 current cache：最多 10,000 项，访问后 2 小时过期；
- 已发送候选绑定：最多 20,000 项，写入后 30 分钟过期；
- TTS 音色：最多 20,000 用户，保持进程生命周期语义，只做容量淘汰。

同时修复 TTS 双构造器造成的 Spring 注入歧义，生产构造器显式 `@Autowired`。

### 3.6 衣橱抠图重试并发不幂等

现象：两个线程同时对相同候选、相同原图和相同 instruction 发起 retry，会各自看到相同 attempt 基线并创建两条活动任务。数据库唯一键只能在更晚阶段报底层冲突，不能给用户稳定语义。

根因：读取候选、检查活动任务和新增 retry 不在同一行锁事务中。

修复：

1. 使用 `SELECT ... FOR UPDATE` 锁定候选；
2. 批量候选按固定顺序预加锁，避免锁顺序死锁；
3. 查找最新 `PENDING/PROCESSING` 任务；
4. 来源与规范化 instruction 相同则返回已有 task；
5. 存在不同活动任务则返回明确业务冲突；
6. 没有活动任务才创建下一 attempt。

真实 MySQL 双线程测试先红后绿，最终断言两个调用返回同一 task ID。

### 3.7 衣橱工具路由过宽与后续工具缺失

现象：最初的 intake capability 缺少确认、编辑、重试、版本列表和预览；直接把这些工具全部加入又导致首次“提取衣服”拿到 13 个工具，Golden Eval tool precision 降到 0.75。

根因：把同一业务生命周期的不同阶段当成一个静态工具包。

修复：拆成两个子能力：

- `WARDROBE_CAPTURE`：图片分析、候选选择、首次抠图；
- `WARDROBE_DRAFT_REVIEW`：状态查询、取消、标签、确认、编辑、重试、版本列表和预览。

路由依据不仅是关键词，还读取当前媒体、意图、目标实体和 MySQL 候选状态。`PENDING_SELECTION` 走 capture；`CUTOUT_SUBMITTED`、`AWAITING_FINAL_CONFIRMATION`、`FAILED` 的继续操作走 review。

结果：工具完整性恢复，同时 Golden Eval 的 route、precision、task success 均回到 1.0。

### 3.8 空工具白名单 fail-open

现象：执行层在 `allowedToolNames` 为空时跳过授权检查。如果上游路由意外给出空集合，而模型仍生成 Tool Call，调用可能继续执行。

根因：把“没有配置限制”错误解释为“允许全部”。对于动态授权系统，空集合应表示本轮不允许调用任何工具。

修复：空白名单拒绝全部模型 Tool Call，向模型返回受控纠正信息，且不调用 Tool delegate。

这是项目中很适合面试展开的一点：路由白名单不是提示词建议，而是执行层强制授权。

### 3.9 修正审计接受 JSON null

现象：修正事实回放接收 JSON `null` 或非对象 payload，后续审计内容不完整。

修复：`FashionReferenceEffectiveFactReplay.auditValuesFrom` 对 null、JSON null 和非 object 统一抛出 `IllegalArgumentException`。视觉分析器遇到模型返回 JSON null 的路径经过测试确认已有安全降级，不做无依据修改。

### 3.10 真实 MySQL 集成测试污染日常数据库

现象：Reminder 集成测试虽然删除自己创建的用户数据，但 `claimDueDeliveries` 是全局领取。测试连接日常 `ykd_summer` 时，会先领取真实用户已到期提醒，使断言从 1 条变成 2 条，还可能改变真实提醒状态。

根因：测试数据 cleanup 不能替代数据库级隔离，特别是生产查询本来就是跨用户 worker 查询。

修复：新增 `IsolatedMySqlTestDatabase`：

- 每个测试创建格式严格校验的随机 `ykd_it_<20 hex>` schema；
- 在临时 schema 执行 V1～V29 Flyway；
- 测试结束先关闭连接池，再只删除该随机 schema；
- schema 名先过白名单，避免动态 DDL 注入；
- 保留 JDBC URL 参数，不输出密码。

Reminder 与综合 Persistence 测试已迁移到临时库。应用上下文 MySQL 测试也通过 `DynamicPropertySource` 指向临时库，并显式关闭 Reminder 和 Qdrant。

### 3.11 测试上下文意外继承 Qdrant 环境开关

现象：`FashionPersistenceApplicationContextTest` 只声明 MySQL 集成门禁，但机器环境中的 `FASHION_SEMANTIC_ENABLED=true` 会让它连接 `127.0.0.1:6334`，Qdrant 没启动便报错。

根因：集成测试没有显式声明自己不需要的外部能力。

修复：该测试明确设置 `app.fashion.semantic.enabled=false` 和 `app.reminder.enabled=false`；测试目标收窄为“持久化 Fashion Tool 链”，语义 Tool 继续由独立 Qdrant Live Probe 覆盖。

### 3.12 持久化关闭但 Fashion 可选开关打开时无法启动

现象：本地 profile 开启了 reference/semantic；命令行只关闭 `app.persistence.enabled` 时，`FashionReferenceService`、semantic service 或 shadow vector factory 仍尝试创建，却找不到 Repository/Qdrant Bean，Spring Context 启动失败。

根因：可选特性的条件只检查了自己的 feature flag，没有声明基础依赖 `app.persistence.enabled`。

修复：所有依赖 MySQL 的 reference/semantic 服务同时要求 persistence 开启；`FashionReferenceTools` 改为在实际 `FashionReferenceService` Bean 存在时创建。新增配置矩阵测试，故意设置 reference=true、semantic=true、persistence=false，验证应用仍能离线启动且不会创建这些 Bean。

## 4. 为什么这些修复比“继续堆提示词”更重要

LLM 只能影响规划质量，不能天然解决：

- 两个用户是否落到同一文件路径；
- 两个线程是否重复创建任务；
- 一个旧回答是否越过新回答发出去；
- 空白名单是否仍能执行工具；
- 测试是否领取了真实提醒；
- 配置组合是否能启动。

这些必须由 Java 代码、事务、状态机、权限门禁和测试环境控制。项目从 Demo 走向可讲的 Agent 工程，核心不是“用了多少模型”，而是“不可靠模型被放进了多少层可证明的边界”。

## 5. 本轮没有盲目修改的告警

### 5.1 record/list 暴露

SpotBugs 大量告警来自 record 返回 List、byte[] 或 Map。全面 defensive copy 会制造大量分配并改变现有 API 语义。本轮只在存在用户隔离、并发写或可复现篡改路径时修改，没有为了让报告归零而机械复制全部 DTO。

### 5.2 iLink 会话锁与 JDBC 资源

部分同步和资源告警经调用链检查后属于框架托管或已有 finally/try-with-resources 的误报，不作代码扰动。

### 5.3 `requiredEvidence` 不是统一执行前门禁

当前 `AgentToolCatalog.requiredEvidence` 主要用于路由、trace 和 Eval；真正的写保护分散在用户 scope repository、状态机、版本条件和响应 Evidence Guard。这个设计目前安全，但“元数据自动变成统一执行策略”仍是后续可提升点。

## 6. 仍然存在的明确边界

这些不是本轮遗漏，而是需要额外产品、协议或部署决策：

1. iLink 只有 `refMessageId`、没有嵌套图片 bytes 时，当前 SDK 无法反查历史原图，系统必须让用户重发，不能猜。
2. generation 只能丢弃旧回复，不能保证供应商停止计算或退还 token。
3. 历史 `hashCode` 资产没有 owner 证据时不能自动迁移，需离线清单和可回滚迁移。
4. 默认测试不调用微信、模型、Qdrant、OSS 等付费或外部系统；这些由独立环境变量门禁的 Live Probe 验证。
5. 部分启动恢复和内存 generation 面向单应用实例。若未来水平扩容，需要 Redis/数据库 lease、worker owner 与 fencing token，而不是简单多启动一个 JVM。
6. 当前仍是单 Agent + 结构化路由 + 有界 Tool Loop；多 Agent 只有在同口径 A/B 评测证明质量收益覆盖延迟和成本后才准入。

## 7. 验证清单

### 7.1 默认回归

```powershell
mvn -q verify
```

本轮结果：832 tests、0 failures、0 errors、98 skipped。Maven 退出码为 0；外部 Live Probe 的 skipped 是设计门禁，不代表失败。

### 7.2 真实 MySQL 仓储联跑

```powershell
$env:PERSISTENCE_INTEGRATION = 'true'
$env:PERSISTENCE_PASSWORD = '<仅在本机环境设置，不提交>'
mvn -q '-Dtest=IsolatedMySqlTestDatabaseTest,PersistenceStoreIntegrationTest,ReminderRepositoryIntegrationTest,FashionCoreRepositoryIntegrationTest,FashionCatalogRepositoryIntegrationTest,FashionReferenceRepositoryIntegrationTest,OutfitRecommendationRepositoryIntegrationTest,WardrobeRecommendationIdentityAuditLiveProbeTest,FashionPersistenceApplicationContextTest' test
```

本轮结果：27 tests、0 failures、0 errors、0 skipped。临时测试 schema 在结束时删除，日常 `ykd_summer` 不参与 Reminder 全局领取测试。

### 7.3 配置矩阵

`ILinkApplicationContextTest` 故意使用以下矛盾组合：

```properties
ilink.enabled=false
app.persistence.enabled=false
app.fashion.reference.enabled=true
app.fashion.semantic.enabled=true
```

验收目标是应用能够启动，但所有依赖 MySQL 的 Fashion reference/semantic Bean 不存在，也不连接微信、MySQL 或 Qdrant。

### 7.4 隔离启动

隔离 smoke 使用独立 profile、18080 端口、iLink/持久化/提醒关闭。`/actuator/health` 已得到 `UP`，随后只停止该次 PID，并确认 18080 无监听残留。

## 8. 面试时最值得讲的五个案例

### 案例一：多租户哈希碰撞

一句话：我发现系统把 Java 32 位 `hashCode` 当用户目录，使用 `Aa`/`BB` 构造真实碰撞，先写红测，再统一换成 SHA-256 opaque key，并明确历史数据不能无证据迁移。

面试官可能追问：为什么不用 UUID？为什么 SHA-256 不是密码哈希？如何迁移旧数据？OSS object key 是否也要改？

### 案例二：数据库并发幂等

一句话：唯一键只能让一个请求报错，不能提供业务幂等；我把 candidate 行锁、活动任务检查和 task 创建放到同一事务，相同 retry 返回同一个 task，不同 retry 给明确冲突。

面试官可能追问：隔离级别、死锁、锁顺序、乐观锁替代方案、服务多实例时是否仍成立。

### 案例三：Agent 工具授权 fail-closed

一句话：LLM 的 Tool Call 不是权限。我在路由层生成最小白名单，在 Tool Calling Manager 再校验；空白名单表示禁止全部，而不是允许全部。

面试官可能追问：提示词与授权有什么区别？工具参数如何校验？requiredEvidence 现在是不是硬门禁？

### 案例四：会话 generation 与业务状态机分层

一句话：generation 只解决旧回复可见性，数据库状态机和版本条件解决副作用；两者不能互相替代。

面试官可能追问：为什么不直接 cancel Future？HTTP 已发出怎么办？旧任务写库如何防止？多实例 generation 放哪里？

### 案例五：集成测试不能碰日常库

一句话：按测试用户清理仍挡不住全局 worker 查询。我让测试创建独立 schema、迁移、执行、删除，并对白名单 schema 名做 DDL 注入防护。

面试官可能追问：为什么不用事务回滚？为什么不全用 Testcontainers？CREATE/DROP 权限怎么控制？CI 和本地如何分层？

## 9. 后续优化优先级

### P1：近期值得做

- 给历史强用户键迁移设计 dry-run、owner 校验、checksum 和回滚清单；
- 把所有会写库的本机集成测试逐步迁入独立 schema 或 Testcontainers；
- 把 Catalog 的 evidence metadata 下沉为统一 Tool execution interceptor；
- 为配置组合建立参数化 context matrix，而不是靠少数组合手写测试。

### P2：部署规模扩大后再做

- generation、worker lease 和异步任务 fencing token 跨 JVM 化；
- OpenTelemetry trace 导出和跨模型/工具链路关联；
- 外部 Provider 的故障注入、限流和成本预算测试；
- 在 A/B 数据证明价值后再加入 reviewer/critic 多 Agent。

## 10. 当前交付状态

- 本轮没有修改 Flyway migration，也没有删除真实业务数据；
- 没有连接微信执行真机发送；
- 没有推送远程分支；
- 用户原有未跟踪文件 `微信AI穿搭助手_10分钟汇报演讲稿.md` 未修改；
- 所有改动仍位于 `codex/route-b-foundation` 工作区，等待提交决策。
