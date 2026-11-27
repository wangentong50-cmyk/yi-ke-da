"""Render the real probe's measurements and inspectable model judgments; never changes catalog labels."""
import collections
import html
import json
import pathlib

ROOT = pathlib.Path('target/fashion-guide-quality-20261001')
def read(name):
    return json.loads((ROOT / name).read_text(encoding='utf-8'))
def pct(value):
    return f'{value * 100:.1f}%'
if __name__ == '__main__':
    summary, baseline, visual = read('summary.json'), read('baseline-summary.json'), read('visual.json')
    judgments = collections.Counter(str(item.get('matches')) for row in visual if row['type'] == 'QUERY_IMAGES'
                                    for item in row.get('assessment', {}).get('items', []))
    summary['visualQueryJudgments'] = dict(judgments)
    (ROOT / 'summary.json').write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding='utf-8')
    cards = []
    disagreements = []
    for row in visual:
        if row['type'] != 'BLIND_IMAGE':
            continue
        candidate = row['candidate']
        mark = '类别一致' if row.get('categoryMatch') else '需要复核'
        if not row.get('categoryMatch'):
            disagreements.append(candidate['candidateCode'])
        cards.append('<article><img src="' + html.escape(row.get('image', '')) + '"><h3>'
                     + html.escape(candidate['displayName']) + '</h3><p>' + mark + '</p><p>'
                     + html.escape(candidate['candidateCode']) + '</p><p>目录：'
                     + html.escape(' / '.join((candidate['categoryCode'], candidate['subCategoryCode'], candidate['colorPrimary'], candidate['fitCode'])))
                     + '</p><pre>盲看结果：' + html.escape(json.dumps(row.get('assessment', row.get('error')), ensure_ascii=False, indent=2)) + '</pre></article>')
    query_rows = []
    for row in visual:
        if row['type'] == 'QUERY_IMAGES':
            query_rows.append('<article><h3>' + html.escape(row['query']) + '</h3><pre>'
                              + html.escape(json.dumps(row.get('assessment', row.get('error')), ensure_ascii=False, indent=2)) + '</pre></article>')
    (ROOT / 'visual-review.html').write_text('<!doctype html><meta charset="utf-8"><title>真实召回与视觉复核</title>'
        + '<style>body{font:16px system-ui;background:#f6f2eb;margin:24px;color:#242424}.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:20px}article{background:white;padding:16px;border-radius:12px;overflow-wrap:anywhere}img{width:100%;height:300px;object-fit:contain}pre{white-space:pre-wrap;font:14px system-ui}</style>'
        + '<h1>真实召回与视觉复核</h1><p>视觉模型的独立判断，不是人工金标准。需要复核的条目未自动修改数据库。</p><div class="grid">'
        + ''.join(cards) + '</div><h2>12 组查询图片复核</h2><div class="grid">' + ''.join(query_rows) + '</div>', encoding='utf-8')
    reuse = json.loads(pathlib.Path('target/storefront-cutout-reuse-live-report.json').read_text(encoding='utf-8'))
    tests = json.loads(pathlib.Path('target/cutout-feedback-full-test-summary-20261001.json').read_text(encoding='utf-8'))
    report = f'''# 白底复用、反馈简化和真实召回质量验收

日期：2026-10-01。测试使用隔离游客及公开人物照片；批量评估只读取公开服装库，不改用户记录或目录标签。

## 1. 查明的问题与修复

- 用户原日志两次拼接工具分别约 1.295 秒和 1.539 秒，同一白底衣物已经复用；整轮模型用时约 14.54 秒和 36.47 秒。不能把生成试穿图的调用误判成重复抠图。
- 确定“保留这条裤子/这件上衣”后立即异步准备一次白底图，与 LLM 搜索互补单品并行。
- 明确的网页选款、生成搭配图动作直接进入原有身份/候选/图像校验和拼接器，减少一次无必要的模型规划。自然语言仍由 LLM 规划，没有增加关键词路由。
- 白底缓存先读内存，避免每次状态轮询先从 OSS 读整张图。READY 结果按一小时保留；缓存键是用户、衣物引用、原图 ID、版本和内容哈希，不含互补候选。换上衣复用裤子，原照片或衣物引用变化才重新准备。
- 批量评估发现明确偏好可能被向量分数、多样性压过。现在优先选择完整符合当前版型/风格/季节/场合的候选，在这个集合中做多样化；数量不足才提供符合硬条件的其他备选，并从 MySQL 补查现有完整匹配项。

## 2. 实际换款与界面验收

- 同一公开人物照识别裤子 → 推荐上衣 → 选第一件 → 返回候选 → 选第二件。
- 白底准备次数 **1**；两张搭配图的下装区域逐像素相同，上衣和整张图不同；两套均保存到本轮历史。
- 选款到搭配图返回：第一件 **{reuse['selection_to_board_seconds'][0]} 秒**（包含等待首次白底生成），第二件 **{reuse['selection_to_board_seconds'][1]} 秒**（复用已准备结果）。网络和模型耗时会波动，不承诺固定延迟。
- 浏览器实测四类默认折叠、松紧互斥、只替换一件、撤销恢复原候选和偏好均通过。默认本次生效，会员长期保存仍须另行选择。
- 全量自动化：{tests['tests']} 项，{tests['passed']} 通过，{tests['skipped']} 跳过，失败 {tests['failures']}、异常 {tests['errors']}。跳过项主要是需显式启用的真实外部服务探针；本次召回/视觉探针另行启用执行。

## 3. 衣物属性怎样归总

底层有 **21 类衣物属性 + 3 类识别质量属性**，存储 ID、图片版本、任务 ID 不计入用户喜好。

| 分组 | 底层属性 | 用户界面 |
|---|---|---|
| 类别 | 大类、细分类、目标性别 | 选择保留哪件；不想要此款式 |
| 颜色 | 主色、辅色、点缀色 | 颜色不喜欢 |
| 版型和结构 | 松紧、轮廓、长度、袖型、领型、门襟、裤腿形状 | 太宽松或太紧；其他结构可自然语言补充 |
| 图案和风格 | 图案、风格标签 | 图案或风格不喜欢，展开选实际标签 |
| 穿着条件 | 厚度、透气性、材质、季节、场合、正式度 | 当前候选未提供可靠材质展示，不编造；场合可聊天补充 |
| 识别质量 | 可见状态、可见比例、置信度 | 后端决定是否可用、是否追问 |

候选卡片目前展示颜色、松紧、图案、最多两个风格标签。反馈第一层固定四类：颜色不喜欢；太宽松或太紧；图案或风格不喜欢；和我的衣服不搭。最后一类只拒绝当前候选，不据此猜测长期颜色/材质偏好。

当前实际库中有 9 种风格标签、9 种图案；已补齐复古风、户外风、字母图案、拼色、纹理的通俗显示。638 件单品有材质标签，但属于图像标注推断，不是实物成分认证，不能据此声称准确材质。

## 4. 真实召回评估

库内 {summary['looks']} 套公开参考图、{summary['acceptedGarments']} 件可用单品。固定随机种子、**{summary['distinctQueries']} 组不同属性组合**，调用真实 embedding/Qdrant 和现有 MySQL 混合检索，每组最多四件。结构化字段由测试明确传入，语义查询为完整句子；这不是对 LLM 意图理解的评测。

| 指标 | 结果 | 含义 |
|---|---:|---|
| 非空查询 | {summary['nonEmptyQueries']}/{summary['distinctQueries']} | 测试组合在库中有已知候选 |
| 向量可用 / 返回向量命中 | {summary['vectorAvailableQueries']}/{summary['vectorProducedHitsQueries']} | 不是纯数据库冒充向量检索 |
| 最终返回数 | {summary['returnedCandidates']} | 包含补充的结构化候选 |
| 最终带向量分数的候选 | {summary['returnedVectorCandidates']} | 两条召回通道分开计数 |
| 类别、颜色规则与排除条件符合后端契约 | {pct(summary['hardContractPrecisionAt4'])} | 不是全属性视觉准确率 |
| 当前全部偏好条件命中占比 | {pct(summary['preferredCriteriaHitShare'])} | 少于四个完整匹配时仍可能补充其他备选 |
| 库中有完整匹配却被挤掉的名额 | {summary['missedAvailablePreferenceSlots']} | 本次最直接的排序验收指标 |
| 所有原始属性代码完全相同占比 | 修复前 {pct(baseline['catalogConstraintPrecisionAt4'])} → 修复后 {pct(summary['allExactCodeAttributeHitShare'])} | 比后端色系/别名匹配更严格，不是人工金标准 |
| 原始代码相关集合的平均 Recall@4 | {pct(summary['macroCatalogRecallAt4'])} | 分母为当前已接受目录的相关集合；不代表全市场覆盖 |

硬条件通过不代表人一定喜欢。当前“偏好”仍允许在供应不足时展示其他备选，视觉细分标签与个性化强度还有提升空间。

## 5. 独立视觉复核

实际模型：`{summary['visionModel']}`。独立看 **{summary['blindImages']} 张候选**，不提供目录答案；另外对 **{summary['visualQueryReviews']} 组候选页**根据图片核对查询。

- 盲看类别一致：**{summary['blindCategoryMatches']}/{summary['blindImages']}**。
- 查询图片判断：符合 {judgments.get('True',0)}；不符合 {judgments.get('False',0)}；无法确定 {judgments.get('None',0)}。判断包含可见属性与模型对风格的主观解释，不合并成“系统准确率”。
- 视觉调用/解析失败：{summary['visionErrors']}。单次失败有一次有界重试，仍失败则记录，不伪造成功。
- 类别差异需复核的目录项：{'; '.join(disagreements) or '无'}。短袖衬衫式外搭、针织开衫可能被视觉模型认作普通上衣；仅凭模型分歧不自动改库。
- 这是机器复核，没有人工标注集、盲测顾客满意度或材质实物确认。完整图片与判断见 `target/fashion-guide-quality-20261001/visual-review.html`。
- 最后一次重复召回沿用了上一轮实际视觉调用的判断，并断言 48 张样本身份和 12 个完整候选页均未变化；没有为相同图片反复花费视觉调用，也没有把复用结果算成新样本。

## 6. 当前链路

```mermaid
flowchart TD
  A[本次照片] --> B[视觉识别，保存确切衣物引用]
  B --> C[用户选择保留上衣或下装]
  C --> D[异步准备一次白底图，持久化指针和图片]
  C --> E[LLM 理解目标和偏好，规划互补检索]
  E --> F[向量召回 + MySQL 补查]
  F --> G[校验类别和排除条件，完整偏好优先，再多样化]
  G --> H[候选页]
  H --> I[用户明确选款，后端校验身份和来源]
  D --> J[复用白底衣物 + 当前候选真实像素拼接]
  I --> J
  J --> K[回传并保存本轮搭配历史]
  K --> L[重新选一件]
  L --> H
  H --> M[四类不喜欢，展开具体原因]
  M --> N[本轮反馈，替换这一件，可撤销]
  N --> H
  K --> O[确认复用本次人物照后试穿]
```

## 7. 可复跑入口

- `scripts/test-storefront-cutout-reuse.py`：真实换款复用和历史。
- `FashionGuideQualityLiveProbeTest`：设置 `FASHION_GUIDE_QUALITY=true` 后显式执行；需要本机真实 MySQL、Qdrant、embedding、视觉和 OSS 配置。
- `scripts/render-fashion-guide-quality-report.py`：由测量数据生成本报告和图片复核页。
- 四类反馈截图：`target/feedback-four-groups-20261001.png`；细分截图：`target/feedback-fit-details-20261001.png`。
'''
    path=pathlib.Path('docs/features/CUTOUT_FEEDBACK_RETRIEVAL_20261001.md')
    path.write_text(report,encoding='utf-8')
    print(str(path.resolve()))
