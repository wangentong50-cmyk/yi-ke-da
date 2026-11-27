# AI 穿搭向导产品化交接方案

日期：2026-09-28  
产品阶段：单店现场首版，后续扩展会员小程序、门店摄像头和 ERP  
技术基线：现有 Workflow + LLM RoutePlan + 后端能力校验 + MySQL/OSS/Qdrant

## 1. 产品定位

本产品面向服装门店现场顾客，提供从需求理解、穿搭识别、个性化推荐、候选调整、搭配展示到虚拟试穿的完整导购体验。

它同时解决两个问题：

1. 帮助顾客更快找到满意搭配，提高门店选款效率和试穿意愿。
2. 在用户授权的前提下积累风格、颜色、版型、场景、预算和反馈信号，使会员后续推荐逐渐准确。

首版使用门店网页和照片上传。系统内置游客身份、会员账号和偏好库。微信登录、小程序、摄像头和 ERP 通过明确接口后接，不阻塞首版落地。

## 2. 产品边界

### 2.1 首版必须具备

- 门店大屏或平板可访问的正式网页。
- 门店设备注册和门店范围隔离。
- 游客一次性 Journey，结束或超时后自动清理上下文。
- 系统自有会员注册、登录、退出和密码重置基础能力。
- 游客与会员两套独立身份范围。
- 会员长期偏好、历史推荐和收藏搭配。
- 照片上传、服装识别、目标衣物确认和白底处理。
- 挑上衣、挑下装、根据现有单品找搭配、推荐整套等场景。
- LLM 语义规划、必要追问和推荐解释。
- 后端候选、图片、账户、状态、版本和工具权限校验。
- 候选卡片点击、换批、喜欢、不喜欢、调整条件、搭配板和试穿。
- MySQL 持久 Journey、消息、操作和事件；刷新或重启后恢复。
- OSS 保存上传与生成图片；Qdrant 只承担可重建的语义召回。
- 完整的日志、指标、审计、数据保留和删除机制。

### 2.2 首版预留、不强行接入

- 微信 OAuth 和小程序会员身份。
- 门店 ERP 商品、库存、会员、订单和销量数据。
- 实时摄像头拍摄。
- 真实支付、订单创建、退换货和库存扣减。
- 多门店 SaaS 管理后台。

虽然首版是单店，核心业务表和 API 保留 `storeId`，避免后续扩店时重做数据归属。

## 3. 用户和身份模型

### 3.1 门店设备

每块大屏、平板或一体机都有独立 `deviceId`，绑定一个 `storeId`。设备身份只表示请求来自哪家门店和哪台终端，不能充当顾客身份。

设备令牌用于：

- 限定门店商品范围。
- 记录终端健康状态和版本。
- 区分店内设备与普通公网客户端。
- 对设备限流、吊销和审计。

### 3.2 游客

顾客点击“游客体验”后创建新的：

- `visitorId`：本次匿名顾客范围。
- `conversationId`：对话时间线。
- `journeyId`：当前穿搭任务。

门店共用设备不能复用上一个顾客的浏览器身份。每次开始体验生成新的游客身份；点击结束、长时间无操作或店员复位时，立即关闭 Journey、清空 UI 和临时选择。

游客可以在本次 Journey 内获得个性化推荐。游客反馈默认只影响当前会话；只有扫码认领或登录会员后，明确允许迁移的收藏和偏好才写入会员账号。

### 3.3 内置会员

首版由系统自建会员账户，支持用户名或手机号加密码登录。密码使用成熟的自适应哈希算法，禁止明文保存。登录后使用服务器端可撤销会话和安全 cookie。

会员身份至少包括：

- `memberId`：系统稳定主键。
- `storeId`：首店归属或注册来源。
- 登录标识及验证状态。
- 会员状态、创建时间、最后登录时间。
- 偏好授权、照片处理授权和数据保留选择。

未来微信登录通过 `MemberIdentityProvider` 增加 `WECHAT_MINI_PROGRAM` 身份映射，不替换 `memberId`。同一会员可同时拥有本地密码和微信身份。

### 3.4 门店员工与管理员

员工和管理员使用独立角色与后台，不与顾客账号共用权限。首版权限至少分为：

- `CUSTOMER`：使用推荐、保存自己的偏好和收藏。
- `STORE_STAFF`：查看本店商品导入状态、失败任务和匿名运营指标。
- `STORE_ADMIN`：管理设备、目录同步和员工权限。
- `PLATFORM_ADMIN`：系统运维，不默认读取顾客原图。

## 4. 首页和现场用户体验

### 4.1 首页

门店首页只展示顾客可理解的内容：

1. 游客体验。
2. 会员登录。
3. 未来的微信扫码登录入口占位。

登录后展示会员称呼、最近收藏和可选的“继续上次搭配”。游客不会看到其他顾客留下的任何内容。

### 4.2 场景入口

进入后提供以下场景：

- 给身上的上衣搭配下装。
- 给身上的下装搭配上衣。
- 挑选上衣。
- 挑选下装。
- 推荐一套完整穿搭。
- 根据场景推荐，例如上班、约会、旅行、正式活动或日常。
- 会员查看新款和基于历史偏好的推荐。

场景按钮发送结构化业务事件。顾客也可直接说话或输入自然语言，由 LLM RoutePlan 理解。

### 4.3 核心 Journey

```mermaid
flowchart TD
    A[门店首页] --> B{身份}
    B -->|游客| C[创建一次性 visitor/conversation/journey]
    B -->|会员| D[本地账号登录]
    D --> E[读取已授权偏好、收藏和历史信号]
    C --> F[选择推荐场景]
    E --> F
    F --> G{输入来源}
    G -->|上传当前穿搭照片| H[识别人物和可见服装]
    G -->|直接挑商品| I[收集目标类别和场景]
    G -->|自由文本或语音| J[LLM 解析目标与约束]
    H --> K{目标衣物是否唯一可信}
    K -->|否| L[显示识别卡，让顾客点选]
    K -->|是| M[锁定衣物锚点]
    L --> M
    I --> N[形成结构化检索条件]
    J --> N
    M --> N
    N --> O[目录过滤、语义召回、偏好排序和多样性控制]
    O --> P[显示四个不同方向的候选]
    P --> Q{顾客反馈}
    Q -->|选择| R[锁定稳定 candidate/option ID]
    Q -->|换一批| O
    Q -->|颜色/版型/风格调整| N
    Q -->|语音或文字| J
    R --> S[生成搭配板]
    S --> T{满意吗}
    T -->|继续调整| N
    T -->|满意| U{是否试穿}
    U -->|是| V[上传清晰全身照并完成质量检查]
    V --> W[创建幂等试穿任务]
    W --> X[回显试穿结果]
    U -->|否| Y[保存本次搭配]
    X --> Y
    Y --> Z{游客是否扫码认领}
    Z -->|否| AA[结束并按保留策略清理]
    Z -->|是或已经登录| AB[写入会员收藏和授权偏好]
```

## 5. 个性化推荐模型

### 5.1 信号分层

推荐信号分为四类：

| 信号 | 示例 | 默认影响 |
|---|---|---|
| 当前硬条件 | 找下装、不要牛仔、预算上限 | 必须满足 |
| 当前软偏好 | 想休闲、显瘦、颜色亮一点 | 本轮高权重 |
| 明确长期偏好 | 用户说长期喜欢宽松、讨厌荧光色 | 会员高权重 |
| 行为推断 | 点击、停留、换批、收藏、购买 | 按来源和次数逐步增加 |

一次点击不能直接形成强长期偏好。每条偏好保存维度、值、正负方向、来源、置信度、首次时间、最近确认时间和衰减策略。

### 5.2 推荐流水线

```text
LLM 解析意图和软约束
  -> 后端类目、门店、状态和明确排除项过滤
  -> Qdrant 语义召回
  -> 回查 MySQL 权威商品和图片
  -> 搭配协调评分
  -> 会员/本轮偏好重排
  -> 颜色、子类和版型多样性控制
  -> 候选事实校验
  -> LLM 在已验证候选范围内生成解释
```

首屏建议提供四个方向：稳妥搭配、场景匹配、风格变化和探索款。候选必须来自当前可验证目录，LLM 不得编造商品 ID、颜色、材质、价格、库存或购买状态。

### 5.3 反馈设计

推荐卡至少支持：

- 选择这件。
- 换一批。
- 换颜色。
- 换版型。
- 更休闲或更正式。
- 更修身或更宽松。
- 喜欢这类。
- 不喜欢这类。
- 查看搭配效果。
- 穿到我身上。

按钮发送类型化事件；顾客的自由表达继续进入 LLM，不增加关键词路由。

## 6. Workflow 与 LLM 的职责

### 6.1 LLM 负责

- 理解自然语言、语音转写和图片描述中的目标。
- 把模糊表达转为结构化软约束。
- 判断是否缺少必要信息并提出最小追问。
- 在真实候选范围内解释推荐理由。
- 规划下一步需要的领域能力。

### 6.2 Workflow 负责

- 当前 Journey 状态和合法迁移。
- 当前锚点、候选、图片和人物模板版本。
- 并行任务、等待、重试、超时和失败恢复。
- 幂等 operation 和事件投递。
- 刷新、断网和进程重启后的恢复。

### 6.3 后端负责

- 账户、门店、设备、资产和候选所有权。
- 商品、图片、属性、库存和订单事实。
- 工具权限和副作用风险。
- 数据保留、删除、审计和敏感信息保护。
- 防止陈旧推荐或跨用户引用被执行。

## 7. Agent 权限模型

LLM 不获得数据库连接、SQL、文件系统路径或 ERP 凭据。它只能选择后端注册的领域能力，后端根据当前 Journey 编译本轮可用工具。

### 7.1 首版允许的能力

- 读取当前门店可展示商品。
- 读取当前用户已授权的偏好和衣橱。
- 创建检索、推荐、白底处理、搭配板和试穿任务。
- 保存顾客主动提交的反馈、收藏和偏好。
- 查询本人任务状态和资产。

### 7.2 首版禁止的能力

- 执行任意 SQL。
- 删除商品、会员、订单或库存。
- 修改价格、库存、会员等级或订单状态。
- 读取其他顾客照片、会话和偏好。
- 绕过候选 ID、版本、TTL 或 Journey revision。
- 在没有用户确认时创建支付、订单或其他费用动作。

高风险操作即使未来接入 ERP，也必须经过显式用户或店员确认和独立后端授权。

## 8. 目标技术架构

```mermaid
flowchart LR
    subgraph CLIENT[门店与顾客端]
      KIOSK[门店大屏/平板网页]
      MOBILE[未来微信小程序]
      CAMERA[未来摄像头采集]
    end

    subgraph EDGE[Web 接入层]
      WEB[Storefront Web API]
      AUTH[游客/会员/设备认证]
      COALESCE[图片+文字 Turn 合并]
      SSE[SSE/事件游标]
    end

    subgraph CORE[AI 穿搭核心]
      JOURNEY[持久 Journey Workflow]
      CONTEXT[Context Builder]
      ROUTE[LLM RoutePlan]
      VALIDATE[计划/权限/证据校验]
      FASHION[服装领域服务]
      WORKER[异步任务 Worker]
    end

    subgraph DATA[数据层]
      MYSQL[(MySQL 权威事实和状态)]
      OSS[(OSS 原图和生成图)]
      QDRANT[(Qdrant 可重建语义索引)]
    end

    subgraph ADAPTERS[外部适配]
      STANDALONE[首版独立商品目录]
      ERP[未来 ERP Adapter]
      WECHAT[未来微信身份 Provider]
      VENDOR[视觉/试穿模型 Provider]
    end

    KIOSK --> WEB
    MOBILE --> WEB
    CAMERA --> WEB
    WEB --> AUTH
    WEB --> COALESCE
    COALESCE --> JOURNEY
    JOURNEY --> CONTEXT
    CONTEXT --> ROUTE
    ROUTE --> VALIDATE
    VALIDATE --> FASHION
    FASHION --> WORKER
    FASHION --> MYSQL
    FASHION --> QDRANT
    WORKER --> OSS
    WORKER --> MYSQL
    MYSQL --> SSE
    SSE --> KIOSK
    FASHION --> STANDALONE
    FASHION -.未来替换或并行.-> ERP
    AUTH -.未来.-> WECHAT
    WORKER --> VENDOR
```

## 9. 持久 Journey

建议状态：

```text
NEW
  -> COLLECTING_INPUT
  -> ANALYZING_IMAGE
  -> WAITING_GARMENT_CONFIRMATION
  -> SEARCHING
  -> PRESENTING_CANDIDATES
  -> WAITING_REFINEMENT
  -> CANDIDATE_SELECTED
  -> COMPOSING_BOARD
  -> WAITING_SATISFACTION
  -> WAITING_PERSON_TEMPLATE
  -> TRYON_QUEUED
  -> TRYON_RUNNING
  -> SHOWING_TRYON_RESULT
  -> SAVING_RESULT
  -> COMPLETED
```

任意可恢复阶段可进入 `RETRYABLE_FAILURE`；第三方调用结果无法判定时进入 `UNKNOWN`，先查询或对账再决定是否重试。

每次迁移保存：

- storeId、deviceId、visitorId/memberId。
- conversationId、journeyId、revision。
- 触发事件和 clientMessageId。
- operationId 与幂等键。
- 输入图片、锚点、推荐批次和候选稳定 ID。
- 当前状态、结果资产、失败码和时间。

## 10. 数据模型建议

基于现有表扩展或新增以下边界：

| 数据域 | 建议表或概念 |
|---|---|
| 门店与设备 | stores、store_devices、device_sessions |
| 会员身份 | member_accounts、member_identities、member_sessions |
| 授权 | member_consents、media_processing_consents |
| 游客 | visitor_journeys、visitor_claim_tokens |
| 会话 | conversations、conversation_messages |
| Workflow | fashion_journeys、fashion_journey_events、journey_operations |
| Web 可靠性 | web_message_inbox、web_message_outbox、web_delivery_receipts |
| 偏好 | member_preferences、preference_evidence、preference_corrections |
| 推荐评估 | recommendation_exposures、candidate_interactions、recommendation_outcomes |
| ERP 映射 | external_product_mappings、erp_sync_checkpoints、erp_sync_failures |

现有 `fashion_products`、`fashion_product_images`、`fashion_user_profiles`、`fashion_user_preferences`、衣橱、推荐、人物模板和试穿任务继续复用，按新的 account/store/journey 边界补外键和迁移。

## 11. ERP 二次开发边界

业务层只依赖接口，不依赖某家 ERP 表结构：

```text
ProductCatalogPort
  - searchProducts(storeId, criteria)
  - getProduct(productId)
  - listNewArrivals(storeId)

InventoryPort
  - getAvailability(storeId, skuIds)
  - getStoreStock(storeId, skuId)

MemberHistoryPort
  - getPurchaseHistory(memberId)
  - getReturnHistory(memberId)

SalesInsightPort
  - getTopSellers(storeId, timeRange)
  - getCategoryTrend(storeId, timeRange)

OrderIntentPort（后续）
  - createReservation(...)
  - createOrderDraft(...)
```

首版使用 `StandaloneCatalogAdapter` 读取现有 `fashion_products`。未来开发 `ErpCatalogAdapter`、`ErpInventoryAdapter` 等实现即可。ERP 不可用时继续使用最近一次有时间戳的只读目录快照，并在界面明确库存信息可能不是实时值。

ERP 写操作不进入首版。以后需要预留、开单或扣库存时，每个动作都要有明确确认、幂等键、审计记录和对账状态。

## 12. 摄像头与小程序扩展

### 12.1 摄像头

图片来源统一为 `PhotoCapturePort`：

- 首版：`UploadPhotoCaptureAdapter`。
- 后续：`KioskCameraCaptureAdapter`。

摄像头仅在顾客明确点击拍摄后启用。拍摄前显示用途和保留规则，拍摄后先做人物完整度、光线、遮挡和服装可见性检查。保留手动上传作为失败兜底。

### 12.2 小程序

小程序后续承担：

- 微信身份登录。
- 扫码认领门店游客 Journey。
- 查看收藏搭配和试穿图。
- 管理长期偏好和授权。
- 查看已购衣橱并继续推荐。

大屏二维码只包含短期、一次性、可撤销的 claim token，不包含 memberId、照片 URL 或会话内容。

## 13. 门店界面设计原则

正式页面移除“本地 Agent 工作台、端口、共享 Agent”等开发信息，采用全屏门店模式：

- 首页只显示游客体验、会员登录和清楚的隐私入口。
- 每一步只突出一个主要动作和少量替代动作。
- 长任务立即显示已受理、当前阶段和可取消入口。
- 推荐卡同时展示图片、可信属性和简短推荐理由。
- 顾客可全程点击，也可随时用文字或语音补充。
- 点击候选后直接推进到搭配效果，减少重复输入。
- 结束体验时清楚提示照片和临时数据的处理方式。

## 14. 安全、隐私和可靠性

### 14.1 必须满足

- HTTPS、Secure/HttpOnly/SameSite cookie、CSRF 和明确 CORS。
- 密码自适应哈希、登录限速、会话吊销和失败审计。
- store/device/member/visitor/journey 全链路作用域校验。
- 上传文件 MIME、大小、像素、解码和恶意内容限制。
- OSS 私有 bucket、短期签名或后端代理读取、生命周期清理。
- 顾客照片不进入向量库；Qdrant 只保存可重建 embedding 和引用。
- 日志不记录密码、token、完整图片 URL、原始照片或敏感身份信息。
- 顾客可请求删除会员偏好、照片和收藏；删除写审计事件。
- 每个外部副作用带 operationId，重试保持幂等。
- 服务重启后消息、Journey 和异步图片任务可恢复。

游客人物照片建议默认短期保留，具体时长做成门店配置并在隐私提示中明确。会员保存人物模板必须单独取得同意，不能因为登录自动长期保存。

## 15. 可观测性与业务指标

技术指标：

- 请求接收、LLM 规划、检索、白底处理、搭配板和试穿的 P50/P95 时延。
- RoutePlan 失败、修订、澄清和非法引用比例。
- Inbox/Outbox 积压、重复 operation、UNKNOWN 任务和恢复成功率。
- OSS/Qdrant/MySQL/模型供应商可用性。
- 跨作用域拒绝和安全审计事件。

产品指标：

- 首批候选点击率。
- 平均换批次数和顾客纠正率。
- 候选到搭配板、搭配板到试穿、试穿到收藏的转化。
- 任务完成率和平均完成时间。
- 反馈后下一批修正率。
- 会员推荐相对游客推荐的提升。
- 新款曝光、点击和收藏表现。

销售额、库存周转和热销分析在 ERP/订单数据接入后再进入正式指标，首版不使用模拟购买数据宣称商业提升。

## 16. 实施阶段与验收

### 阶段 A：产品地基

工作：

- 建立 store/device/visitor/member/conversation/journey 身份模型。
- 增加内置会员账号、登录、退出、会话和基础偏好管理。
- 建立门店共用设备的开始、结束、超时和复位机制。
- 将 `localchat` 定义为测试适配器，建立正式 `storefront` 模块边界。

验收：

- 连续两位游客不会互相看到对话、候选、照片或偏好。
- 会员登录后只能读取本人数据。
- 游客结束后 UI 和临时选择清空。
- 会员长期偏好在新 Conversation 中仍存在。

### 阶段 B：持久 Workflow 和消息可靠性

工作：

- Web Message Envelope、clientMessageId 和幂等入站。
- 图片与文字 Turn Coalescer。
- MySQL Journey、revision、operation、Inbox、Outbox 和消息时间线。
- SSE 优先、cursor 轮询兜底的事件回传。
- 异步 Worker 租约、重试、UNKNOWN 对账和重启恢复。

验收：

- 图片后补文字可稳定合并为一次多模态意图。
- 刷新、断网或服务重启不会丢失已受理任务。
- 相同请求重试不会生成两份搭配板或试穿图。
- 陈旧 revision 和过期候选被拒绝且不破坏当前状态。

### 阶段 C：正式门店体验

工作：

- 新首页、游客/会员入口和全屏门店界面。
- 多场景推荐入口和结构化反馈按钮。
- 图片识别确认卡、推荐卡、搭配板和试穿步骤。
- 进度、取消、失败恢复、返回和重新开始。
- Visitor Journey 二维码认领协议预留。

验收：

- 顾客不打字也能完成主要流程。
- 自由语音/文字能在任意阶段修正条件。
- 页面不显示工程实现和内部错误。
- 浏览器端无未处理异常，核心流程覆盖桌面和触控屏尺寸。

### 阶段 D：个性化和推荐质量

工作：

- 偏好证据、置信度、衰减、纠正和删除。
- 候选事实治理、类目校验、属性完整度和向量版本。
- 多样性重排和四方向推荐。
- 推荐曝光、反馈、选择和结果数据集。
- 固定图片/描述/用户请求的离线回放评估。

验收：

- 明确排除条件零违规进入首屏。
- 目标上衣/下装类别正确。
- 同色、同版型不会无理由占满首屏。
- 用户明确纠正后，下一批能按修正执行。
- LLM 解释只使用候选真实属性。

### 阶段 E：生产部署和单店试点

工作：

- HTTPS、反向代理、密钥管理、备份、告警和运行手册。
- 门店设备注册、健康检查和远程吊销。
- 数据保留、照片清理和会员删除流程。
- 故障注入、负载测试和真实设备 E2E。

验收：

- MySQL、OSS、Qdrant 和模型短时失败都有明确恢复路径。
- 试点设备在门店网络重连后可恢复 Journey。
- 跨用户、跨门店和越权自动化测试通过。
- 运营人员能定位每个 Journey 的状态和失败原因，但默认看不到顾客原图。

### 阶段 F：后续适配

- 微信小程序身份与 Journey 认领。
- ERP 商品、库存、会员、订单和销量适配器。
- 摄像头照片采集与质量检查。
- 真实库存展示、到店预留或订单草稿。
- 热销、新品和库存结构参与推荐与经营分析。

## 17. 当前代码的复用与改造映射

直接复用：

- LLM RoutePlan、`AgentRoutePlanValidator` 和 `AgentCapabilityCompiler`。
- 服装识别、衣橱、推荐、外部候选、拼接板和试穿领域服务。
- MySQL/Flyway、OSS 资产存储、Qdrant 语义检索。
- 结构化候选 `SelectionAction` 和现有偏好字段。
- turn trace、工具证据和 golden replay 测试底座。

需要演进：

- `localchat`：保留为开发测试入口；正式能力迁入 `storefront` 模块。
- `LocalChatSessionStore`：拆分为设备会话、游客 Journey 和会员会话。
- `LocalChatIngressService`：演进为持久 Web inbox + Turn Coalescer。
- `LocalChatWorkflowActionService`：由 `actionId -> 固定文本` 演进为类型化 Workflow action context。
- `LocalChatEventStore`：演进为完整 Journey outbox/event，不只保存图片完成通知。
- `chat_conversations`：支持多个 conversation、历史列表和 member/visitor 归属。
- `fashion_user_preferences`：补来源、授权、证据、纠正和衰减。

暂时保留 iLink 作为可选渠道和回归参照，不让它继续决定 Web 产品的数据模型。

## 18. 交付物清单

开发完成时应交付：

- 产品流程和异常流程图。
- 数据字典与 Flyway 迁移。
- API 契约和错误码。
- Agent 能力权限矩阵。
- ERP 和身份 Provider 接口定义。
- 游客、会员、店员和管理员 E2E 测试。
- 推荐离线评估集和报告。
- 重启、断网、超时、重复提交和供应商失败测试。
- 部署、备份、恢复、监控和数据删除运行手册。
- 门店试点验收单。

## 19. 最终验收定义

只有同时满足以下条件，首版才能称为可落地单店产品：

1. 门店设备、游客和会员身份完全隔离。
2. 完整 Journey 可持久化、恢复和审计。
3. 自然语言由 LLM 规划，按钮使用结构化事件，后端校验所有副作用。
4. 推荐使用真实目录事实，候选可追溯且具备合理多样性。
5. 照片、搭配板和试穿图的存储、访问和删除规则明确。
6. 顾客无需持续打字即可完成推荐、调整、搭配板和试穿。
7. 会员偏好可查看、修改和删除，新对话可以复用。
8. 服务重启、断网和外部模型失败不会静默丢任务或串用户。
9. 正式 HTTPS 部署、监控、告警、备份和运行手册完成。
10. 在真实门店设备、网络和商品数据上完成端到端试点验收。

完成这十项后，系统才从当前本地工作台升级为可以交给门店使用的 AI 穿搭向导。ERP、微信登录和摄像头随后按照预留端口接入，无需重写 Agent 核心。
