# YKD Summer Agent 系统：从一条微信消息到可恢复衣橱的根因式技术导读

> 适用对象：第一次系统学习 LLM Agent、但已经能阅读 Java/Spring Boot 代码的开发者。
>
> 建议阅读时间：第一遍 60～90 分钟，结合源码和练习完整阅读约 2 小时。
>
> 文档基线：2026-08-08，当前工作区的 MySQL/Flyway V29、Spring AI、iLink、Qdrant 和服装主线实现。

## 0. 先给结论：这个项目真正解决的是什么

这个项目表面上是“微信里问穿搭、识别衣服、加入衣橱”，工程上真正要解决的却是下面这组约束：

1. 同一个机器人服务多个微信用户时，任何图片、衣橱、候选和聊天历史都不能串用户。
2. LLM 可以理解自然语言和选择工具，但不能直接访问数据库，更不能绕过权限、状态和确认步骤。
3. 用户连续发送文字、图片、语音时，系统要把它们组织成一个有边界的对话轮次，避免重复回答。
4. 抠图、搭配图、向量索引和定时任务都是异步工作；服务重启、任务迟到、重复领取都不能破坏业务事实。
5. 图片描述、检索结果和“任务已完成”等结论必须有工具证据，不能只因为模型说得像真的就发送给用户。
6. Qdrant 可以帮助召回，但 MySQL 才是业务事实源；向量相似度不能替代用户隔离、硬条件过滤和状态机。

因此，当前系统不是“给 LLM 一堆 API，让它自由发挥”，而是：

```text
自然语言理解能力
    + 确定性消息边界
    + 用户范围
    + 动态工具白名单
    + 有界 Tool Calling 循环
    + 数据库状态机
    + 证据门禁
    + 幂等与异步恢复
```

这才是一个可以长期运行的 Agent 应用。模型只是系统中的规划器，不是整个系统。

## 1. 阅读路线和术语表

### 1.1 两种读法

如果你是第一次接触 Agent，按章节顺序阅读。第 3 章先走一遍完整链路，第 4～10 章再解释链路中的每个概念。

如果你准备面试，优先读第 2、6、7、8、11、12、15 章。面试时不要只说“用了 Spring AI 和 Qdrant”，而要说清楚为什么需要路由、状态机、证据和幂等。

### 1.2 术语不要混在一起

| 术语 | 在当前项目里的准确含义 | 容易产生的误解 |
| --- | --- | --- |
| LLM | 根据提示、历史和工具描述生成文字或工具调用的模型 | LLM 能直接读 MySQL、OSS 或微信历史 |
| Agent | “LLM 规划 → 调工具 → 回填结果 → 再规划”的受控循环 | Agent 是另一个一直运行的神秘服务 |
| Tool | 后端暴露给模型的受控 Java 函数 | Tool 被调用后就一定成功，或模型能绕过参数校验 |
| 路由 | 根据本轮输入和持久状态，决定把哪些工具交给模型 | 路由等于把每句话硬编码成一个固定答案 |
| 状态机 | 限制某个对象可以从什么状态走到什么状态 | 状态机是在数据库里给用户贴性格标签 |
| generation | 同一用户对话轮次的代次号，用来识别旧回复 | 图片或衣服的版本号 |
| 候选 | 从用户图片里识别出的临时衣物草稿 | 已经加入永久衣橱的衣服 |
| 资产版本 | 图片/文档资源的 `assetId + version` | 对话 generation 或候选状态 |
| RAG/向量检索 | 把查询变成向量，召回语义相近的衣物或参考 Look | 向量库是主数据库，或召回结果天然满足颜色/用户条件 |
| 多 Agent | 多个有独立职责和上下文的 Agent 互相委派任务 | 多线程、多个 Tool、多个异步 worker 就是多 Agent |

## 2. 全局架构：谁负责理解，谁负责约束，谁负责执行

```mermaid
flowchart LR
    U["微信用户"] --> IL["iLink SDK / 托管实例"]
    IL --> IN["消息接入层\n去重、限流、用户范围"]
    IN --> B["批处理与对话状态\n2 秒静默 / 15 秒上限 / generation"]
    B --> R["回复编排\n解析文字、图片、语音、文件、视频、引用"]
    R --> C["AiChatService\n历史 + 持久业务上下文"]
    C --> HR["混合动态路由\n规则和状态缩小工具白名单"]
    HR --> L["LLM / Spring AI"]
    L --> TC["有界 Tool Calling 循环"]
    TC --> T["服装、图片、天气、提醒等 Tool"]
    T --> D["领域服务 + 状态机 + 权限校验"]
    D --> M["MySQL\n业务事实、会话、任务、Outbox"]
    D --> O["OSS / 本地资产\n图片二进制与版本"]
    D --> Q["Qdrant\n可重建语义索引"]
    D --> W["异步 Worker\n抠图、推荐图、索引、提醒"]
    TC --> G["证据门禁与最终回复"]
    W --> G
    G --> IL
```

可以把这张图分成四类责任：

- **LLM 擅长的事**：理解“把裤子提取一下”、结合上下文消解指代、在允许工具中选工具、组织自然语言回答。
- **确定性代码负责的事**：用户隔离、消息去重、路由白名单、合法状态转换、硬条件过滤、轮次上限、幂等和过期。
- **Tool 负责的事**：真正读写 MySQL、读取图片、调用视觉模型、提交异步任务、搜索 Qdrant、发送产物。
- **数据库负责的事**：保存可恢复、可审计的事实。服务重启后，模型记忆可以消失，业务事实不能消失。

这里最重要的设计原则是：**让模型处理模糊性，让代码处理不变量。**

## 3. 一条“图片 + 补充文字”消息的完整流程

下面用一个真实业务例子串起整个系统：

```text
用户先发一张穿着上衣和裤子的照片
1 秒后补充：“把裤子提取出来，先别保存”
模型识别候选，用户选择裤子
后台生成裤子的单品图
用户确认第 1 版并加入衣橱
之后说：“用这条裤子给我配一件夏天穿的深色上衣”
```

### 3.1 入站：先确认“这条消息是谁的”

托管 iLink 实例收到 `WeixinMessage` 后，`ManagedBotInstanceManager` 先做这些事：

1. 只接受用户消息类型。
2. 用消息 ID 去重，避免 SDK 重投导致重复回复。
3. 丢弃服务启动前太久的旧消息。
4. 按用户和消息类型限流。
5. 生成范围化用户 ID：

```text
managed:<instance UUID>:<platform user id>
```

这个 ID 同时包含“哪个机器人实例”和“哪个终端用户”。同一个微信用户即使通过不同托管机器人进入，也不会自动共用衣橱。

源码入口：

- `admin/ilink/ManagedBotInstanceManager.java`
- `persistence/ManagedInstanceScope.java`
- `fashion/identity/FashionUserScopeResolver.java`

### 3.2 批处理：为什么不是来一条就马上调用一次模型

用户很自然地会先发图片，再补一句要求。如果每条入站消息都立刻调用模型，就会出现：

- 第一次模型只看到图片，回复“我看到了图片”；
- 第二次模型只看到文字，又回复“请把图片发给我”；
- 两个异步结果先后返回，看起来像机器人自相矛盾。

`ILinkTextMessageBatcher` 为同一 scoped user 建一个临时批次：

- 新消息到达后等待 2 秒静默期；
- 静默期内再来消息，就重置 2 秒计时；
- 从第一条消息开始最多收集 15 秒；
- 到 15 秒无论用户是否还在发，都强制封口并进入处理；
- 封口以后到达的消息进入下一批，不会无限累积。

15 秒不是“每次都等 15 秒”，也不是模型超时。大部分消息在最后一条输入后的 2 秒就开始处理；15 秒只是防止用户持续输入让一个批次永远不结束。

合并时保留所有 `MessageItem`，所以文字、图片、视频、语音和文件可以进入同一个批次。业务层仍会拒绝当前明确不支持的附件组合，例如视频和额外图片混合分析。

### 3.3 generation：逻辑中断，而不是强杀 HTTP 请求

先把它理解成“每个用户专属的递增票号”。`ManagedBotInstanceManager` 在进程内维护近似下面这张表：

```text
managed:机器人A:用户甲 -> 42
managed:机器人A:用户乙 -> 7
managed:机器人B:用户甲 -> 3
```

key 是带机器人实例范围的用户 ID，所以不同用户、不同机器人不会共用票号。每收到同一用户的新输入，`advanceGeneration` 都用 Caffeine cache 的原子 `compute` 把数字加一。假设：

```text
第 1 步：收到“帮我搭配”       -> 当前票号 41
第 2 步：任务 41 捕获票号 41，开始请求模型
第 3 步：又收到“不要浅色裤子” -> 当前票号原子加到 42
第 4 步：任务 42 捕获票号 42，进入下一批/下一轮
```

任务 41 和任务 42 都把自己启动时的数字保存在局部变量里。任务 41 后来拿到模型回答时，不是检查一个可变的 `cancelled` 布尔值，而是比较：

```java
long myTicket = 41;
long latestTicket = currentGeneration(scopedUserId); // 此时是 42
if (myTicket != latestTicket) {
    // 我已经不是这个用户最新的一轮，禁止发送
    return;
}
```

发送前有两次检查：一次在 `createReply` 返回后，一次在真正进入 `ILinkSendCoordinator` 的发送闭包内。第二次是为了挡住“第一次检查刚通过、用户恰好又发来新消息”的竞态窗口。

它和线程中断、HTTP cancel 的区别是：

| 能力 | generation 能否保证 |
| --- | --- |
| 旧文字/旧图片不再发给微信 | 能，发送前比较票号 |
| 上游 HTTP 请求立刻停止 | 不能，供应商可能仍在计算 |
| 已消耗 token 不再计费 | 不能，请求可能已经到达供应商 |
| 已经执行过的写工具自动回滚 | 不能，数据库写入可能已经发生 |
| 迟到异步任务不覆盖新业务版本 | 不能只靠 generation，要靠候选状态机、版本条件更新和幂等键 |

所以准确说法是：generation 解决**会话层的旧回复可见性**；业务副作用由另一层解决。保存衣橱、版本确认、取消和后台抠图必须各自检查 `app_user_id`、候选状态、源版本和幂等条件。两层合起来，才是“新输入使旧工作失效”：

```text
会话层：generation -> 旧回复不能发送
业务层：状态机/版本/幂等 -> 旧任务不能覆盖新事实
网络层：deadline/cancel -> 尽量减少无效等待，但不承诺供应商停止
```

还有一个容易混淆的点：`ILinkTextMessageBatcher` 内部也有一个只用于“2 秒静默计时是否仍有效”的 generation；Manager 的 input generation 用于“整轮回复是否仍是最新”。二者概念相似但作用域不同，不能把批次定时器数字当作业务版本号持久化。

### 3.4 媒体整理：二进制不直接塞进聊天历史

`ILinkReplyService` 把批次中的 item 整理为：

- 普通文字；
- 微信已提供的语音转写；
- 图片存在标记；
- 文件、视频存在标记；
- 引用中是否真的带有嵌套图片。

图片会从腾讯 CDN 下载并解密，再保存为当前用户拥有的图片资产。聊天历史不会保存 Base64，而只保存类似“本轮附带了 1 张图片”的文本标记。原因是：

- Base64 会迅速撑爆上下文和数据库；
- 历史消息不是图片事实源；
- 后续要访问图片，应通过 `assetId + version + owner` 查资产。

### 3.5 图片理解：先取得证据，再允许模型描述

图片登记后，系统把内部资源信息放进模型提示，并明确要求：依赖图片真实内容时必须调用 `inspect_image`。工具读取对应用户的真实资产，再通过视觉模型产生结果，同时登记 `IMAGE_INSPECTED` 证据。

如果模型没有调用视觉工具，却直接说“这是一件白色 Polo”，`VisualEvidencePolicy` 会拦截这段回答。这样可以防止模型根据上一轮聊天猜当前图片。

### 3.6 意图与路由：先保护业务边界，再让模型规划

“把裤子提取出来”会被 `FashionRequestIntent` 解析为：

```text
Action = EXTRACT
Entity = BOTTOM
```

路由器看到这是衣橱采集流程，就只开放与图片检查、候选分析、抠图提交、状态查询、取消和标签修改相关的工具。搭配搜索、公共参考和通用生图不会出现在本轮模型工具清单里。

这一步不是替模型完成所有判断，而是把“不能做什么”先定下来。

### 3.7 Tool Calling：模型提出动作，Java 执行动作

模型可能先调用：

```text
inspect_image(assetId=img_xxx, question=识别图中的上衣和下装)
```

拿到视觉结果后，再调用：

```text
analyze_wardrobe_photo(imageAssetId=img_xxx, imageVersion=1)
```

Java 工具不会相信模型传来的用户 ID。当前用户由 `AgentSessionContext` 和服务端调用范围提供；仓储再用 `externalUserId -> app_user_id` 解析所有权。

模型拿到工具结果后，可以继续规划，也可以输出最终回答。`BoundedToolCallingManager` 对“模型 → 工具 → 模型”轮次计数，超过配置上限就停止，避免模型在失败工具之间无限循环。

### 3.8 临时候选：识别成功不等于加入衣橱

视觉分析会创建 `fashion_clothing_candidates`，初始通常为：

```text
PENDING_SELECTION（等待用户选择）
```

这只是 30 分钟内有效的工作流草稿。用户明确选择裤子后，系统才创建 `fashion_garment_cutout_tasks`，候选进入：

```text
CUTOUT_SUBMITTED（抠图已提交）
```

后台 worker 完成后变为：

```text
AWAITING_FINAL_CONFIRMATION（等待最终确认）
```

用户确认某一版后，才创建 `fashion_wardrobe_items` 并进入：

```text
FINAL_CONFIRMED（已正式入衣橱）
```

所以“模型识别到裤子”不能直接写永久衣橱。这是产品确认规则，也是数据库状态机的硬约束。

### 3.9 后续检索：MySQL 先确定所有权，Qdrant 只帮助召回

用户后来说“用这条裤子给我配一件夏天穿的深色上衣”，系统先从持久化锚点恢复“这条裤子”具体对应哪个 `wardrobeItemId`，再确定来源是个人衣橱还是外部候选。

个人衣橱语义检索的 Qdrant 过滤条件包含：

```text
scope == USER_WARDROBE
appUserId == 当前用户
```

向量召回后，还要回 MySQL 读取当前有效衣物，并按类别、颜色、季节等硬条件过滤。Qdrant 不可用时，个人衣橱检索可以降级到 MySQL 结构化过滤。

### 3.10 回复：工具产物和文字作为一个结果返回

模型最终返回的 `ModelReply` 包括：

- 自然语言；
- 图片、文档或音频 `AiArtifact`；
- 工具执行证据；
- 模型、协议和 token 用量。

证据门禁通过后，iLink 回复层发送图片和文字。发送之前再次检查 generation，保证旧批次的迟到结果不会覆盖用户最新要求。

## 4. 单用户数据到底怎么存

### 4.1 三层身份不要混淆

当前系统至少有三种“用户”概念：

1. **平台管理员/机器人拥有者**：管理哪个 iLink 实例。
2. **托管机器人实例**：由 `bot_instances.id` 标识。
3. **和机器人聊天的终端用户**：最终落到 `app_users.id`。

服装数据归属的是第 3 类，不是管理员账号，也不能只按机器人实例查询。

`FashionUserScopeResolver.resolve(externalUserId)` 会在事务中：

1. 解析 `managed:<instance>:<user>`；
2. 补全 `platform_user_id` 和 `instance_id`；
3. `INSERT ... ON DUPLICATE KEY UPDATE` 写入或刷新 `app_users`；
4. 取得内部主键 `app_users.id`；
5. 返回 `FashionUserScope(appUserId, externalUserId, instanceId, platformUserId)`。

内部关联使用 `app_user_id`，外部消息和会话仍使用 scoped `external_user_id`。这样既保留接入层身份，又能用稳定主键建外键。

### 4.2 数据分成事实、资产、索引和缓存

| 数据类别 | 保存位置 | 例子 | 是否权威 |
| --- | --- | --- | --- |
| 用户和业务事实 | MySQL | `app_users`、衣橱单品、候选、任务、推荐快照 | 是 |
| 会话历史 | MySQL + 进程内会话缓存 | `chat_conversations`、`chat_messages` | MySQL 可恢复，缓存只加速 |
| 图片二进制 | OSS 或本地资产目录 | 原图、抠图、搭配图 | 是，MySQL 保存元数据和关联 |
| 向量索引 | Qdrant | 衣橱/公共参考的 embedding 和 payload | 否，可以从 MySQL 重建 |
| 短期运行状态 | Caffeine/Concurrent Map | 当前 generation、活动批次、发送上下文 | 否，必要事实必须另行持久化 |

不要把“用了 Redis/Map”理解成所有用户状态都存那里。当前 Redis 主要承担分布式去重等运行能力；衣橱和可恢复任务以 MySQL 为准。

### 4.3 关键表的关系

```mermaid
erDiagram
    APP_USERS ||--o{ CHAT_CONVERSATIONS : owns
    CHAT_CONVERSATIONS ||--o{ CHAT_MESSAGES : contains
    APP_USERS ||--o{ FASHION_WARDROBE_ITEMS : owns
    APP_USERS ||--o{ FASHION_CLOTHING_CANDIDATES : owns
    FASHION_CLOTHING_CANDIDATES ||--o{ FASHION_GARMENT_CUTOUT_TASKS : creates
    FASHION_CLOTHING_CANDIDATES o|--o| FASHION_WARDROBE_ITEMS : confirms_into
    FASHION_WARDROBE_ITEMS ||--o{ FASHION_WARDROBE_ITEM_ASSETS : uses
    APP_USERS ||--o{ FASHION_GARMENT_ANCHORS : selects
    FASHION_WARDROBE_ITEMS ||--o{ FASHION_SEMANTIC_INDEX_JOBS : indexes
    FASHION_REFERENCE_LOOKS ||--o{ FASHION_REFERENCE_GARMENTS : contains
    FASHION_REFERENCE_LOOKS ||--o{ FASHION_REFERENCE_SEMANTIC_INDEX_JOBS : indexes
```

表名虽然多，但可以按生命周期理解：

- `fashion_clothing_candidates`：30 分钟临时草稿；
- `fashion_garment_cutout_tasks`：候选的异步处理任务；
- `fashion_wardrobe_items`：用户最终确认的永久事实；
- `asset_versions`：可追踪的图片资产版本；
- `fashion_garment_anchors`：后续“这件衣服”指代的持久锚点；
- `fashion_semantic_index_jobs`：把 MySQL 事实异步同步到 Qdrant 的可靠任务。

### 4.4 为什么不能让 LLM 记住 candidateId

聊天历史为了安全和可读性，不保存完整内部工具 payload。即使把 UUID 写进提示，模型也可能抄错、忘记或把 A 用户的 ID 误用到 B 用户。

`FashionAgentWorkflowContextProvider` 每轮从 MySQL 重新装载当前用户尚未完成的候选、最新推荐、锚点、引用和衣橱预览状态，再以“内部上下文”注入提示。模型可以用这些 ID 调工具，但工具仍会检查它们是否属于当前用户。

这叫**状态再水合**：模型的对话记忆负责语义连续性，数据库负责对象身份和事实连续性。

## 5. “标签”到底是什么：谁生成，存在哪里

用户之前把状态机理解成“给每个用户打标签”，这是最需要纠正的地方。当前项目里至少有五类看起来像标签的东西，但它们的来源、寿命和用途完全不同。

### 5.1 消息意图标签：给本轮请求分类

`FashionRequestIntent` 产生两组短期信号：

```text
Action: EXTRACT / SAVE / PAIR / INSPECT / UNKNOWN
Entity: TOP / BOTTOM / OUTERWEAR / SHOES / GARMENT / UNKNOWN
```

例如：

| 用户输入 | Action | Entity |
| --- | --- | --- |
| 把裤子提取一下 | EXTRACT | BOTTOM |
| 把这件上衣保存到衣橱 | SAVE | TOP |
| 给这件上衣配条裤子 | PAIR | BOTTOM |
| 看看图里是什么衣服 | INSPECT | GARMENT/UNKNOWN |

这些信号主要由确定性规则解析，生命周期只有当前请求。它们不是用户画像，也通常不会作为一条永久“用户标签”保存。

为什么还用规则？因为 `EXTRACT`、`SAVE` 是会改变业务数据的高风险动作。先用简单、可测试的规则保护边界，再让 LLM 理解长尾表达，比把所有权力交给模型更稳定。

规则不是永远正确，所以 `UNKNOWN` 会保留更宽的工具目录，由 LLM 再规划；而工具内部依然有权限和状态校验。这正是“混合”的含义。

### 5.2 衣物属性标签：描述一件衣服的事实

类别、颜色、风格、版型、图案、季节、场景和材质属于衣物属性：

```text
categoryCode = STRAIGHT_PANTS
colorPrimary = DARK_GRAY
styleTags = [CASUAL, MINIMAL]
fitCode = RELAXED
seasonTags = [SPRING, SUMMER]
```

它们最初可以由视觉模型产生，但不会未经检查就变成永久事实：

1. 视觉模型按 JSON 合同输出候选和置信度；
2. Java 做枚举归一化、完整度和质量校验；
3. 用户可修改候选标签；
4. 最终确认后写入 `fashion_wardrobe_items`；
5. 文档工厂把结构化事实转换为可检索文本和 Qdrant metadata。

也就是说，Agent 可能参与提取，但**数据契约、合法值和最终入库由后端控制**。

### 5.3 用户偏好标签：用户长期倾向

`fashion_user_preferences` 中的风格、颜色或场景偏好才更接近“给用户做画像”，字段包含：

- `dimension_code`：偏好维度；
- `value_code`：值；
- `polarity`：喜欢或不喜欢；
- `weight`：权重；
- `confidence`：可信度；
- `source`：用户声明、反馈等来源；
- `last_evidence`：最近证据。

这类数据必须有明确来源，不能因为用户一次检索黑裤子就永久推断“只喜欢黑色”。当前核心状态机并不是围绕用户偏好转移。

### 5.4 业务状态标签：记录对象走到哪一步

`PENDING_SELECTION`、`CUTOUT_SUBMITTED`、`FINAL_CONFIRMED` 是候选对象的生命周期；`PROCESSING`、`SUCCEEDED` 是任务生命周期。

它们不是模型随手生成的自然语言标签，而是数据库允许值和 Java 状态机共同约束的状态。谁能修改、从哪里改到哪里，都有明确规则。

### 5.5 编排状态和 generation：记录这一轮对话是否仍有效

`PLANNING`、`RESPONDING`、`COMPLETED` 属于内存中的对话编排状态；`generation` 是代次。它们控制旧回复失效，不描述衣服，也不描述用户。

### 5.6 判断一个“标签”时要问的五个问题

看到一个枚举或字段时，先问：

1. 它标记的是用户、消息、衣物、任务还是对话轮次？
2. 它由规则、LLM、用户还是工具生成？
3. 它保存在 MySQL、Qdrant、缓存还是只存在当前栈帧？
4. 它是永久事实还是会过期的工作流状态？
5. 错了以后谁有权修改，是否需要审计？

能回答这五个问题，才算真正理解项目里的“标签”。

## 6. 混合动态路由：不是纯关键词，也不是多 Agent

### 6.1 路由究竟路由什么

路由不直接生成最终回答，它决定：**本轮把哪一小组工具交给 LLM。**

应用启动时，`ToolRegistry`/`FashionAgentToolSet` 能收集约几十个工具。如果每轮都把全部工具描述发给模型，会有四个问题：

- 工具描述占用大量 token；
- 相似工具让模型选错；
- 通用生图可能绕过真实衣橱检索；
- 模型可能尝试本轮数据边界之外的工具。

`FashionToolRouteSelector` 根据可见用户输入和内部持久状态，返回工具白名单。例如：

```text
“把裤子抠出来”
    -> WARDROBE_INTAKE 工具组

“看看我衣柜里的深色裤子”
    -> PERSONAL_VISUAL_SEARCH 工具组

“找外部参考搭一套通勤装”
    -> EXTERNAL_SCENARIO + WEATHER

“用刚才这件个人上衣配一条外部裤子”
    -> CROSS_SOURCE

“把第一套穿到人物模板上”
    -> TRY_ON_OUTFIT
```

### 6.2 为什么叫“混合”

这条路由同时使用三类信息：

1. **确定性语言信号**：提取、保存、搭配、引用位置、试穿状态、明确来源等。
2. **持久业务上下文**：是否已有个人衣物锚点、外部候选锚点、最近推荐、等待外部搜索许可等。
3. **LLM 二次决策**：在白名单中选择具体工具、组织参数、解释工具结果。

所以它既不是：

```text
if 文本包含“裤子” -> 固定调用工具 A
```

也不是：

```text
把 52 个工具全部交给 LLM，完全相信它
```

而是：

```text
规则和状态确定安全跑道
    -> LLM 在跑道内规划
    -> 工具和状态机再次校验
```

### 6.3 一个完整的路由判定例子

用户说：“刚才那件白色上衣保留，裤子换成外面的深色款。”

路由器会依次看到：

- 内部提示存在个人衣物锚点；
- “换成”表示 replacement；
- “外面的”表示 external；
- “裤子”是目标下装；
- 用户不是要求生成概念图；
- 当前任务是跨来源同伴搭配。

于是只开放 `recommend_cross_source_companion` 等必要终端工具，而不是开放个人衣柜浏览、整套外部场景图、通用 `generate_image`。

LLM 仍需把“保留白色上衣、目标下装、深色”组织为工具参数。Java 服务再强制：锚点必须属于当前用户、目标类别必须互补、来源边界不能偷偷改变、深色条件必须进入硬过滤。

### 6.4 UNKNOWN 为什么保留全目录

路由规则不可能覆盖所有自然语言。对完全未知、低风险的普通请求，当前实现会保留完整的允许目录，避免关键词系统把 Agent 变成僵硬菜单。

但“完整目录”仍然不是应用里所有 `@Tool`。`ToolRegistry` 使用默认拒绝，只允许服装主线、图片、天气、时间和提醒等明确工具进入服装 Agent；娱乐、财经或其他遗留 Bean 不会因为标了 `@Tool` 就自动暴露。

### 6.5 路由的代价和改进方向

优点：可解释、便于测试、节省 token、保护数据来源、降低错误工具率。

代价：规则会增长，中文否定、词序和指代容易产生边界案例；内部状态文本的格式也是契约。

合理的演进不是立刻删除规则，而是：

1. 把高风险动作继续留在确定性规则；
2. 对低风险长尾意图引入结构化分类模型；
3. 用离线对话集评估路由准确率；
4. 记录“输入信号 → 选中路由 → 工具结果 → 用户反馈”；
5. 只有评估证明更好时，才替换某一部分规则。

## 7. LLM、Agent、Tool Calling 和循环到底怎么关联

### 7.1 LLM 单独工作时

只调用 LLM，输入是消息，输出是文字：

```text
prompt -> LLM -> text
```

它可以解释“深色裤子适合什么上衣”，但不知道当前用户数据库里有没有那件衣服，也不能真的创建抠图任务。

### 7.2 加上 Tool Calling 后

后端把工具定义随请求发送给模型。模型输出的不一定是文字，也可能是结构化工具调用：

```json
{
  "name": "search_wardrobe_semantic",
  "arguments": {
    "query": "夏季深色长裤",
    "sourceScope": "PERSONAL_WARDROBE",
    "limit": 5
  }
}
```

Spring AI 找到对应 `ToolCallback`，Java 执行方法，把结果作为 tool message 加回对话，再次请求模型：

```mermaid
sequenceDiagram
    participant U as User
    participant A as AiChatService
    participant M as LLM
    participant TC as ToolCallingManager
    participant T as Java Tool
    participant DB as MySQL/Qdrant

    U->>A: 自然语言请求
    A->>M: 历史 + 内部状态 + 工具白名单
    M-->>TC: tool_call(name, arguments)
    TC->>T: 执行受控方法
    T->>DB: 带当前用户范围读写
    DB-->>T: 结构化结果
    T-->>TC: 工具结果 + 证据/产物
    TC->>M: 回填工具结果
    M-->>A: 最终文字或下一次 tool_call
    A-->>U: 经门禁后的文字/图片
```

### 7.3 Agent 是这整个闭环，不只是模型

当前项目中的 Agent 可以写成：

```text
Agent = LLM
      + Prompt/Conversation Memory
      + Dynamic Tool Catalog
      + Tool Calling Manager
      + Domain Tools
      + Round Limit
      + Evidence Guard
      + State/Identity Context
```

因此“LLM 自己决定调不调用 Tool”只说对了一半：

- LLM 决定本轮是否提出调用、调用哪个允许工具、传什么参数；
- 路由器决定它能看见哪些工具；
- Tool 决定参数是否合法；
- 用户范围决定它能访问哪些数据；
- 状态机决定这个动作当前能不能发生；
- 证据门禁决定结果能不能被当真并发给用户。

### 7.4 `BoundedToolCallingManager` 做了什么

这个类有三项核心职责：

1. **轮次上限**：限制模型规划轮数，不是限制单轮能并行返回几个工具调用。
2. **越权调用拒绝**：如果供应商模型照抄系统提示里的全局工具名，却不在本轮白名单中，不执行它，而是回填“本轮不允许”。
3. **终端工具直返**：当某些工具已经产生完整业务结果时，阻止模型重复调用同一个终端工具。

轮次上限解决的是 Agent loop：

```text
模型调用 A -> A 失败 -> 模型又调用 A -> 再失败 -> ……
```

达到上限会映射成用户安全提示，而不是让线程无限占用。

### 7.5 Qwen 的 `tool_choice=required` 兼容问题

某些明确路由必须执行工具，网关会设置 `tool_choice=required`。当前 Qwen 上游不接受“强制工具 + thinking mode”同时启用，会返回 HTTP 400。

当前兼容策略是：

- 普通聊天保留配置的 reasoning；
- Qwen 的强制工具轮次把 `reasoning_effort` 设为 `none`；
- 仍保持 `tool_choice=required`，不退化成模型可以只说不做。

这是协议适配问题，不是业务路由错误。它也说明 Agent 工程需要理解模型供应商的真实 API 约束。

### 7.6 Tool 不等于微服务，也不等于 Agent

一个 Tool 可以只是同进程 Java 方法，也可以封装外部 API。它没有独立目标、长期记忆和自主循环，所以不是 Agent。

一个抠图 worker 会处理队列任务，但它执行的是固定工作流，也不是 Agent。只有当一个组件拥有自己的模型规划、工具集合、上下文和完成条件，才适合称为另一个 Agent。

## 8. 双层状态机：对话状态和衣橱状态解决不同问题

### 8.1 状态机的本质

状态机不是“当前 Java 进程是什么状态”这么简单。更准确地说：

> 对某一种对象，列出有限状态、允许转换以及触发转换的事件；任何未列出的转换都拒绝。

状态机把散落在 `if` 里的隐含规则变成显式契约。当前项目有两层重要状态机。

### 8.2 对话轮次状态机

`ConversationTurnStateMachine` 的状态包括：

| 英文状态 | 中文含义 |
| --- | --- |
| RECEIVING_BATCH | 正在收集同一批消息 |
| QUEUED | 已封口，等待处理线程 |
| PLANNING | 正在请求模型并规划 |
| TOOL_EXECUTING | 正在执行工具 |
| WAITING_ASYNC_TASK | 等待异步业务任务 |
| RESPONDING | 正在组织/发送回复 |
| INTERRUPTED | 被更新输入打断 |
| COMPLETED | 本轮完成 |
| FAILED | 本轮失败 |

状态图：

```mermaid
stateDiagram-v2
    [*] --> RECEIVING_BATCH
    RECEIVING_BATCH --> QUEUED
    QUEUED --> PLANNING
    PLANNING --> TOOL_EXECUTING
    PLANNING --> RESPONDING
    PLANNING --> WAITING_ASYNC_TASK
    TOOL_EXECUTING --> TOOL_EXECUTING
    TOOL_EXECUTING --> WAITING_ASYNC_TASK
    TOOL_EXECUTING --> RESPONDING
    WAITING_ASYNC_TASK --> RESPONDING
    WAITING_ASYNC_TASK --> COMPLETED
    RESPONDING --> COMPLETED
    RECEIVING_BATCH --> INTERRUPTED
    QUEUED --> INTERRUPTED
    PLANNING --> INTERRUPTED
    TOOL_EXECUTING --> INTERRUPTED
    WAITING_ASYNC_TASK --> INTERRUPTED
    RESPONDING --> INTERRUPTED
    RECEIVING_BATCH --> FAILED
    QUEUED --> FAILED
    PLANNING --> FAILED
    TOOL_EXECUTING --> FAILED
    WAITING_ASYNC_TASK --> FAILED
    RESPONDING --> FAILED
```

需要诚实说明当前接入程度：`ManagedBotInstanceManager` 主流程实际明确推进的是：

```text
RECEIVING_BATCH -> QUEUED -> PLANNING -> RESPONDING -> COMPLETED/FAILED
```

`TOOL_EXECUTING` 和 `WAITING_ASYNC_TASK` 已进入状态定义，但还没有在每一次 Spring AI 工具回调和所有后台任务点完整推进。它们是可扩展边界，不能在面试里夸大成“全链路完全接入”。

### 8.3 衣橱候选状态机

`FashionWardrobeStateMachine` 管理的是持久业务对象：

```mermaid
stateDiagram-v2
    [*] --> PENDING_SELECTION: 视觉分析创建候选
    PENDING_SELECTION --> CUTOUT_SUBMITTED: 用户选择并提交
    PENDING_SELECTION --> REJECTED: 用户取消
    PENDING_SELECTION --> EXPIRED: 超时
    CUTOUT_SUBMITTED --> AWAITING_FINAL_CONFIRMATION: 抠图成功
    CUTOUT_SUBMITTED --> FAILED: 抠图失败
    CUTOUT_SUBMITTED --> REJECTED: 用户取消
    CUTOUT_SUBMITTED --> EXPIRED: 超时
    AWAITING_FINAL_CONFIRMATION --> CUTOUT_SUBMITTED: 重试/编辑新版本
    AWAITING_FINAL_CONFIRMATION --> FINAL_CONFIRMED: 用户确认版本
    AWAITING_FINAL_CONFIRMATION --> REJECTED: 用户取消
    AWAITING_FINAL_CONFIRMATION --> EXPIRED: 超时
    FAILED --> CUTOUT_SUBMITTED: 用户重试
    FINAL_CONFIRMED --> [*]
    REJECTED --> [*]
```

抠图任务还有自己的状态：

```text
PENDING -> PROCESSING -> SUCCEEDED / FAILED
PENDING or PROCESSING -> CANCELLED / EXPIRED
```

### 8.4 状态机带来的四个直接收益

1. **防止越级入库**：`PENDING_SELECTION -> FINAL_CONFIRMED` 不合法，识别完不能自动加入衣橱。
2. **防止终态复活**：`REJECTED` 不能被迟到的后台成功改回待确认。
3. **防止错版覆盖**：旧任务完成时，只有它仍是当前合法任务才允许更新当前图片版本。
4. **便于测试和审计**：测试可以枚举合法和非法转换，日志可以解释一个对象为何停在某状态。

### 8.5 为什么“全状态机”也不是越多越好

状态机适合有清晰生命周期和副作用的对象，不适合把每个自然语言细节都做成状态。过度状态化会产生组合爆炸：

```text
用户是否上传图片 × 是否选候选 × 是否等待抠图 × 是否等待版本来源
× 是否选穿搭 × 是否等待外部许可 × 是否等待试穿……
```

当前“双层状态机 + 持久上下文对象”的混合方式更合理：

- 对话轮次状态机控制并发和旧结果；
- 候选/任务状态机控制数据副作用；
- 推荐、锚点、引用等使用各自较小的持久对象；
- LLM 负责跨对象的自然语言理解。

## 9. 异步任务、版本、幂等和恢复

### 9.1 为什么抠图不能阻塞消息线程

视觉/生图供应商可能需要几十秒。如果 iLink 拉取线程同步等待，会阻塞后续消息，甚至触发 SDK 重试。

正确流程是：

```text
Tool 创建 durable task
    -> 立即返回“已提交”及 taskId
    -> worker 从 MySQL claim
    -> 调用外部模型
    -> 保存资产版本
    -> 原子更新任务和候选
    -> 通过完成事件主动回传
```

“已提交”和“已完成”必须区分。只有提交工具成功能证明任务存在；只有状态查询/完成事件能证明结果完成。

### 9.2 claim 为什么必须在数据库里做

多个 worker 或服务重启后都可能看到同一条 `PENDING`。仓储使用带条件更新：

```sql
UPDATE ...
SET task_status = 'PROCESSING', claimed_at = ?
WHERE id = ?
  AND task_status = 'PENDING'
  AND expires_at > ?
```

只有更新行数为 1 的 worker 获得执行权。先查询再无条件更新会产生经典竞态：两个线程都查到 PENDING，然后各执行一次。

### 9.3 版本链解决“原版、第一版、最新版”混乱

每次成功抠图或编辑都产生独立草稿版本。用户可以说：

- 基于原图重新提取；
- 基于第 1 版继续修改；
- 查看所有版本；
- 最终确认第 1 版，而不是默认最新一版。

仓储通过任务、输入资产版本、输出资产版本和 attempt number 维持版本关系。`reviseDraftTask` 对“同一来源版本 + 同一修改要求”的重复提交做幂等，避免用户重复消息创建相同任务。

确认时必须验证选中版本确实属于当前候选，并且候选仍处于 `AWAITING_FINAL_CONFIRMATION`。不能让 LLM 直接传一个任意 `assetVersionId` 入库。

### 9.4 迟到结果如何处理

假设第 1 版很慢，第 2 版先完成：

```text
t1 基于原图，开始处理
t2 基于第 1 版/另一路径，成为当前任务
t2 完成，当前版本 = v2
t1 迟到完成
```

如果 t1 无条件更新 `current_cutout_asset_version_id`，就会把新版覆盖成旧版。当前仓储在完成时检查任务/候选的当前关系；测试 `olderTaskCompletionDoesNotReplaceTheCurrentDraftWhenANewerTaskExists` 固化了这个规则。

取消竞态同理：用户取消后，供应商请求可能已经在飞。服务在保存输出前后都检查候选是否已取消；SQL 更新源状态也只允许 `CUTOUT_SUBMITTED/AWAITING_FINAL_CONFIRMATION`，迟到结果不能把 `REJECTED` 复活。

### 9.5 临时候选为什么只保留 30 分钟

候选和抠图任务是待用户确认的临时状态，不是永久衣橱事实。保留 24 小时会带来：

- 下次对话把旧候选重新注入模型；
- 定时 Agent 误以为用户仍有待处理衣服；
- 数据量持续增长；
- 模糊“这个/刚才那件”的指代。

V29 把历史临时记录的截止时间压缩到创建后最多 30 分钟，并删除已过期候选。候选删除会通过外键级联删除抠图任务；已经确认的 `fashion_wardrobe_items` 不删除。

这里的规则是：

```text
未确认候选：30 分钟工作区
用户确认衣橱单品：永久业务事实，除非用户主动归档/删除
```

### 9.6 Outbox：为什么 MySQL 成功不等于 Qdrant 已同步

用户确认衣橱时，MySQL 事务可以同时写衣橱单品和 `fashion_semantic_index_jobs`。后台索引 worker 再把标准化文档写到 Qdrant。

这避免一个分布式事务陷阱：

```text
MySQL 已提交
Qdrant 请求失败
```

有 Outbox/索引任务就能重试；没有任务，只能猜哪些数据漏同步。Qdrant 索引可以被删除并重建，用户衣橱事实仍在 MySQL。

### 9.7 定时任务重启重复的根因

旧实现启动时存在两个并发入口：

1. `@Scheduled` 轮询线程可以先领取到期 delivery，设为 `PROCESSING`；
2. `ApplicationReadyEvent` 恢复线程又把所有 `PROCESSING` 当作上次宕机遗留，改为 `RETRY`；
3. 同一 delivery 被再次领取，出现两次执行。

修复后：

- `startupRecoveryCompleted=false` 时，定时轮询不领取任务；
- `ApplicationReadyEvent` 在同步锁内只恢复一次；
- 恢复、补建到期 occurrence 完成后才打开门禁；
- 再把一次 dispatch 放入 worker。

数据库领取本身使用事务和 `FOR UPDATE`，状态只从 `PENDING/RETRY/WAITING_CONTEXT` 进入 `PROCESSING`。

仍需承认一个外部边界：如果微信已经成功收到消息，但服务在写 `SENT` 前断电，iLink 没有提供业务幂等发送键，恢复后仍可能再次发送。这是 at-least-once 投递中的“不可判定窗口”，需要协议侧幂等 ID 或可查询发送回执才能彻底消除。

## 10. RAG、Qdrant、MySQL 和搭配排序

### 10.1 向量检索解决什么，不解决什么

Embedding 把“夏天通勤、显得干净利落的深色裤子”映射成向量，Qdrant 找语义相近文档。它擅长同义表达和模糊语义召回。

它不天然保证：

- 结果属于当前用户；
- 类别一定是裤子；
- 颜色一定是深色；
- 单品仍然 ACTIVE；
- 图片资产存在；
- 搭配一定协调。

这些必须靠 payload filter、MySQL 回查、硬条件过滤和确定性评分。

### 10.2 私有衣橱与公共参考是两个数据边界

个人衣橱文档 metadata：

```text
scope = USER_WARDROBE
appUserId = <current user>
wardrobeItemId = <id>
```

公共参考文档 metadata：

```text
scope = PUBLIC_REFERENCE
entityType = REFERENCE_LOOK / REFERENCE_GARMENT
referenceLookId = <id>
```

个人查询必须带 `appUserId`。公共参考没有用户所有权，但有来源、使用权和状态。公共参考不是商品库，没有价格、库存和购买链接，模型不能把参考图说成“在售商品”。

### 10.3 MySQL 是事实源，Qdrant 是候选生成器

个人衣橱搜索的实际步骤：

1. 用当前 `app_user_id` 构建 Qdrant filter；
2. 语义召回较宽 TopK；
3. 从 metadata 取 `wardrobeItemId`；
4. 回 MySQL 读取当前用户的 ACTIVE 衣橱；
5. 丢弃不存在、跨用户或不满足硬条件的数据；
6. 排序并限制最终数量；
7. Qdrant 异常时降级到 MySQL 结构化查询。

公共参考也会区分“完全没召回”和“召回了但被硬条件拒绝”。这对解释“为什么没有深色裤子”很重要：零结果可能是向量召回问题，也可能是颜色/类别过滤问题，日志应分别记录。

### 10.4 检索不是推荐的全部

一套搭配至少包含：

```text
候选召回
    -> 来源与用户过滤
    -> 类别互补检查
    -> 颜色/季节/场景硬约束
    -> 风格兼容与分数
    -> 去重和多样性
    -> 图片可用性
    -> 形成可解释方案
```

LLM 可以帮助理解场景和输出说明，但不应单独决定是否满足“深色”“不要 Polo”等硬条件。否则模型很容易在语言上说满足，实际返回图片却不满足。

### 10.5 这是不是“训练了一个推荐模型”

不是。当前系统使用预训练 embedding 做召回，再用业务规则/分数重排；公共数据入库和向量索引不等于训练新模型。

面试时可以说这是“混合检索与可解释重排管道”，不要说成“自己训练了服装大模型”。

## 11. 图片引用为什么有时能用，有时绝对不能猜

### 11.1 iLink 引用有两种实际形态

理想引用消息中，顶层文字 item 的 `refMsg` 包含被引用的完整嵌套 `imageItem`。SDK 能下载这张图，系统计算 SHA-256，再匹配：

- 已发送的外部候选绑定；
- 个人衣橱单品图片锚点；
- 某一页衣橱四格联系表。

这时用户引用衣橱页后说“左上”，系统可以按被引用页的精确格子映射选择，不依赖语义猜测。

另一种真实情况只有：

```text
refMessageId = 123456...
nested imageItem = null
```

当前 SDK 没有“按 refMessageId 查询历史消息内容”的接口，发送图片的响应也没有返回可以建立双向映射的服务端数字消息 ID。服务端只知道“用户引用了某条消息”，不知道原图字节是什么。

### 11.2 为什么本地保存过图片仍然不够

机器人可能发送过很多图片。只有 `refMessageId` 时，本地无法证明用户引用的是哪一张。使用“最近发送图片”作为猜测，在并发、分页和多设备场景下都会选错。

所以当前安全降级是：

- 清除可能过时的外部选择锚点；
- 标记引用待解决；
- 阻止跨来源搭配工具继续执行；
- 请用户重新发送单品图，或在引用的四格图中明确位置且协议真的带图。

这是能力边界，不是提示词能修好的问题。

### 11.3 想彻底支持，需要协议或 SDK 增加什么

至少满足下列一种方案：

1. iLink 提供 `getMessage(refMessageId)`，返回原始 item/media；
2. `sendImage` 返回服务端消息 ID，且入站引用使用同一个 ID；
3. SDK 收到引用时始终展开嵌套媒体；
4. 业务侧发送图片时附带可回传的结构化业务 token。

其中 1 或 2 是最可靠的协议级方案。仅在本地改 Java 解析器，无法凭空获取服务端没有下发的内容。

### 11.4 LLM 如何识别引用图片

LLM 并不直接读取微信的 `refMessageId`。服务端先解析引用、下载真实图片、匹配业务绑定，再把结构化上下文和资产 ID 交给模型。

正确职责是：

```text
协议层证明“引用的字节是什么”
业务层证明“这张图对应哪个用户对象”
LLM 理解“用户想拿它做什么”
```

不能反过来让 LLM 根据一句“这个白色上衣”猜出历史消息来源。

## 12. 历史 Bug：从现象倒推系统为什么要这样设计

下面不是零散修复清单，而是按根因分类。每个案例都回答四个问题：用户看到什么、真正根因是什么、为什么原方案不可靠、什么测试能防回归。

### 12.1 “把裤子提取一下”被当成搭配

**现象**：用户上传含上衣和裤子的图片，说“把裤子提取一下”，路由却进入搭配检索，最终没有创建抠图任务。

**根因**：早期判断把“裤子/上衣”当作搭配信号，且依赖固定词序；“提取 + 裤子”没有形成一个优先级更高的结构化动作。

**修复**：`FashionRequestIntent` 把动作和实体分开解析，`EXTRACT/SAVE` 在路由优先级上先于泛化的 pairing。于是“提取裤子”和“裤子提取”都得到 `EXTRACT + BOTTOM`。

**防回归**：

- `FashionRequestIntentTest.recognizesExtractionRegardlessOfChineseWordOrder`
- `FashionToolRouteSelectorTest.routesNaturalOrderGarmentExtractionToWardrobeIntake`

**工程教训**：关键词本身不是原罪；没有结构、优先级和测试的关键词才危险。高风险动作应先形成小型语法/意图结构。

### 12.2 没有当前图片，却描述出白色 Polo

**现象**：用户当前只发文字或图片下载失败，模型仍根据历史说“图里是一件白色 Polo”。

**根因**：聊天历史里有旧图片描述，模型无法区分“历史语义”与“本轮视觉事实”；提示词要求不是硬证据。

**修复**：

- `ILinkReplyService` 在明确依赖当前附件却没有附件时直接拒绝；
- 有图片时先登记资产，要求 `inspect_image`；
- `VisualEvidencePolicy` 检查工具证据，没有 `IMAGE_INSPECTED` 就压制视觉结论。

**防回归**：`ILinkReplyServiceTest.refusesToDescribeAMissingCurrentAttachmentInsteadOfGuessingFromHistory`，以及 `AiChatService` 的视觉证据测试。

**工程教训**：Prompt 是软约束，证据门禁才是硬约束。模型记得某件事，不代表当前轮已经观察到那件事。

### 12.3 图片和补充文字分成两次回复

**现象**：用户发图后很快说“抠掉上衣”，机器人先回图片识别，再回文字要求，甚至两次回复互相冲突。

**根因**：不同消息独立入队、异步执行；同一用户虽有串行锁，但第一条已经开始后，第二条无法被合并成同一个模型输入。

**修复**：

- 同一用户 2 秒静默、15 秒硬上限；
- 批次保留文字和媒体 item；
- 新输入推进 generation；
- 旧结果发送前失效；
- 批次封口后的新消息进入下一轮。

**防回归**：

- `ILinkTextMessageBatcherTest.quickMessagesAreCombinedAndLatestMessageIsReplyAnchor`
- `hardDeadlineWinsWhenUserKeepsAddingMessages`
- `combinesTextAndMediaInTheSameBatch`
- `ConversationTurnStateMachineTest.newerGenerationInterruptsAnActiveTurnAndRejectsStaleUpdates`

**工程教训**：多模态 Agent 的输入单位不是一条网络消息，而是一个有时间边界的用户意图批次。

### 12.4 草稿重复提交和版本混乱

**现象**：用户重复说一次修改条件，后台生成两份相同版本；用户说“提交原版”，系统却确认最新版。

**根因**：早期只保存“当前结果”，没有来源版本、任务尝试和最终选择的明确关系；工具重试也缺少幂等键。

**修复**：

- 每个成功结果保留为草稿版本；
- 编辑必须指定原图、当前版或第 N 版；
- 同一来源和相同要求重用已有任务；
- 最终确认工具接受明确版本号并校验归属；
- 模糊确认时只追问一个来源问题。

**防回归**：`FashionCoreRepositoryIntegrationTest.keepsMultipleCompletedDraftVersionsAndAllowsConfirmingAnOlderChoice`，并验证重复 revision 返回相同任务。

**工程教训**：用户口中的“第一版”是业务身份，不能只靠消息顺序。版本必须成为一等数据模型。

### 12.5 旧异步任务覆盖新版本

**现象**：用户已经看到第二版，稍后第一版任务才完成，页面/回复又退回旧图。

**根因**：后台完成回调无条件写 `current_cutout_asset_version_id`，没有验证任务是否仍为当前任务。

**修复**：完成事务检查候选状态和任务关系，旧任务可以保留为历史版本，但不能改写当前指针。

**防回归**：`FashionCoreRepositoryIntegrationTest.olderTaskCompletionDoesNotReplaceTheCurrentDraftWhenANewerTaskExists`。

**工程教训**：异步系统不能用“完成时间”推断业务新旧，必须使用版本/代次和条件写。

### 12.6 用户取消后，迟到结果把候选复活

**现象**：用户说“算了”，候选已取消；供应商稍后返回，候选又变成待确认。

**根因**：应用层检查和 SQL 更新之间存在竞态，旧 SQL 只排除 `FINAL_CONFIRMED`，没有把 `REJECTED` 当作不可改终态。

**修复**：

- 任务执行前后检查取消；
- 状态机把 `REJECTED` 设为终态；
- 完成/失败 SQL 只允许从执行中状态更新；
- 过期清理不再把取消终态改写为 EXPIRED。

**防回归**：仓储集成测试覆盖取消幂等、迟到成功和迟到失败。

**工程教训**：`if (not cancelled)` 不是并发安全；真正的保护必须落到带旧状态条件的数据库更新。

### 12.7 语音转写分支丢失 Agent 图片

**现象**：用户用语音说“给灰色 Polo 配裤子”，模型工具生成了图片，但微信只收到文字。

**根因**：语音转写分支调用只返回 `String` 的接口，丢弃了 `AssistantAnswer.artifacts`。

**修复**：语音转写也走 `answerRich`，统一返回文字和产物；固定命令仍只允许手打纯文本，防止语音误触发。

**防回归**：`ILinkReplyServiceTest.voiceTranscriptPreservesAgentGeneratedImageAndFollowUpText`。

**工程教训**：不同输入模态可以共享同一 Agent 输出契约；不要为了入口方便把丰富结果降级成字符串。

### 12.8 引用只有消息 ID，找不到原图片

**现象**：用户引用机器人发过的单品图问搭配，日志只有 `refMessageId`，没有 `imageItem`，系统无法定位图片。

**根因**：当前 iLink SDK/协议没有历史消息反查接口，也没有可关联的出站服务端消息 ID。

**修复**：有嵌套图片时按字节 SHA 和发送绑定精确解析；只有 ID 时阻断旧锚点并请用户重发，绝不按“最近一张”猜。

**防回归**：引用基线 fixture、`ILinkReplyServiceTest.quotedImageCountsAsMediaAndUsesTheImageAgentPath`、联系表引用精确槽位测试。

**工程教训**：协议缺失的信息不能靠 LLM 补全。可靠引用需要消息身份和媒体内容形成可验证链。

### 12.9 衣橱分页“换一批”后没有内容

**现象**：第一页只显示少量图片，用户说“换一批”却没有下一页，或者又显示相同衣物。

**根因**：展示上限、分页游标、已展示排除集合和模型话术没有统一；引用某页时还可能错误使用最近页。

**修复**：

- 每页 4 件，每批最多 5 页，即 20 件；
- 只有剩余结果大于 0 才提示下一批；
- 服务端保存已展示集合并排除重复；
- 引用联系表时激活被引用页的槽位映射，忽略模型猜的旧页码。

**防回归**：`FashionWardrobePreviewSelectionStoreTest` 的跨页、引用字节和槽位测试。

**工程教训**：分页不是一句“下一批”的 Prompt，而是游标、去重、结果总数和引用身份共同组成的状态。

### 12.10 定时任务在重启后重复执行

**现象**：早上 9 点左右同一提醒/Agent 任务执行两次。

**根因**：定时轮询和启动恢复并发，把本次刚领取的 `PROCESSING` 误当作上次进程遗留。

**修复**：启动恢复门禁、一次性同步锁、事务领取和状态条件更新，见第 9.7 节。

**防回归**：

- `WechatReminderDispatcherTest.scheduledPollCannotClaimDeliveriesBeforeStartupRecoveryCompletes`
- `startupRecoveryRunsOnlyOnceWhenReadyEventIsRepeated`
- `ReminderRepositoryIntegrationTest.startupRecoveryImmediatelyReturnsInterruptedProcessingDeliveryToRetry`

**工程教训**：恢复逻辑本身也是并发业务流程，不能假设只会触发一次。

### 12.11 临时候选保留太久，定时 Agent 产生“还有衣服没保存”的错觉

**现象**：用户早已结束操作，定时 Agent 第二天仍从上下文看到旧候选并提醒未加入衣橱。

**根因**：临时工作流保留 24 小时，`FashionAgentWorkflowContextProvider` 会如实把尚未终结的候选重新注入模型。模型不是凭空幻觉，真正错误是过期策略和上下文生命周期不匹配。

**修复**：候选/任务统一 30 分钟；到期物理删除临时记录并级联任务；正式衣橱单品不受影响。

**防回归**：`FashionCoreRepositoryIntegrationTest.deletesExpiredWorkflowStateImmediatelyAndCascadesCutoutTasks`，真实 MySQL 集成测试验证候选与任务删除、衣橱保留。

**工程教训**：很多“模型幻觉”根因其实是系统给了模型过期或错误的事实。先审计上下文，再调 Prompt。

## 13. 当前是多 Agent 吗？什么时候才值得做多 Agent

### 13.1 当前准确描述

当前主链是：

```text
单个对话 Agent
    + 混合动态路由
    + 多个领域 Tool
    + 多个确定性异步 Worker
```

它不是多 Agent。路由器没有自己的 LLM 循环，抠图 worker 没有自主规划，Qdrant 也不是 Agent。

### 13.2 多 Agent 和当前架构的区别

| 维度 | 当前单 Agent + Tool | 多 Agent 协作 |
| --- | --- | --- |
| 规划中心 | 一个主 LLM | 多个独立 LLM/Agent |
| 上下文 | 一份主对话上下文 | 每个 Agent 可有独立上下文 |
| 能力拆分 | 工具组和领域服务 | 角色 Agent，例如视觉、检索、审核 |
| 协作方式 | 主模型直接调工具 | Agent 之间委派、交接、汇总 |
| 主要风险 | 工具选错、循环过长 | 上下文漂移、重复工作、成本和死锁 |
| 适用场景 | 流程明确、动作可做成 API | 任务需要多种开放式研究/审查角色 |

### 13.3 这个项目强行多 Agent 未必更“有含金量”

把 `inspect_image` 包装成“视觉 Agent”、把搜索包装成“检索 Agent”，如果它们仍只是一次函数调用，只会增加延迟和概念包装。

真正有价值的多 Agent 方案应有可验证收益。例如离线公共服装数据治理：

```text
视觉标注 Agent：提出类别和属性
一致性审核 Agent：对照 JSON、图片和 taxonomy 找冲突
检索评估 Agent：用 holdout query 检查召回
发布 Agent：只在门槛满足后生成可应用 correction batch
```

这些角色有不同输入、工具、评价标准和交付物，且人工可审核，才适合多 Agent。在线微信主链追求低延迟和确定性，保留单 Agent 通常更稳。

### 13.4 实习项目的亮点应该怎么表达

含金量不在 Agent 数量，而在你能否说明：

- 为什么需要用户级数据边界；
- 为什么路由只缩小工具范围而不替代 LLM；
- 为什么状态机必须落到数据库条件更新；
- 如何处理异步迟到、重启恢复和 at-least-once；
- 如何证明模型结论有视觉/检索证据；
- 如何对 Qdrant 做 scope filter、MySQL 回查和降级；
- 哪些能力因 iLink 协议限制而不能伪装支持。

这些比“用了三个 Agent 互相聊天”更能体现工程判断。

## 14. 测试、日志和可观测性：怎么证明它不是只能演示

### 14.1 测试金字塔

当前相关测试可以按四层理解：

1. **纯领域单元测试**：意图解析、状态转换、硬条件匹配。
2. **编排测试**：批处理静默期/硬上限、generation、路由工具白名单、证据门禁。
3. **仓储集成测试**：真实 MySQL 外键、事务、跨用户访问、任务领取、版本与过期。
4. **真实依赖探针**：MySQL、OSS、Embedding、Qdrant 和应用运行态；默认可跳过，显式启用时才算外部主链验收。

截至本文基线，最近一次完整验证记录为：

```text
全量测试：730 tests
failures：0
errors：0
skipped：94（主要是需显式启用的真实外部依赖探针）

真实 MySQL 衣橱集成：8 项通过
真实 MySQL 定时任务集成：3 项通过
Flyway schema：V29
健康检查：UP
```

跳过不等于通过。文档和面试中要区分“默认单元回归通过”和“真实外部依赖探针通过”。

### 14.2 一条故障应该查哪些日志

建议按相同 user hash 和时间线串联：

```text
1. iLink 入站 messageId、item type、引用展开情况
2. scoped user、去重和限流结果
3. batch/generation、旧轮次是否 interrupted
4. route signals 和 selectedTools
5. 模型、协议、reasoning、工具轮数
6. tool name、参数摘要、耗时、成功/失败和 evidence
7. candidate/task/version 的状态转换
8. Qdrant vector hits 与硬过滤后数量
9. reply artifact 数量和 iLink 发送结果
```

不要只看最后一条模型回复。很多“模型没找到裤子”的根因可能发生在：

- 路由根本没开放检索工具；
- 锚点来源不明而被门禁阻断；
- Qdrant 没召回；
- 召回后被“深色”硬条件全部过滤；
- 工具返回了图片，但入口分支丢了 artifact；
- 回复生成成功，但 generation 已过期所以被正确丢弃。

### 14.3 日志不能泄露什么

用户 ID 应记录摘要而不是明文；内部 candidateId/wardrobeItemId 可以出现在受控服务日志，但不能展示给微信用户。图片内容、访问密钥、完整 Prompt 和个人信息要按最小必要原则记录。

`FashionToolRouteSelector.debugSignals` 特意只输出路由布尔信号，不输出用户具体衣物描述，这是一种可观测性与隐私之间的折中。

## 15. 当前边界和下一步，不夸大实现

### 15.1 已经成立的能力

- 托管实例 + 终端用户的范围化身份；
- MySQL 会话、衣橱、候选、版本和任务持久化；
- 文字与多模态消息的有界批处理；
- generation 让旧结果失效；
- 结构化意图 + 持久状态的动态工具白名单；
- Spring AI 有界 Tool Calling；
- 衣橱候选/抠图任务状态机；
- 30 分钟临时工作流和永久衣橱分离；
- 用户隔离 Qdrant 检索及 MySQL 降级；
- 有真实嵌套图片时的引用匹配和联系表槽位；
- 视觉/检索/产物证据门禁；
- 定时任务启动恢复门禁。

### 15.2 仍然存在的边界

- 只有 `refMessageId` 的 iLink 引用不能反查原图；
- generation 使旧结果失效，但不保证物理取消上游 HTTP 请求；
- 对话状态机的 TOOL_EXECUTING/WAITING_ASYNC_TASK 尚未覆盖每个真实回调点；
- 极端“外部已发送、数据库未写 SENT”仍可能重复投递；
- 路由规则对长尾中文仍需持续用真实对话集评估；
- Qdrant 降级可以保证可用性，但 MySQL 结构化搜索的语义召回质量较低；
- 当前在线主链是单 Agent，不应包装成多 Agent。

### 15.3 推荐的后续工程顺序

1. 建立脱敏的真实对话回放集，评估路由、工具选择和最终任务成功率。
2. 把 conversation state 的工具执行/异步等待状态接入真实回调，统一 traceId、generation、taskId。
3. 为引用协议增加消息回查或出站消息 ID；协议不支持前保持当前安全降级。
4. 给定时投递增加供应商幂等键/回执查询能力，缩小不可判定窗口。
5. 为 Qdrant 建版本化 shadow collection、离线评估和原子切换，避免在线直接重建。
6. 只有离线数据治理确实需要独立规划角色时，再引入多 Agent。

## 16. 面试时如何用 3 分钟讲清这个项目

可以按“问题—设计—结果—边界”组织：

> 我做的是一个基于 iLink、Spring Boot、Spring AI、MySQL、OSS 和 Qdrant 的微信服装 Agent。难点不是接一个大模型 API，而是让多用户、多模态和异步工具调用长期稳定。
>
> 接入层先把机器人实例和终端用户组合成 scoped identity，同一用户的快速文字/图片按 2 秒静默、15 秒上限合并。每次新输入推进 generation，旧模型请求即使无法物理取消，结果也不会再发送。
>
> Agent 采用混合动态路由：确定性规则和持久业务状态先缩小工具白名单，LLM 再在白名单内选择工具。工具调用有轮次上限、用户权限、数据库状态机和证据门禁，模型不能直接越权写库。
>
> 衣物识别只生成 30 分钟候选，经过用户选择、异步抠图和最终版本确认后才进入永久衣橱。MySQL 是事实源，Qdrant 只做带 appUserId/scope 的语义召回，并回 MySQL 做硬过滤和降级。
>
> 我重点解决过词序路由误判、无图片证据幻觉、多消息重复回复、旧任务覆盖新版、取消后任务复活、引用协议缺少原图以及重启后定时任务重复等问题。最近全量 730 项测试通过，并有真实 MySQL 集成测试。当前诚实边界是只有 refMessageId 时 SDK 无法反查图片，generation 也只是结果失效而不是强杀上游调用。

这段表达比罗列技术栈更有说服力，因为它说明了问题、约束、取舍和验证。

## 17. 源码阅读地图

建议按顺序打开：

### 第一组：入口和一轮对话

1. `admin/ilink/ManagedBotInstanceManager.java`
2. `bot/message/ILinkTextMessageBatcher.java`
3. `bot/message/ConversationTurnStateMachine.java`
4. `bot/service/ILinkReplyService.java`
5. `ai/service/AiChatService.java`

目标：找到 scoped user、batch、generation、媒体解析、历史和最终发送的位置。

### 第二组：路由和 Agent 循环

1. `fashion/domain/FashionRequestIntent.java`
2. `ai/service/FashionToolRouteSelector.java`
3. `ai/service/SpringAiChatCompletionsGateway.java`
4. `ai/orchestration/BoundedToolCallingManager.java`
5. `ai/orchestration/ToolRegistry.java`
6. `fashion/application/FashionAgentWorkflowContextProvider.java`

目标：亲手追踪“把裤子提取一下”和“用个人上衣配外部裤子”分别得到哪些工具。

### 第三组：衣橱状态和持久化

1. `fashion/domain/FashionWardrobeStateMachine.java`
2. `fashion/application/FashionWardrobeIngestionService.java`
3. `fashion/persistence/JdbcFashionWardrobeIngestionRepository.java`
4. `fashion/identity/FashionUserScopeResolver.java`
5. `db/migration/V6__fashion_core.sql`
6. `db/migration/V10__fashion_wardrobe_ingestion.sql`
7. `db/migration/V29__shorten_fashion_workflow_retention.sql`

目标：从 candidate 创建追到正式 wardrobe item，并找出所有带 app_user_id/旧状态条件的 SQL。

### 第四组：RAG 和异步恢复

1. `fashion/application/FashionWardrobeVectorDocumentFactory.java`
2. `fashion/application/FashionSemanticSearchService.java`
3. `fashion/application/FashionReferenceVectorDocumentFactory.java`
4. `fashion/application/FashionReferenceSemanticSearchService.java`
5. `reminder/runtime/WechatReminderDispatcher.java`
6. `reminder/persistence/JdbcReminderRepository.java`

目标：区分事实、索引、任务和缓存，理解为什么每次外部调用都要有恢复策略。

## 18. 两小时学习练习

### 练习一：手推一条请求

对“我发的这条灰裤子，给我配一件外部的夏季深色上衣”写出：

- scoped user ID；
- 本轮 generation；
- `FashionRequestIntent`；
- 路由白名单；
- 需要的持久锚点；
- Qdrant scope；
- MySQL 硬过滤；
- 必须出现的工具证据。

### 练习二：找出不能只靠 Prompt 的规则

至少列出五项。参考答案：跨用户访问、未确认入库、旧任务覆盖、取消终态、当前视觉证据、工具轮数、定时任务领取、深色硬条件。

### 练习三：设计一个故障注入测试

让抠图 t1 比 t2 晚返回，再在 t1 返回前取消候选。断言：

- t1/t2 产物可以被审计；
- current pointer 不回退；
- 候选仍为 REJECTED；
- 不创建 wardrobe item；
- 不向用户主动发送迟到结果。

### 练习四：判断是否需要多 Agent

为“在线微信穿搭”和“离线 639 张公共衣物标注审核”分别画架构。说明前者为什么更适合单 Agent + Tool，后者在什么验收条件下值得拆视觉、审核和发布 Agent。

## 19. 最后的判断框架

以后遇到 Agent Bug，不要第一反应就是“换模型”或“加关键词”。按下面顺序排查：

```text
输入是否完整、是否属于当前批次？
    -> 用户和来源范围是否正确？
    -> 路由是否开放了正确工具？
    -> 模型是否真的调用了工具？
    -> 工具参数和权限是否通过？
    -> 数据库状态是否允许转换？
    -> 异步任务是否被重复/迟到/过期？
    -> Qdrant 是没召回，还是硬过滤后为空？
    -> 最终结论是否有证据？
    -> 回复是否因 generation 过期被丢弃或因协议发送失败？
```

这套顺序把“模型问题”拆成可观察、可测试的工程问题。当前项目最有价值的部分，也正是从一个会调用 API 的 Demo，逐步变成一个知道数据属于谁、动作何时合法、结果凭什么可信、失败后如何恢复的 Agent 系统。
