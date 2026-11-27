# 本人旧照片自由对话切换失败：定位记录

日期：2026-10-29。本轮只读取日志、状态和代码，未修改运行代码、数据库或客户会话。

## 请求

- 失败：19:29:56，request `99b212ff-b57c-4af8-89a5-49c515f2b6d8`。原话为“我想要把我自己的衣服找他搭配，你用我自己照片吧，用那个黑白条纹的那个照片，你找一条裤子，最好是深色牛仔裤吧。”本轮无上传、无 imageQuote。
- 对比：19:24:04 目录棕色衬衫找下装返回6件；19:27:08 按已选棕色衬衫继续搭配成功；19:28:33 选款和AUTO_BOARD成功，19:28:41试穿任务已提交。
- 当前运行 PID17312、JAR8ef7525af8bc，与上一轮部署一致；本次不是看错旧服务日志。

## 确认事实

原照片仍存在，19:25:20上传的 observation `75251454-a74d-499b-af9e-42a8dbc03bb6`；上衣为BLACK/STRIPED，confidence=.95、evidence.READY、confirmationFields=[]。照片整体NEEDS_CONFIRMATION来自下装COLOR，不应把它误说成上衣识别失败。最新规划器也取得了该上衣临时引用 `tg_97dfac4f9db5c1682b2b` / `img_9d7d04a673ef` v1。

旧活动任务仍保留目录棕色衬衫，conditions.preserved.origin=QUOTED、id=quoted:0。StorefrontMessageProcessor先offer这个旧任务，随后用“活动任务是否包含QUOTED”决定是否调用visualGuide.handle；因此最新文字切换没有进入导购。最新审计GUIDE_CONTEXT=0、CONFIRMED_PHOTO_ENTRY_HANDOFF=0、CONFIRMED_PHOTO_ORIGIN_BOUND=0，模型输入没有后台已确认本人衣物搭配事实，却仍有棕色衬衫资料。

## 实际失败顺序

1. 规划器选对 search_temporary_garment_candidates、TEMPORARY_IMAGE、目标BOTTOM和照片引用；但preserved.origin=QUOTED。
2. 同时颜色 value=DENIM_BLUE、matchScope=FAMILY，触发SHADE_AS_FAMILY。牛仔蓝是具体色，不是BLUE父色系。
3. 定点颜色纠错改为BLUE/FAMILY、近似项保留DENIM_BLUE和NAVY，未改其他字段。
4. 来源核验因无本轮quote上下文拒绝QUOTED。由于没有ConfirmedPhotoMatchContext，已有后端原件归一化并未生效。
5. 来源冲突触发整份计划重规划，重新输出DENIM_BLUE/FAMILY，已修好的颜色又退回错误形式。
6. 此处直接调用llmToolRoutePlanner.plan，不经过最初的颜色定点修复循环，得到空计划后返回“引用衣物或搭配条件暂未核实完整”。

本次TOOL_INPUT=0、RETRIEVAL_FUNNEL=0；没有进入主模型工具执行和服装检索，不能解释成数据库没衣服或候选返回少。

## 底层问题与调整边界

- 旧活动任务只应作为可供引用的事实，不能凭其来源类型决定新消息必须继续走哪条入口。
- 普通对话切换、照片方向按钮、属性确认续接应先由统一入口确定本轮原件与目标，再共用已验证照片绑定。现有绑定实现只覆盖已进入该作用域的请求。
- 初次规划、来源纠错、工具重规划必须共用完整验证/有限修复流程；已确认的原件和已修正的独立条件不能被整份生成覆盖而不再次验证。
- 不应删掉来源或颜色类型校验。它们此次拦到了真实非法值，缺口在入口分流与纠错衔接。
- 上轮真实测试覆盖了本人照片上传/方向/确认、目录历史选款和引用，但没有覆盖“目录选款→上传试穿照→普通文字切回本人上衣→深色牛仔裤”的交叉序列。不能用之前41项检查声称这一序列已经验收。

后续回归至少加入：目录/引用任务之后切换本人TOP/BOTTOM，切回目录或新引用，再附加具体色/色系/深浅/或者组合；每条验证实际工具执行、原件身份与目标，而不是只验JSON或HTTP200。

证据：`target/own-clothes-freeform-20261029/requests.json`、`latest-events.json`、`state-summary.json`、`comparison.json`。
