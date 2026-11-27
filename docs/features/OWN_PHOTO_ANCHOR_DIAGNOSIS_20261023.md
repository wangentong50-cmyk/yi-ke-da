# 试穿人物照转为自有衣物搭配：日志诊断

## 用户意图

用户确认希望保留最近上传的本人照片里的上衣，再推荐裤子；不是复用旧目录衬衫，也不是查询已保存的个人衣橱。

## 已确认的请求链

旅程 `1da236f3-ce46-4365-bd7b-377f4b7c8f1b`，本地时间 Asia/Shanghai。

| 时间 | 请求 | 实际结果 |
| --- | --- | --- |
| 17:49:20 | `2d56f989-8648-442e-a1e4-6dbb760fd6b6` | 选择目录短裤，与已选米灰色格纹衬衫生成搭配板 |
| 17:49:38 | `0140777a-2006-46a1-8d3e-7239bddf9d0f` | 上传照片，`photoPurpose=TRY_ON`，`workflowAction=TRY_ON_SELECTED_OUTFIT` |
| 17:49:41 | 同上 | 人物模板检查 READY；日志明确 `Skipping garment-only auto analysis for trusted storefront try-on photo` |
| 17:50:37 | 同上产生的任务 | 整套试穿完成，视觉审核 PASS |
| 17:54:58 | `65fbbd0c-a52a-4508-a232-fe6e9acd5963` | 用户说“用我自己照片的上衣……搭配个裤子……最好是短裤短一点的” |
| 17:55:01 | 同上 | 规划正确输出 PHOTO_CONTINUE / COMPANION / EXPLICIT；后端返回“搭刚选的米灰色格纹衬衫 / 单独挑条裤子” |

服务仍运行最终部署的 `e9d318707392` 包，PID23572。此次不是旧包未重启。

## 数据实际保存到哪里

`storefront_current_person_photo` 有本旅程当前原照片记录：

- 图片 `img_a9860b154c95`，版本1。
- 人物模板 `00e4c706-16c6-4f59-bb1b-73f01459f48f`，质量 READY。
- 更新于17:49:40，本记录有效期到18:42:01；不是自动保存全天。

`fashion_photo_recognitions` 中本旅程没有衣物识别记录。导购实际模型输入中 `photoAnchor={}`；`retainedGarments` 仍是目录格纹衬衫、米白短裤、米白工装裤。

上下文里存在 `currentJourneyPhoto` 元数据，角色文字为 `CURRENT_PERSON_AND_CLOTHES`，但没有提供照片中的可执行衣物引用。该名称容易误导：照片可用不等于衣物已识别。本轮纯文字请求也没有把原照片像素传给导购模型。

## 具体在哪层出错

### 1. 试穿流程只完成了人物照准备

`ILinkReplyService` 的可信试穿照片分支有意跳过通用衣物识别，避免上传人物照时被衣物描述流程截获。这个分支让试穿成功，但后续没有“用户明确改用照片内衣物时，识别已保存原图”的衔接。

### 2. 规划器本轮理解正确

17:54:58请求模型返回：

```json
{
  "action": "PHOTO_CONTINUE",
  "searchScope": "COMPANION",
  "anchorIntent": "EXPLICIT",
  "anchorEvidence": "用我自己照片的上衣",
  "query": {
    "category": "SHORTS",
    "intent": "保留用户自己照片里的上衣，搭配短裤，希望短一点"
  }
}
```

没有可复制的照片衣物引用，模型也没有输出有效 `anchorReferenceId`。这一步不能靠想象构造引用。此次没有证据说明它把自己的上衣理解成旧目录衬衫。

### 3. 后端把“照片衣物尚未识别”退回了目录选款问题

`StorefrontVisualGuideService.photoReference` 只找已选/活动临时衣物，或者恢复已有的照片识别结果；不把当前人物照自动识别为衣物。

`anchorQuestion` 中 `photoReference` 为空，`explicitPhoto` 无法通过，但旧目录衬衫还存在。通用追问逻辑仅生成旧目录衬衫和独立挑裤子两个按钮，提前返回，未进入 PHOTO_CONTINUE 的后续处理。

实际证据 `ANCHOR_CONFIRMATION`：

```json
{
  "proposedAction": "PHOTO_CONTINUE",
  "proposedIntent": "EXPLICIT",
  "currentEvidenceVerified": true,
  "optionCount": 2,
  "state": "AWAITING_CUSTOMER"
}
```

本请求没有 TOOL_INPUT、短裤召回或商品过滤事件。因此是检索前衔接错误，并非短裤库存或向量召回问题，也没有实际用旧衬衫执行这一轮检索。

新增筛选核验虽通过，但它主要检查筛选提案和条件合并，未验证“本轮锚点来源发生改变且已绑定真实照片衣物”；不能替代引用解析。

### 4. 后续咨询又被拉回选款

17:56:55的请求把日志问题本身提交到门店聊天。模型首轮正确输出 OTHER，并描述用户在质疑照片来源；因为存在旧衣物，后端 OTHER 复核提示又把它拉成 CLARIFY，随后同样返回旧衬衫按钮。这是独立的导购拦截边界问题。

## 应修复的衔接

1. 保存并传递明确的锚点来源：目录 / 上传照片 / 个人衣橱，含照片ID、版本、保留部位、实际衣物引用。
2. 用户已明确使用原照片上衣时，读取同旅程、同用户的有效原图；没有衣物识别结果则进入识别状态，再绑定真实上衣引用。不要改用生成的试穿图识别“原有衣服”。
3. 识别完成后保留短裤及其他有效条件，切换到照片搭配流程；旧目录衬衫仍可保留历史，但不成为本轮默认锚点。
4. 只有照片中同部位多件衣服等确有歧义时才询问具体衣物；缺少照片衣物数据不能变成目录锚点追问。
5. 新上传并明确接受为当前原图后刷新照片锚点版本；本人现实换衣或生成试穿图不会自动证明原有衣物变化。当前人物照更新已有保护逻辑，不能假定任何上传都会替换已 READY 人物模板。
6. 对咨询、解释、问题反馈保留 OTHER 交接，不能仅因历史有选款就强制重新导购。
7. 上下文显式区分 `personPhotoAvailable` 与 `garmentRecognitionStatus`；日志记录期望来源、实际来源、缺失引用和识别状态，便于区别理解错误与执行衔接错误。

本轮仅完成源码/数据库/日志诊断，未改应用源码、重启服务、执行模型重放或新图像任务。

原始请求与决策证据保存在 `target/own-photo-anchor-requests-20261023.json` 和 `target/own-photo-anchor-decisions-20261023.json`，包含用户数据，作为本地诊断材料。
