# 原文优先，由规划器主导颜色语义

## 用户确认的边界

移除规划前按规则拆颜色、改写或拦截原话的步骤。规划器直接理解完整原文；后端保留规划后的色码、品类、证据、排除条件、图片版本和颜色匹配检查。没有删除调色盘、Lab/CIEDE2000、同系/辅色补充或硬条件执行。

## 入口变化

1. StorefrontMessageProcessor不再调用ColorConversationService.prepare/enrich或ColorLongTermPreferenceService.handle；不再替换用户的颜色词、不以局部规则提前追问，也不在完整规划前自动写偏好。
2. StorefrontVisualGuideService直接把payload.prompt放入message，不附加词法解析的已核实颜色线索。其已有LLM负责本轮的单件、互补、整套意图和colors数组；多部位仍交主规划。
3. SpringAiChatCompletionsGateway移除本地ColorIntentResolver前置检查、独立长尾解释及prompt替换。门店请求通过服务器用户/旅程/请求关联回读原始payload.prompt，区分真正用户原话与追加的内部资料；其他渠道回退原有原文入口。
4. LlmToolRoutePlanner不再因局部词法结果拒绝规划，也不附加词法事实。它直接读原话、历史/摘要、当前状态、颜色字典及已有颜色条件。
5. ColorConversationService、ColorLongTailInterpreter、ColorLongTermPreferenceService退出Spring组件扫描，保留为deprecated旧兼容源码。运行入口不再引用它们。旧澄清记录不再用字符串替换恢复用户请求。

没有增加新的颜色LLM阶段。未知色解释合并到已有导购/主规划调用；语音转写本身仍为原有本地ASR，未更换语音模型。

## 结构化颜色合同

两条规划入口共享PlannedColorPolicy.INSTRUCTIONS：

```json
{
  "category": "T_SHIRT",
  "value": "BLACK",
  "operation": "INCLUDE",
  "strength": "HARD",
  "matchScope": "FAMILY",
  "coverage": "PRIMARY",
  "lifetime": "TARGET",
  "evidence": "黑色",
  "requirement": "PREFERRED",
  "relatedPenalty": true,
  "interpretedAlternatives": [],
  "interpretationFamily": ""
}
```

ROUTE schema升级v4，GUIDE_ACTION标记v2，补足此前模型无法明确输出的PREFERRED/REQUIRED、相关降权和0至3候选/原词色系。所有颜色项必须给完整字段，不能依靠后端从句子补出极性、品类或范围。

规划提示明确：换成黑色是动作加BLACK，不是成黑色；白色不好看、换黑T恤、配黑牛仔裤，不能把白色当INCLUDE，也不能把多个部位重复黑色误作单件多色AND。一次性的改选不扩为长期偏好，长期保存由规划器选择现有记忆工具并经过原有核验。

普通未知细色允许规划内给0至3个同系解释；没有可靠细色时明确同系补充。必须或硬排除的未知色、浅红还是点缀等真实歧义由规划器CLARIFY。模型不能凭空生成色值或未知ID。

## 规划后的后端职责

- PlannedColorPolicy校验字段类型、标准码、合法品类、候选同系性、逐字证据、明确色名与色码的一致性和合同冲突；不拆句、不做否定关键词匹配、不改写原文。
- 导购query.color和当前排除必须与对应部位的colors合同一致。换批/照片续接/已有按钮保留条件时，可沿用已保存查询，不能把旧证据伪造成当前声明。
- 导购合同无效走已有一次有界语义修复；主路由合同加入路由修复检查，仍无有效计划时不执行检索。COLOR_PLAN_REJECTED记录原因，避免只有泛化失败文案。
- 已验证条件保存到现有颜色策略JSON并进入当前执行作用域。新目标重置TARGET条件，JOURNEY条件保留；明确更新某部位颜色时移除之前重叠部位的正向TARGET条件，避免TOP旧红色和T_SHIRT新黑色同时生效。
- 颜色下拉框等已确认的结构化选项直接更新类型化条件，不需要再次分析自然语言。
- 数据集查询从已生效合同绑定代表主色，保留近色/同系/辅色排序与真实匹配标记。
- FashionQueryPredicateParser不再从工具keyword中提取颜色；FashionQueryIntentResolver不再扫描keyword猜颜色或颜色排除。颜色只来自模型计划及显式结构化字段；工具不能又用旧词法规则重解释一次。

类型检查不能证明模型对任意复杂自然语言都理解正确。移除前置规则消除了该规则对“换成”的误切风险，模型本身仍可能漏项或选错范围，需要实际语义样本验收；不能把构建成功当语义正确率结论。

## 输入框

同步处理前一条请求的输入框：文字、粘贴及语音派发input时按scrollHeight自动增高，最多约6行/180px并受视口30%限制，超出内部滚动。发送、草稿提交、会话清空后复位，恢复草稿和窗口改变时重新测量。资源版本raw-plan-input-1。

## 数据与检查范围

复用MySQL颜色条件JSON，无新表/迁移，不改历史服装颜色、不重建向量索引、不改写历史请求或自动重放旧澄清。旧错误TARGET条件在新规划覆盖范围内更新，不批量删除历史记录。

本批Maven构建跳过测试，Node --check只检查语法，未新增或运行测试、未发送真实模型/推荐请求。实际语义和输入框布局待用户网页人工验收。

建议重新发送完整原话：白色不太好看，换成黑色短袖T恤，配黑色牛仔裤。应看到原文进入GUIDE_SEMANTICS/主路由，再有分部位BLACK合同与检索，不能再次出现成黑色澄清。淡红/靛蓝仍需真实检查候选同系与替代标注。

## 本地部署

2026-10-23 10:46:22（北京时间）已重启8092门店服务及8081管理端，PID40664。运行包SHA256为657c28405874d42b65451ccce605397b9c1482114c1761a54677f497b4d8e668，与部署元数据一致。健康UP，门店、管理登录、带raw-plan-input-1版本的JS/CSS均返回200，页面已引用新版资源。

MySQL仍为V74，此批无新增迁移。部署前状态备份为target/planner-first-colors-state-backup-20261023-104109.json，部署证据为target/planner-first-colors-deployment-20261023.json。构建和服务可用性检查已完成；未运行自动化测试、未代发真实模型/推荐请求、未做浏览器布局验收。
