# Agent TurnContext、generation 与执行追踪

这份文档从底层解释同一用户快速补充消息时，系统怎样区分批次、旧思考和新思考，以及一条请求怎样跨越路由、模型、工具和发送阶段。

## 1. 四个不要混淆的编号

| 字段 | 产生位置 | 生命周期 | 作用 |
| --- | --- | --- | --- |
| `messageId` | iLink 平台 | 单条入站消息 | 协议去重、引用关联 |
| `batchId` | `ILinkTextMessageBatcher` | 一批 2 秒静默期/最长 15 秒内的消息 | 证明哪些文字和媒体被合并为同一轮 |
| `generation` | `ManagedBotInstanceManager` | 同一用户每次新增输入递增 | 判断旧计算结果是否还能发送 |
| `traceId` | `AgentTurnContext` | 一次实际开始执行的 turn | 串起路由、模型、工具、发送日志与指标 |

`batchId` 和 `traceId` 使用随机 UUID，不包含用户信息。`userHash` 是外部用户 ID 的 SHA-256 截断摘要；结构化事件不保存原始 openId 或 managed scoped ID。

## 2. generation 为什么不是取消 HTTP

假设 generation 41 正在调用模型，用户又发来补充，Manager 把当前代次推进到 42：

1. 41 的上游 HTTP 请求可能已经写入 socket，Java 无法保证安全强杀；
2. 42 进入新批次并开始处理；
3. 41 返回后在发送前执行 `isCurrentGeneration(user, 41)`；
4. 当前值已经是 42，因此 41 被标记 `INTERRUPTED`，结果不发给用户。

这叫逻辑中断。它保证用户不会收到旧答案，但不承诺节省已经发生的模型费用。真正的物理取消需要上游 SDK/HTTP 客户端提供可取消句柄，而且仍要保留 generation 门禁处理竞态。

## 3. 上下文怎样跨线程

```mermaid
sequenceDiagram
    participant WX as iLink callback
    participant B as MessageBatcher
    participant E as per-user Executor
    participant M as Manager/StateMachine
    participant L as LLM Gateway
    participant T as ToolCallback
    participant S as SendCoordinator

    WX->>B: message + media
    B->>B: quiet 2s / hard 15s
    B->>E: Batch(batchId)
    E->>M: create AgentTurnContext(traceId,batchId,generation)
    M->>M: PLANNING
    M->>L: synchronous createReply
    L->>L: RouteDecision + model call
    L->>T: tool call
    T->>M: TOOL_EXECUTING
    opt asynchronous job submitted
        T->>M: WAITING_ASYNC_TASK
    end
    L-->>M: reply
    M->>S: RESPONDING + serialized send
    S-->>M: sent
    M->>M: COMPLETED
```

Batcher 自己运行在调度线程，回复运行在按用户分区的 Executor。Manager 在真正执行 `processReply` 时创建不可变 `AgentTurnContext`，并用 `AgentTurnContextHolder.Scope` 安装到当前线程。`try-with-resources` 结束后恢复旧上下文，避免线程池复用导致串用户。

模型 SDK 的工具循环当前与 Gateway 同步运行，因此 ToolCallback 能看到同一个上下文。真正脱离当前线程的图片/抠图后台任务只记录“已提交异步任务”，完成事件属于另一条生命周期，不伪装成仍在同一 ThreadLocal 中。

## 4. 状态机现在真实接了哪些点

```mermaid
stateDiagram-v2
    [*] --> RECEIVING_BATCH
    RECEIVING_BATCH --> QUEUED
    QUEUED --> PLANNING
    PLANNING --> TOOL_EXECUTING
    PLANNING --> RESPONDING
    TOOL_EXECUTING --> TOOL_EXECUTING
    TOOL_EXECUTING --> WAITING_ASYNC_TASK
    WAITING_ASYNC_TASK --> TOOL_EXECUTING
    TOOL_EXECUTING --> RESPONDING
    WAITING_ASYNC_TASK --> RESPONDING
    RESPONDING --> COMPLETED
    RECEIVING_BATCH --> INTERRUPTED
    QUEUED --> INTERRUPTED
    PLANNING --> INTERRUPTED
    TOOL_EXECUTING --> INTERRUPTED
    WAITING_ASYNC_TASK --> INTERRUPTED
```

过去枚举里已经有 `TOOL_EXECUTING` 和 `WAITING_ASYNC_TASK`，但 Manager 没有从 ToolCallback 推进它们。现在：

- 每个 ToolCallback 调用前进入 `TOOL_EXECUTING`；
- Catalog 标记为 `ASYNC_TASK` 的工具成功提交后进入 `WAITING_ASYNC_TASK`；
- 某些工具提交异步任务后模型仍可能再调用状态查询，所以允许从等待重新进入工具执行；
- 模型结果返回后进入 `RESPONDING`，发送成功才进入 `COMPLETED`；
- 新 generation 到来后旧 turn 的发送门禁仍是最终保护。

## 5. 结构化 trace 与指标

`AgentTurnTraceRecorder` 保存最近 5000 个匿名事件，不写用户原文、图片字节、工具参数或模型输出。事件类型包括：

- `PHASE`：状态变化与 reason code；
- `ROUTE`：路由 reason、最高风险、工具数量；
- `MODEL`：协议、成功/失败、总耗时；
- `TOOL`：工具名、成功/失败、耗时；
- `SEND`：渠道发送结果和耗时。

同时写入低基数 Micrometer 指标：

- `agent.turn.events`；
- `agent.route.decisions`；
- `agent.model.duration`；
- `agent.tool.duration`；
- `agent.send.duration`。

指标不使用 userId、traceId、batchId 作为 tag，防止 Prometheus 时序数量无限增长。具体 trace 只放在有上限的内存事件和匿名日志字段里。

## 6. 能解决与不能解决的事情

能解决：

- 证明图片和后续文字是否进入同一批；
- 证明旧 generation 为什么被丢弃；
- 区分路由慢、模型慢、工具慢还是发送慢；
- 让状态机真实反映工具执行和异步等待；
- 防止 ThreadLocal 在线程池中泄漏到下一位用户。

不能单独解决：

- 上游 HTTP 已发出后的强制退款或物理取消；
- JVM 重启后恢复进程内对话状态；业务候选/任务状态仍由数据库负责；
- iLink 只有 `refMessageId` 但无历史媒体查询接口时的原图恢复；
- 后台图片任务的跨进程分布式追踪。若未来拆服务，应把 `traceId` 写进任务/outbox 元数据并接入 OpenTelemetry。
