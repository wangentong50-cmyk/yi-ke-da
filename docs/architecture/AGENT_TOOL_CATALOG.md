# Agent ToolCatalog 与结构化路由

这份文档说明工具怎样进入模型上下文，以及结构化路由失败时如何保持后端能力边界。

## 1. 三层职责

| 层 | 事实来源 | 负责什么 |
| --- | --- | --- |
| Tool schema | 各方法的 Spring AI `@Tool`/`@ToolParam` | 模型看到的名称、描述和 JSON 参数结构 |
| Agent policy | `AgentToolCatalog` | 是否属于服装 Agent、领域、风险、证据、路由能力、是否终结工具循环 |
| Runtime discovery | `ToolRegistry` | 找到当前 Spring Context 里真正存在的 Bean/Method/Callback，并校验重复或漏配 |

工具是否属于 Agent 由 `AgentToolCatalog` 决定；`ToolRegistry` 校验实际注册的回调。旧关键词选择器已删除。

## 2. Catalog 中的类型化元数据

每个定义至少包含：

- `Domain`：图片、衣橱、外部检索、搭配、试衣、提醒等业务边界；
- `Risk`：只读、修改用户数据、产生外部副作用；
- `Evidence`：调用前应当具备的用户范围、当前图片、衣橱候选、选中搭配等证据；
- `Capability`：这个工具可以参加哪些窄路由；
- `routeTerminal`：工具成功后是否应该直接结束这一轮，防止模型再次编造或重复调用。

Catalog 不替代数据库权限、状态机或工具内部校验。它是模型拿到工具之前的第一道能力收缩层。

## 3. 一次请求怎样选工具

```mermaid
flowchart LR
    A["当前 Spring Context"] --> B["ToolRegistry 扫描 @Tool"]
    C["AgentToolCatalog 能力包与工具策略"] --> B
    B --> D["去重、漏配校验后的 Callback 集"]
    E["用户消息 + 持久上下文"] --> F["LLM RoutePlan"]
    D --> G["AgentCapabilityCompiler"]
    C --> G
    F --> G
    G --> H["已授权工具集合"]
    H --> J["Spring AI 主模型与工具执行"]
```

`LlmToolRoutePlanner` 根据用户目标与上下文输出 `ROUTE`、`CLARIFY` 或 `ABSTAIN`，以及能力包、工具、引用和步骤。信息不足时，`CLARIFY` 直接向用户追问。`AgentCapabilityCompiler` 依据用户范围、状态、证据和风险校验计划并编译允许集合；工具执行时仍会校验参数、版本与权限。规划器调用失败或输出无效时最多重试一次，持续失败则友好提示稍后继续，不调用主模型或工具。

## 4. 为什么缺能力时 fail closed

规划器提出的工具若未注册或未满足后端能力边界，请求停止执行该计划，不会扩大工具集合。模型服务持续不可用时也不会改用关键词路由。

## 5. 启动期校验

`ToolRegistry` 在根 Context 刷新后扫描：

1. Catalog 中不存在的普通历史工具会被忽略；
2. `fashion.tool` 包里的新 `@Tool` 若没有 Catalog 元数据，应用启动失败；
3. 两个方法使用同一工具名，应用启动失败，不再静默覆盖；
4. 构建 Callback 后再次核对名称集合，防止 Bean 级注册意外带入无关工具。

隔离单元测试仍可使用 Gateway 的 test-only fallback 构造器；生产 Spring Bean 始终优先使用 `ToolRegistry`。

## 6. 维护一个新工具

1. 在受控 Bean 方法上增加 `@Tool` 和完整 `@ToolParam`；
2. 在 `AgentToolCatalog` 增加定义，选择最小风险和证据集合；
3. 选择所属能力包和调用前所需证据；
4. 增加 callback/schema、Catalog 和 RoutePlan 契约测试；
5. 运行 `mvn verify`，确认默认测试不需要凭证或真实数据库。

不要按包名自动授权。

## 7. 当前边界

- Catalog 的 `Evidence` 是结构化政策声明，工具内部的证据与权限校验仍是最终边界。
- 普通闲聊由 RoutePlan 选择空工具集合；高风险工具不能由模型自行授予执行权限。
