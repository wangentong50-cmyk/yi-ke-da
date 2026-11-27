# 外部端口、MCP 韧性与安全边界

这一阶段没有把单体拆成微服务，也没有把当前已经稳定的数据库/向量检索强行改成 MCP。目标是把“业务决策”和“外部系统调用”之间的边界变得可替换、可限时、可失败、可测试。

## 1. 当前端口地图

| 能力 | 业务侧端口 | 当前适配器/实现 |
| --- | --- | --- |
| 文本/多模态模型 | `LlmGateway`、`TextChatGateway`、`VisionChatGateway`、`ResponsesGateway` | Spring AI Chat、原生 Responses、视觉 Chat |
| 关系/向量检索 | `Fashion*Repository`、语义检索 Service 边界 | JDBC/MySQL、Qdrant |
| 远程媒体 | `RemoteMediaPort` | `SafeRemoteMediaClient` |
| 可选 MCP 能力 | `McpCapabilityPort` | `McpConnectionManager` |
| 渠道输入输出 | `ILinkReplyService` + `ILinkSendCoordinator` | iLink SDK managed runner |

这里采用“最小端口”而不是给每个类都加一层 interface。已有 `LlmGateway` 和 Repository 已经是端口，不重复造同义类型；这轮只补过去缺失的远程媒体和 MCP 边界。

## 2. MCP 为什么默认关闭且懒连接

如果 Spring 启动时强制连接外部 MCP Server，会出现两个工程问题：

- MCP Server 没启动，整个机器人也无法启动；
- Server 重启后旧长连接已关闭，但 JVM 仍持有失效客户端。

当前策略：

1. `app.mcp.enabled=false` 默认不创建 Manager；
2. 即使开启，也只在第一次 `call` 时初始化 MCP Client；
3. 连接/IO/超时错误时关闭旧 client，重建并重试一次；
4. 业务参数错误不重试，避免重复副作用；
5. Spring AI 自带的 eager MCP client auto-configuration 被关闭，连接生命周期只归当前 Manager 管理。

## 3. 不同能力为什么不能共用一个 300 秒超时

| MCP Capability | 默认硬截止 |
| --- | ---: |
| `WEATHER` | 15 秒 |
| `RETRIEVAL` | 30 秒 |
| `MEDIA_ANALYSIS` | 90 秒 |
| `GARMENT_CUTOUT` | 120 秒 |
| `VIRTUAL_TRY_ON` | 180 秒 |

同步 SDK 调用被放入 Java 21 虚拟线程，并由调用层 `Future.get(deadline)` 加硬截止。超时后会取消任务并刷新 client。部署还可以通过 `app.mcp.maximum-request-timeout` 统一设置上限，某个 capability 不能越过它。

这不是保证上游立即停止计算；它保证本 JVM 不再无限等待。跨系统的“是否真正取消”仍取决于服务端协议是否提供 cancel API。

## 4. 远程图片 URL 的统一威胁模型

图片供应商可能返回临时 URL。直接 `HttpClient.send(URI.create(url))` 会带来：

- `file:`/其他 scheme 读取；
- `127.0.0.1`、内网地址、云元数据地址 SSRF；
- DNS 解析到内网；
- 非标准端口探测；
- 大文件耗尽堆内存；
- HTML/JSON 冒充图片；
- 重定向后进入另一个不安全目标。

`SafeRemoteMediaClient` 现在统一执行：

- 只允许 HTTP/HTTPS，拒绝 URL userInfo；
- 解析全部 A/AAAA 地址并拒绝 loopback、RFC1918、link-local、CGNAT、benchmark、multicast、IPv6 ULA；
- 非显式信任的私有 provider host 只允许 80/443；
- 初始 URL 和 `HttpResponse.uri()` 都重新校验；
- 请求超时、2xx 状态、声明的 Content-Type、Content-Length；
- 流式读取时再次执行最大字节数门禁；
- 返回 `bytes + mediaType + finalUrl`，避免安全封装破坏 multipart 类型语义。

本机契约测试会显式把测试 provider host 加入 trusted set。生产默认不允许私网；只有管理员配置的 provider host 可以作为本地部署例外，这个信任不来自用户输入。

已迁移到统一端口的路径：OpenAI-compatible 生图 URL、异步媒体改图结果、DashScope 生图结果、OpenAI 图片编辑的参考图和结果图。

## 5. HTTP API 与生产 secret

`/api/ilink/**` 和 acceptance API 是开发/验收接口，不是最终用户登录 API。现在：

- `app.api-security.localhost-only=true` 默认仅允许 servlet 的真实 remote address 为 loopback；
- 不读取 `X-Forwarded-For`，避免未配置可信代理时伪造；
- 管理后台继续由 8081 + Spring Security 账号隔离；
- `/actuator/health` 等非 `/api/**` 路径不受这个 filter 影响。

`ProductionSecretValidator` 只在 `prod` profile 启动。启用 AI、图片、Responses、MCP 或持久化时，对应 secret/URL 仍是 placeholder 就直接拒绝启动。`local`/测试 profile 保留“未配置可降级”的 Demo 体验。

## 6. 配置示例

```properties
app.mcp.enabled=true
app.mcp.base-url=http://127.0.0.1:9000
app.mcp.endpoint=/mcp
app.mcp.connect-timeout=10s
app.mcp.maximum-request-timeout=180s

app.api-security.localhost-only=true
```

生产环境若需要经过反向代理暴露 API，不应简单关闭 localhost-only；应先增加正式认证、CSRF/签名策略、可信代理列表与限流，然后再调整边界。

## 7. 当前没有做的事

- 没有把现有 Qdrant/JDBC 检索迁到 MCP；当前本地端口更快且故障面更小。
- 没有让 MCP Tool 自动进入 Agent 的 52 项 Catalog；MCP 是外部适配端口，必须由明确业务适配器包装并通过 Catalog 审核后才能开放给模型。
- 没有把服务拆成 Maven 多模块或微服务；目前模块化单体更适合项目规模。
- DNS 校验和实际连接之间理论上仍有 DNS rebinding 时间窗。高风险生产可进一步使用固定 egress proxy、域名/IP allowlist 或网络层防火墙。
