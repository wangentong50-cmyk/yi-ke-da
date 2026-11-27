# 长裤检索与回看按钮空结果诊断

## 范围

2026-10-23，旅程 `b1a78815-8add-4039-9d80-060a70ae0e36`。用户确认允许包含已经看过的衣服，但仍须满足灰色或棕色、长裤。本轮只读取日志、数据库和源码；没有修改应用、重启、重放模型或运行测试。

## 实际请求

| 时间 | 请求 | 结果 |
| --- | --- | --- |
| 12:11:15 | `97567097-c3a8-45dc-9af3-fd224e078b2a`：灰色或棕色裤子 | 导购识别 GRAY/BROWN 同组 OR，并保存颜色策略 revision 4；随后要求确认搭配对象 |
| 12:11:34 | `6bc56aea-256e-46fa-ade2-e52da020c298`：搭配对象按钮 | 返回 6 件，包含短裤和长裤；实际检索 `colorConditions=[]` |
| 12:14:26 | `25bc842d-2546-43c8-8654-f964c1afca29`：灰色或者黑色长裤 | 导购识别 GRAY/BLACK 同组 OR，保存 revision 5，但输出 `shape.LENGTH=LONG`；要求再次确认搭配对象 |
| 12:14:44 | `dcc3b5ef-53f0-42e5-b09f-2041cf59bbb4`：搭配对象按钮 | 排除 6 件已看款，结果 0 |
| 12:14:54 | `a1a2f00a-91c7-4570-9378-41a8bff0ef42`：包含看过的按钮 | `excludedShownCount=0`，结果仍为 0 |

注意：最后一次请求的原始提交文字为灰色或黑色，和前一次的灰色或棕色不同。不能声称黑色是后端擅自替换。

## 主因：查询长度与目录值不一致

`StorefrontVisualGuideService.exact` 对 `query.shape` 和 `FashionVisualFeatures.shape` 逐字比较。查询为 `LONG`，目录长裤实际为 `FULL_LENGTH`，因此全部长裤不匹配。

ACTIVE 下装共 297 条：`FULL_LENGTH` 215、`SHORTS_LENGTH` 81、`CROPPED` 1，没有 `LONG`。这只是目录数量，不等于全部符合图片、颜色和搭配条件。已经展示过的“炭灰色宽松阔腿休闲裤”本身就是 `CHARCOAL / FULL_LENGTH / READY`，证明用户指出的长裤确实存在。

两次空结果的结构化扫描均为 `EXHAUSTED`，无扫描预算耗尽。回看按钮确实把排除已看数量从 6 降到 0；所以再次允许重复也无法解决长度不匹配。天气为提示，不是这次全空的原因。

导购 `Query` 检查 shape 维度和代码格式，但没有按品类提供、验证和规范化长度取值。这使模型输出的合法英文代码能够进入执行，却与商品数据语义脱节。不能只把问题归咎于模型，也不能放宽成长短都可。

## 第二处问题：按钮执行没有恢复颜色上下文

`StorefrontMessageProcessor.execute` 为文字消息加载 `ColorPolicyStore` 并打开 `EffectiveColorContext`。

`StorefrontOperationWorker.executeTracked` 的按钮路径只打开预算、用户偏好及视觉上下文，直接调用 `visualGuide.button`，没有加载保存的颜色策略。`EffectiveColorContext.current()` 在无作用域时返回空策略。

因此数据库虽有 GRAY/BROWN 或 GRAY/BLACK 的 OR 合同，搭配对象与回看按钮实际检索 `conditions=[]`，而 `query.color` 为了表达 OR 正确保持空。第一次宽泛结果混入卡其色、灰绿色等候选也和此缺口一致。只修长度仍会留下颜色漏筛风险。

## 修复方向（尚未实施）

1. 规划输入提供按品类划分的属性值字典；规划后校验并规范化同义长度。长裤约束须对应目录的全长裤语义；未知值有界纠错或澄清，不静默当成库存为空。
2. 文字和按钮共享保存的颜色策略与版本校验。包含已看只能取消去重，保持长度、颜色 OR、负条件、锚点和其他条件。
3. 增加最终视觉条件过滤的分项拒绝日志。当前 `RETRIEVAL` 的 `hardMatched=297` 仅对应宽泛目录条件，不能代表经过导购长度过滤后的数量。

## 证据

- `target/pants-refinement-decisions-20261023.json`：相关请求的完整诊断快照。
- `target/pants-refinement-database-examples-20261023.json`：当前数据库的长裤样本。
- 运行进程 PID 8188，11:55:10 启动，包指纹前缀 `32f2a2b0a3b2`；本次请求均正常返回业务空结果。
