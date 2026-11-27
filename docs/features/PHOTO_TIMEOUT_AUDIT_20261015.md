# 最新照片请求超时分析

只读核查2026-10-15 10:44:18上传请求；未修改业务代码、重启服务、终止任务或再次发送私人照片。

## 已确认事实

补充核查时点：2026-10-15 10:52:40，请求仍RUNNING、照片ANALYZING，阶段PHOTO_IDENTIFY。

### 本轮时间拆分

| 节点 | 时间 | 耗时解释 |
|---|---|---|
| 请求入库 | 10:44:18.625652 | 计时起点，不含浏览器上传前段未打点时间 |
| 建立照片识别记录 | 10:44:19.869054 | 距请求入库约1.24秒 |
| 衣物识别等待到期日志 | 10:47:19.896 | 主流程等待约180秒，衣物后台没有完成 |
| 主流程转入人物模板检查 | 10:47:19之后 | 线程快照确认同步卡在人物构图视觉HTTP；起点没有独立日志 |
| 最新只读核查 | 10:52:40 | 总经过约501.37秒，即8分21秒，尚未结束 |
| 等待日志后到核查 | 10:47:19.896—10:52:40 | 约320秒；包含人物检查前准备，不可冒充纯模型耗时 |
| 代码取色、颜色复核、候选检索、生图 | 未到达 | 不能记成已耗时0秒或声称已完成 |

衣物后台识别在主流程等待人物检查时仍进行，两路等待有重叠。不能把识别的总等待时间再与180秒、320秒相加。

- 请求2671ce43-cbea-4adc-a4c5-65371c8e2113仍RUNNING，照片记录ANALYZING，阶段PHOTO_IDENTIFY，尚无衣物识别结果。
- 最新体验没有async_tasks生图记录，没有候选检索或生成图步骤。不是上一轮锚点切换错误，也不是Kitty/TT生图失败。
- 10:47:19日志：Temporary image analysis remains pending，状态RUNNING。
- 线程快照：temporary-garment-analysis在ChatCompletionsVisionGateway.request的HttpClient.send等待；storefront-operation-worker在人物构图检查的同一个HTTP调用等待，调用链为StorefrontMessageProcessor.execute → StorefrontPersonPhotoService.remember → FashionPersonTemplateService.saveFromPhoto → FashionPersonTemplateAnalyzer.analyze → ImageInspectionService.inspectFraming。
- 衣物初次识别配置35秒，普通视觉超时90秒。ILinkReplyService等待衣物识别的IMAGE_ANALYSIS_WAIT实际为180秒。
- 操作预算150秒是协作执行预算，当前两个直接同步HTTP请求没有被它强制中止；租约续期仍让请求保持RUNNING。

## 代码层问题

1. 上游视觉请求没有完成。当前网关在同步client.send(...BodyHandlers.ofString())里等待完整响应。
2. HttpRequest.timeout不能替代覆盖响应正文的硬截止。相同JDK本机回环复现：服务端先返回响应头和部分正文，再延迟正文结束；请求设置350毫秒，实际2544毫秒后仍返回200。辅助实验target/HttpBodyTimeoutProbe.java只调用本机模拟服务，没有请求模型。
3. 180秒衣物等待结束后，上传消息还要同步做人物模板检查，才会保存最终聊天回复。因此“识别仍处理中”的反馈也被第二条视觉请求阻塞。人物照是否可试穿，不应该拖住衣物识别回执。
4. 未完成识别状态缺少强制截止后的持久化收尾，使页面持续得到运行状态。

实际上游是否为正文停滞或持续返回少量数据，仅凭当前日志不能细分；可以确定两条视觉调用在等待，现有超时边界没有让请求及时退出。

## 修复方向（本轮尚未实施）

- 给视觉请求覆盖连接、响应头、完整正文读取的真实截止，超时取消future/关闭订阅；不能只把等待值调大。
- 单独限制初次衣物识别、颜色复核和人物构图检查的时长，并贯穿同一请求剩余预算。
- 衣物仍在分析时立即返回处理中；人物模板检查后台执行，或等真正进入试穿时执行，避免阻塞上传回执。
- 截止后将ANALYZING状态收敛为可重试状态，明确告知上游未完成，保留照片和用户条件。
- 增加“返回响应头后卡住正文”的本地HTTP测试及人物检查慢时的回执测试。
