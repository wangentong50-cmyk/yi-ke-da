# 最近实际顾客会话的 RAG 核验

核验对象为用户本次网页会员的实际记录；通过上一轮日志的匿名用户标识定位账号，再查询该账号各会话的最近请求。未混入独立测试终端结果，未改代码、索引、顾客会话或长期记忆。本轮只读核验。

## 四类场景

以下时间均为 2026-10-07 北京时间。目录入口两项发生在 01:36 修复版重启前，自有照片/换批两项是重启后的实际使用。

| 场景 | 实际时间 / 请求 | 商品检索 | 穿搭 MD |
|---|---|---|---|
| 直接挑上衣 | 01:13:37 / 2205ce6d-cd03-4443-aad8-37379e7b36eb | semanticAvailable=true；有效 semanticHits=0；结构化候选池 325 | RETRIEVED；R022、R016、R007 |
| 从库里选定上衣再找搭配 | 01:14:13 / 85066274-95c1-4749-8cc3-9c8a7c916594；FIND_COMPANION | semanticAvailable=true；有效 semanticHits=0；结构化候选池 297 | RETRIEVED；EXTERNAL_CANDIDATE；R005、R017、R011 |
| 用自己的照片保留裤子、找上装 | 01:43:02 / ad12054b-dc81-4830-9f96-d19ebc5a169a；OWN_MATCH | search_temporary_garment_candidates 已调用；semanticAvailable=true；有效 semanticHits=0；结构化池 325；展示 6 件上装 | RETRIEVED；TEMPORARY_IMAGE；R010、R008、R012 |
| 换一批 | 01:45:52 / b5838954-1e1f-4f33-af39-6a216b781063；MORE_OPTIONS | 再次有 RETRIEVAL；semanticAvailable=true；有效 semanticHits=0；结构化池 325 | RETRIEVED；TEMPORARY_IMAGE；R010、R008、R002 |

实际命中的规则举例：R010“灰色裤子找上衣”、R012“宽松裤子的上衣选择”、R008“黑色裤子找上衣”、R002“同色搭配也可以有层次”、R022“季节建议服从实时天气”、R016“日常休闲多种风格都能成立”。

规则文本包含适用条件与例外。检索命中代表取回建议、注入共享排序约束，不能据此证明每条建议都适用于当前照片或改善最终排序；例如灰色裤子轮也召回了黑色裤子规则，相关性尚有优化空间。

## 商品向量通路的实际问题

`semanticAvailable=true` 表示语义查询通路可用；`semanticHits=0` 是经过资产/分类版本及硬条件校验后的有效数量，不是已持久化的原始 Qdrant 返回数。现有 RETRIEVAL 日志没有分开记录原始向量数量与版本拒绝数，不能从它推断原始向量库完全未返回数据。

当前配置使用 `ykd_fashion_wardrobe_v11_shadow_20260807_r10`，strict-reference-version=true。

对该集合只读核验：

- PUBLIC_REFERENCE / REFERENCE_GARMENT 共 639 条。
- 带 sourceContentHash 的记录数为 0。
- 抽样 250 条全部缺少 embeddingModel、embeddingDimensions、taxonomyVersion。
- 当前代码 currentDocument 在缺少 sourceContentHash 且严格校验开启时返回 false。因此这些旧记录即使由向量查询返回，也不会成为有效召回。
- 现有代码要求内容哈希、模型、维度、分类版本与当前 MySQL 清单匹配，再允许使用向量命中；这是防止旧标签污染推荐的门禁。

结论：四类场景的检索链路有实际启动证据，穿搭 MD 独立检索有正常命中；商品向量检索当前没有提供有效候选，服装图片来自 MySQL 结构化召回与后续排序。不能把“成功推荐六件”当作“商品向量召回已正常生效”的证明。

## 哪些步骤不触发 RAG

- 01:42:49 的照片上传：MY_CLOTHES，仅识别并等待用户选择方向，没有 RETRIEVAL 或 KNOWLEDGE_RETRIEVAL，符合当前流程。
- 01:44:11 的选款：执行已选候选的搭配拼接，没有再次检索商品或 MD，符合选款身份保持要求。
- 拍照、选方向、拼接、试穿不能统称为检索步骤。

## 最新自然语言请求的额外观察

01:46:37“帮我找一批白色的裤子”（854cdc97-98e1-4041-81fb-64c145aed2b7）最终完成，并返回六件下装。实际路由为 TEMPORARY_IMAGE / COMPANION，沿用照片中的条纹短袖作为上装锚点；结构化候选池 49，有效 semanticHits=0，MD 命中 R005、R003、R002。

所以这句被理解为自有照片搭配续接，而不是一次独立的无锚点商品检索。这是实际路由事实；是否与用户当时想保留的上装一致，需要结合使用意图判断，不能仅凭该句断定错误。

## 后续优先修复

1. 按当前 MySQL 权威服饰清单与 FashionReferenceVectorDocumentFactory 生成新版向量文档，补齐四个版本标记；先建新的独立集合，再校验完整性，验证后切换配置。保留旧集合供回退，不关闭严格校验来掩盖问题。
2. 复测四类场景：明确记录原始向量候选、版本拒绝、硬条件拒绝、有效语义命中和结构化补充。对有足够数据的固定查询验收有效 semanticHits>0，不要求所有自然语言查询必定有向量命中。
3. 核对 MD 条件匹配及排序影响，展示实际用到的规则与理由。检索启动、证据适用、最终排序收益应分别评估。

## 证据

- target/recent-customer-rag-audit.json：最近 80 个实际用户请求与检索摘要。
- target/rag-vector-payload-audit.json：商品向量集合元数据、全量条件计数与抽样统计。
- target/runtime/preview-8092.out.log：当前运行版本的实际临时检索、换批与图片拼接日志。

本轮没有重建向量索引、重启服务或发起新的收费模型请求。
