# 服装数据主链与公共参考库

## 1. 当前目标

当前版本先把服装数据的“保存、标准化、索引、检索”主链打通，并在已验证的小样本上实现基于搭配证据的
确定性衣橱推荐，不批量导入尚未整理完成的采集目录，也不训练推荐模型。第一波范围是男装的
`TOP`、`BOTTOM`、`OUTERWEAR`；鞋子先保留在原始标注 JSON，暂不进入单品库和向量库。

```text
公共整套 Look 图片 + 标准化 Look JSON
  -> OSS 保存整套图和已完成的单品切图
  -> MySQL 保存 Look、Garment、完整标注和切图状态
  -> MySQL Outbox 记录待索引任务
  -> 百炼 text-embedding-v4 生成 1024 维文本向量
  -> Qdrant 保存可重建的向量与最小业务定位信息
  -> Agent 按私有/公共范围调用检索工具
```

MySQL 是业务事实源，OSS 是图片事实源，Qdrant 只是可重建的检索索引。删除 Qdrant 集合不会删除衣橱或图片，
但需要重新投递索引任务后才能恢复语义检索。

## 2. 私有衣橱与公共参考的边界

| 范围 | MySQL 模型 | Qdrant scope | 修改权限 | 默认查询 |
| --- | --- | --- | --- | --- |
| 用户衣橱 | `fashion_wardrobe_items` | `USER_WARDROBE` | 当前绑定用户 | 是 |
| 公共参考 / 外部图片候选 | `fashion_reference_looks` + `fashion_reference_garments` | `PUBLIC_REFERENCE` | 平台导入流程 | 否 |

普通的“我有哪些衣服”“找我的灰色短袖”只查当前用户衣橱，并强制携带 `appUserId`。
只有用户明确说“公共素材、参考款、搭配案例、找灵感”时，Agent 才调用 `search_fashion_references`。
公共参考不是商品，当前没有价格、库存或购买链接。当前阶段，用户明确要求“找外面的衣服/商品候选”时，
`search_fashion_products` 会在同一份已验收的公共单品数据上提供“外部图片候选”：它只代表可用于视觉匹配、搭配和后续训练准备的图片素材，
不代表真实在售商品，也不会被写入用户衣橱。只有以后接入合法供应商源并补齐价格、库存、来源链接后，才可以作为可购买商品展示。

当前状态：外部图片候选检索已开放，真实商品目录仍关闭。因此 `search_fashion_products` 可以返回纯净数据集中的视觉候选，但不能承诺价格、库存、购买链接或真实在售状态。

### 2.1 检索来源闸门

Agent 在来源明确后，必须给对应工具传入 `sourceScope`：

| sourceScope | 允许调用的范围 | 典型用户表达 |
| --- | --- | --- |
| `PERSONAL_WARDROBE` | `search_wardrobe`、`search_wardrobe_semantic` | 我的衣柜、我已有的衣服、自己衣橱里的 |
| `EXTERNAL_CANDIDATE` | `search_fashion_products` | 外部的、网上找、商品、购买候选、链接 |
| `PUBLIC_REFERENCE` | `search_fashion_references` | 灵感、参考款、公共搭配案例 |

只说“找一件衣服”“帮我找条裤子”时若上下文仍无法确定来源，LLM RoutePlan 应返回 `CLARIFY`，
向用户追问“自己衣柜还是外部候选”，不能直接猜测并查询。工具层缺少或传错 `sourceScope` 会直接返回澄清信息，
不会跨范围读取数据。

## 3. 标签和查询

图片确认入衣橱时会保留自然中文名称、父/子类目、主次颜色、风格、版型、图案、季节、场景、材质、
置信度以及完整识别 JSON。结构化筛选采用 AND 语义，非空条件必须同时满足。

- `search_wardrobe`：明确类目、颜色、风格等结构化条件。
- `search_wardrobe_semantic`：场景化、模糊描述或搭配语义，Qdrant 不可用时降级到 MySQL。
- `show_wardrobe_items`：按相同条件返回个人衣橱图片。
- `search_fashion_references`：只查询公共参考 Look，可同时叠加结构化条件。
- `search_fashion_products`：在 `EXTERNAL_CANDIDATE` 范围下优先召回已导入纯净数据集的外部图片候选并附带单品切图；若平台商品目录有 ACTIVE 商品，再单独列出价格和来源链接。
- `recommend_outfits_from_wardrobe`：选定一件个人衣服后，聚合完成召回、证据反查、衣橱匹配和排序。

Agent 工具结果内部可以携带业务 ID 供下一步 Tool 调用，但微信回复不得显示数据库 ID、UUID、英文枚举或向量分数。

## 4. 本地启动

1. 启动 MySQL 3306。
2. 当 `app.persistence.redis.enabled=true` 时启动 Redis 6379。
3. 启动 Qdrant：

```powershell
docker compose -f infra/qdrant/compose.yml up -d
```

4. 启动 `YkdSummerApplication`。本地配置启用语义检索时，应用通过 Qdrant gRPC 6334 连接容器。

推荐聚合 Tool 只有在 MySQL 持久化、服装语义检索和公共参考库均启用时注册。开发环境至少需要：

```properties
app.persistence.enabled=true
app.fashion.semantic.enabled=true
app.fashion.reference.enabled=true
app.fashion.outfit-recommendation.enabled=true
```

语义查询默认使用 embedding 连接超时 5 秒、读取超时 20 秒、单次尝试；失败时回退到 MySQL 结构化筛选。重复的 Look/Garment 查询会在进程内缓存 60 秒（最多 256 条），缓存只用于降低重复 embedding 延迟，不会放宽来源、类别或否定条件。

`app.fashion.reference.import-enabled` 仍应保持 `false`；启用查询和推荐不等于再次执行数据导入。

Docker 只负责运行 Qdrant 进程并把 6333/6334 映射到本机；Java 仍像连接 MySQL 一样通过端口连接它。
Qdrant 数据使用 Docker volume 持久化，容器停止或 Java 重启不会自动丢失。

## 5. 纯净图片数据集导入

导入默认关闭。需要导入时临时配置：

```properties
app.fashion.reference.enabled=true
app.fashion.reference.import-enabled=true
app.fashion.reference.annotation-file=D:/创意/穿搭图片标准化标注_1.0.0_前3张.json
app.fashion.reference.image-directory=D:/创意
app.fashion.reference.import-limit=3
app.fashion.reference.publish-imported=true
```

启动一次并看到导入完成日志后，把 `import-enabled` 改回 `false`。导入按 `reference_code` 幂等更新，并按
SHA-256 阻止相同图片换文件名后二次入库。只有 `ACTIVE` 素材会进入公共检索。

历史上已对 `wet_001` 至 `wet_012` 的小样本完成真实集成导入；当前已验收的纯净数据集也已完成全量导入：296 个 Look、639 个目标范围单品切图进入 MySQL/OSS，296 条公共 Look 语义索引任务已成功写入 Qdrant。`SHOES` 仍保留在原始 JSON 中，不进入当前外部候选范围。
未通过纯净 preflight 的原始采集目录仍保持关闭，不会因为本次全量导入而自动开放。

用于 12 套样本的真实导入配置必须显式提供切图状态来源；文件实际存在时优先于 JSONL 中陈旧的 `PENDING` 状态：

```properties
app.fashion.reference.included-categories=TOP,BOTTOM,OUTERWEAR
app.fashion.reference.cutout-job-file=D:/小红书/wet/cleaned/jobs.jsonl
app.fashion.reference.cutout-manifest-file=D:/小红书/wet/cleaned/manifest.jsonl
app.fashion.reference.cutout-image-directory=D:/小红书/wet/cleaned/images
```

每一个已完成单品切图会记录独立的 OSS 资产、文件哈希、来源文件名、生成模型、耗时和状态。再次导入相同 Look 时，哈希不变的切图会复用已有 OSS 资产；切图文件暂时消失也不会把已确认的 `READY` 资产降级为 `PENDING`。

全量导入纯净数据集时，建议使用已经通过 preflight 的目录，不再扫描原始采集目录：

```properties
app.fashion.reference.enabled=true
app.fashion.reference.import-enabled=true
app.fashion.reference.annotation-file=D:/小红书/wet/纯净数据_20260801/metadata/穿搭图片标准化标注_纯净套装.json
app.fashion.reference.image-directory=D:/小红书/wet/纯净数据_20260801/原始套装图
app.fashion.reference.clean-dataset-root=D:/小红书/wet/纯净数据_20260801
app.fashion.reference.import-limit=1000
app.fashion.reference.publish-imported=true
app.fashion.reference.included-categories=TOP,BOTTOM,OUTERWEAR
```

导入完成后应把 `import-enabled` 改回 `false`。该过程会把 296 套合格 Look、最多 639 个合格 TOP/BOTTOM/OUTERWEAR
切图保存到公共图片资产和 MySQL，并投递 Qdrant 语义索引任务；它是数据入库和向量索引，不等于已经训练出新的推荐模型。
`015_1_top` 等已排除单品不会进入候选。工具返回这些候选时只附带图片和标注属性，不输出虚构价格、库存或链接。

### 5.1 稳定单品身份回填

纯净数据导入完成后，数据库中的每个 READY 单品必须建立 `job_id + source_number + cutout_sha256` 稳定身份。
身份回填只补身份字段及审计 JSON，不会修改类别、颜色、材质、图片或 Qdrant 向量。

回填前必须确认 clean dataset 与 MySQL 均为 639 条，且切图 SHA、itemIndex、category 一对一匹配。
普通应用启动不会自动执行；一次性操作使用以下配置，完成后保持关闭：

```properties
app.fashion.reference.identity-backfill-enabled=true
app.fashion.reference.identity-backfill-apply-enabled=true
app.fashion.reference.clean-dataset-root=D:/小红书/wet/纯净数据_20260801
```

服务采用事务写入和幂等条件更新。回填后必须达到 `job_id/source_number/annotation_audit_json` 缺失数为
0、READY 切图 SHA 去重数为 639；任何映射冲突都会 fail-closed，不写入数据库。

## 6. 人工标注修正（版本化、可回滚）

人工修正不能直接覆盖纯净 JSON，也不能手工改 MySQL。修正 manifest 必须同时通过：

1. 纯净数据集中的 `jobId`、切图 SHA-256、旧分类和旧材质校验；
2. 当前 MySQL garment 的切图 SHA、旧字段和唯一目标校验；
3. manifest 批次、修正项和人工置信度校验。

当前第一批 4 条高置信度修正位于：
`docs/features/fashion-corrections/20260803-high-confidence-4.json`。
它只修正 3 条牛仔漏标和 1 条西裤误标；9 条中置信度记录不在本批次内。

默认只做 preflight，不写数据库：

```properties
app.fashion.reference.correction-enabled=true
app.fashion.reference.correction-apply-enabled=false
app.fashion.reference.correction-manifest-file=D:/YKD-summer-integration/docs/features/fashion-corrections/20260803-high-confidence-4.json
app.fashion.reference.correction-dataset-root=D:/小红书/wet/纯净数据_20260801
```

确认日志中 `ready=true`、`issues=0` 后，才可以将 `correction-apply-enabled` 临时改为 `true`。
应用过程会写入 `fashion_reference_correction_batches/items` 审计表，并只为受影响 Look 重新投递语义索引任务；
同一 manifest 重跑是幂等的。数据库未完成 preflight 时不会写入任何 garment、OSS 或 Qdrant 数据。

## 7. 基于搭配证据的推荐链

```text
用户选定个人衣橱单品
  -> Qdrant 只召回同类公共 Garment 业务定位
  -> MySQL 批量反查 Garment 所属公共 Look
  -> 聚合同套 TOP/BOTTOM/OUTERWEAR 关系
  -> 只在当前用户衣橱中匹配真实候选
  -> 规则评分、组合去重和多样性排序
  -> 持久化 1 至 3 套推荐快照
  -> 后台先生成真实单品无人物拼接板；只有后续显式启用效果图流程时才调用生图，失败仍回退真实拼接板
  -> iLink 主动回传微信
```

推荐快照使用三张表：

- `fashion_outfit_recommendation_runs`：一次请求及场景、天气和缺失单品结论。
- `fashion_outfit_recommendation_options`：每套方案的排名、分项评分、证据摘要和异步渲染状态。
- `fashion_outfit_recommendation_items`：方案中的真实用户衣橱单品，并固定当时使用的图片版本。

评分由服务端确定性执行，默认考虑公共 Look 证据、场景、季节天气、颜色、风格、版型正式度、用户偏好和
近期重复。属性缺失时该维度不扣分，剩余有效权重重新归一化；LLM 只负责理解请求和解释结果，不重新打分。
如果没有公共证据，不推断用户缺什么；有证据但个人衣橱无法匹配时，才输出具体缺失单品。

推荐和效果图解耦。默认先把真实单品拼接板作为首屏结果；每套图片任务独立经历 `SUBMITTED -> PROCESSING -> SUCCEEDED/FALLBACK/FAILED`；
应用重启会把中断的 `PROCESSING` 恢复为 `SUBMITTED`。图片供应商失败不删除推荐，系统改用用户真实抠图生成搭配板。
默认适配器由 `app.fashion.outfit-recommendation.render-provider=image-edit` 选择；核心服务只依赖
`OutfitRenderService` 接口，后续替换 VTON 或其他效果图供应商不需要修改推荐算法。
最近一次推荐保存在 MySQL，短期聊天记忆清空或应用重启后，Agent 仍能可靠理解“第一套、第二套”。

## 7. 数据治理边界

- 标注契约见 `docs/features/FASHION_IMAGE_ANNOTATION_STANDARD.md`。
- 个人衣橱允许用户修改名称和主观标签；公共素材的客观标注只能由平台流程更新。
- 导入图片在正式环境发布前必须逐张核验来源和使用权；本地样本状态不能自动代表商业授权。
- 推荐排序从 MySQL 用户候选开始，Qdrant 只召回公共搭配证据；RAG/向量召回不能替代用户隔离、业务过滤和确定性评分。
- 当前不上 RAGFlow、不接实时商品价格库存、不训练推荐模型、不自动虚拟试衣，也不实现反馈学习；纯净数据可先作为外部图片候选和语义检索素材。
