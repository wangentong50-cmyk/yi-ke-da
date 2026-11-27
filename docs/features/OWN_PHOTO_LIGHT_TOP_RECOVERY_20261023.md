# 本人裤子配浅色上衣：确认续接与检索恢复（2026-10-23）

## 实际断点

旅程 `57a1705f-f523-4f7c-b315-bf68126aa6ee`：

1. 19:37:42 导购正确保存目标 `category=TOP, palette=LIGHT`，本人裤子需要颜色确认。
2. 用户确认 `CHARCOAL` 后，识别记录 `d9e68668-bc58-4b15-9e51-0d319d290f7b` 已 READY、revision=2。但确认续接跳过本人照片搭配分支，主路由错选旧商品米白 Polo，调用 `recommend_external_companion_garments`；嵌套 `filters.color=浅色` 未被顶层参数校验捕获，Jackson 构造 FashionCompanionFilters 时抛错，最终被误呈现为 AI 暂时没有响应。
3. 19:38:33 已记录 PHOTO_ANCHOR_BOUND 本人裤子 `tg_915ff1ef439fd2a3d8fe`，但路由又选旧米白 Polo；317 个硬条件匹配最终相容候选 0，与 TOP 锚点再次找 TOP 有关。路由还把“浅色系”误写成 MINIMAL 软风格。
4. 后续“嗯嗯”被解析为 APPROVE，但服务端没有提案，未检索、未生成按钮。颜色确认成功后前端移除待确认气泡，也未在失败时保留对话区继续入口。

库中 WHITE/OFF_WHITE/CREAM/LIGHT_GRAY/LIGHT_BLUE/LIGHT_GREEN/LIGHT_YELLOW 的 TOP 标签合计149行；这是原始标签行数，不代表最终可展示数。本人裤子不需要在现有穿搭样本中存在同款。推荐以本人衣物引用为锚点，独立检索目标上衣，穿搭知识只辅助排序。

## 修改后的流程

原图观察 → 顾客选择保留的衣物 → 必要的颜色/类型确认 → 根据照片ID、版本、衣物anchorId恢复已保存目标 → 锁定 TEMPORARY_GARMENT 本人衣物 → 规划仅提供 search_temporary_garment_candidates → 后端校验引用、目标类别与COMPANION模式 → 独立召回并校验浅色上衣 → 展示真实候选。

- 新增 ConfirmedPhotoMatchContext，只由后端检查过的本人衣物选择设置；规划和工具参数两层校验禁止替换为旧商品锚点，防止来源漂移。
- 这条确认工作流沿用已核验的筛选表与颜色策略，不由第二次主路由重写条件、插入风格或清空明度。身份/版本/TTL仍在实际工具执行时校验。
- 颜色确认按钮和自然语言确认，都能通过 resumeConfirmedPhoto 走同一照片续接；候选为空、规划或工具未完成时，持久化本人衣物及条件，返回 PHOTO_MATCH_CONTINUE 按原条件重试，不重新识别。
- 补齐 targetCategoryCode 和嵌套 filters 的 schema、枚举和执行前校验；浅色属于 LIGHT 明度，不是具体COLOR。错误参数返回 executed=false 供模型纠正，避免进入Jackson构造时中断整轮。
- 对话区在 READY 后保留继续按钮；检索失败显示可重试状态；成功交付候选后隐藏当前页的重复继续提示。刷新仍可从确认记录恢复继续入口。
- 语义 APPROVE 缺提案时不会自行放宽条件；如果存在照片搭配状态，仍提供按原条件重试入口。

## 数据处理

无新增表结构迁移，沿用 Flyway V75。确认颜色、原照片和源数据保留。已备份当前旅程相关记录至 target/own-photo-light-top-state-backup-20261023.json。仅在旧状态版本、原核验条件及空闲队列完全匹配时，移除该次错误路由插入的 MINIMAL 软偏好，并补充已确认 garment-2 的选择标记；没有修改客户真实偏好或商品颜色。

## 构建与交付边界

使用 Maven -Dmaven.test.skip=true package 构建；Node --check 仅做脚本语法检查。未新增或运行测试，未重放顾客请求、模型调用或收费图片任务。服务启动与页面资源检查不等同于真实推荐验收；由顾客在网页进行人工操作。
