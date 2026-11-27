import fs from "node:fs/promises";
import path from "node:path";
import { pathToFileURL } from "node:url";

const artifactModule = process.env.CODEX_NODE_MODULES
  ? pathToFileURL(path.join(process.env.CODEX_NODE_MODULES, "@oai", "artifact-tool", "dist", "artifact_tool.mjs")).href
  : "@oai/artifact-tool";
const { SpreadsheetFile, Workbook } = await import(artifactModule);

const root = "D:/YKD-summer-integration/outputs/fashion-rag-v1.1-20260807";
const r9Root = path.join(root, "phase21-r9-fabric-targeted", "r9-live-export");
const r10Root = path.join(root, "phase22-r10-shadow", "r10-live-export");
const outputRoot = path.join(root, "phase22-r10-shadow", "bounded-review-10");
const imageRoot = path.join(outputRoot, "images");

const readJson = async (file) => JSON.parse(await fs.readFile(file, "utf8"));
const key = (row) => `${row.holdoutNo}|${row.candidateCode}`;
const safeName = (value) => String(value).replace(/[<>:"/\\|?*]+/g, "_").slice(0, 100);

const r9 = await readJson(path.join(r9Root, "final-candidates-r9-0-30.json"));
const r10 = await readJson(path.join(r10Root, "final-candidates-r10-0-30.json"));
const pool = await readJson(path.join(r10Root, "holdout-pool-r10-0-30.json"));
const r9Keys = new Set(r9.map(key));
const r10ByCase = new Map();
for (const row of r10) {
  const rows = r10ByCase.get(row.holdoutNo) || [];
  rows.push(row);
  r10ByCase.set(row.holdoutNo, rows);
}
const r9ByCase = new Map();
for (const row of r9) {
  const rows = r9ByCase.get(row.holdoutNo) || [];
  rows.push(row);
  r9ByCase.set(row.holdoutNo, rows);
}
const top1ChangedCases = [];
for (const caseNo of [...new Set(r10.map((row) => row.holdoutNo))].sort((a, b) => a - b)) {
  const oldRows = [...(r9ByCase.get(caseNo) || [])].sort((a, b) => a.rank - b.rank);
  const newRows = [...(r10ByCase.get(caseNo) || [])].sort((a, b) => a.rank - b.rank);
  const oldTop = oldRows[0]?.candidateCode || "";
  const newTop = newRows[0]?.candidateCode || "";
  if (oldTop !== newTop) top1ChangedCases.push(caseNo);
}

const selected = new Map();
for (const row of [...r10].sort((a, b) => a.holdoutNo - b.holdoutNo || a.rank - b.rank)) {
  if (!r9Keys.has(key(row))) {
    selected.set(key(row), { ...row, reviewReason: "r10 相比 r9 新进入候选集" });
  }
}
for (const caseNo of top1ChangedCases) {
  const top = [...(r10ByCase.get(caseNo) || [])].sort((a, b) => a.rank - b.rank)[0];
  if (top) {
    selected.set(key(top), {
      ...top,
      reviewReason: r9Keys.has(key(top))
        ? "r10 相比 r9 Top1 变化"
        : "r10 新进入候选集并成为 Top1",
    });
  }
}
const rows = [...selected.values()].sort((a, b) => a.holdoutNo - b.holdoutNo || a.rank - b.rank);
if (rows.length !== 10) throw new Error(`Expected 10 bounded review rows, got ${rows.length}`);

const poolByKey = new Map();
for (const item of pool) {
  for (const candidate of item.candidatePool || []) {
    poolByKey.set(`${item.holdoutNo}|${candidate.candidateCode}`, candidate);
  }
}
await fs.mkdir(imageRoot, { recursive: true });
for (const [index, row] of rows.entries()) {
  const source = path.join(r10Root, row.imageFile);
  const imageName = `${String(index + 1).padStart(3, "0")}_${safeName(row.candidateCode)}.png`;
  const destination = path.join(imageRoot, imageName);
  await fs.copyFile(source, destination);
  row.localImagePath = destination;
}

const workbook = Workbook.create();
const summary = workbook.worksheets.add("说明与验收");
const review = workbook.worksheets.add("复评数据");
const rules = workbook.worksheets.add("填写规则");
for (const sheet of [summary, review, rules]) sheet.showGridLines = false;

summary.getRange("A1:H1").merge();
summary.getRange("A1").values = [["RAG v1.1 r10 Shadow 变化候选聚焦复核｜2026-08-07"]];
summary.getRange("A1:H1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 15 }, horizontalAlignment: "center" };
summary.getRange("A3:B11").values = [
  ["复核目的", "只确认 r10 相比 r9 新增候选和 Top1 变化，不重新审核未变化身份"],
  ["复核行数", null],
  ["图片数量", null],
  ["r9→r10 新增 query-candidate 对", 7],
  ["Top1 变化查询", top1ChangedCases.join(", ")],
  ["r10 自动类别违规", 0],
  ["r10 自动空结果回归", 0],
  ["当前状态", "等待人工填写"],
  ["线上状态", "继续服务 ykd_fashion_wardrobe_v1，禁止自动切换"],
];
summary.getRange("B4").formulas = [["=COUNTA('复评数据'!A5:A14)"]];
summary.getRange("B5").formulas = [["=COUNTA('复评数据'!T5:T14)"]];
summary.getRange("A3:A11").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
summary.getRange("A3:B11").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
summary.getRange("A:A").format.columnWidth = 28;
summary.getRange("B:B").format.columnWidth = 72;
summary.getRange("A13:H15").merge(true);
summary.getRange("A13").values = [["人工只填写复评数据的 Y:AB：人工相关性、属性问题、处置、备注。不要修改 A:X 的候选事实、身份和图片。通过后才进入 serving 切换申请。"]];
summary.getRange("A13:H15").format = { fill: "#FFF2CC", wrapText: true, verticalAlignment: "center" };

const headers = [
  "评测编号", "查询编号", "查询文本", "变更原因", "来源范围", "召回通道", "r10排名", "candidateCode",
  "展示名称", "大类", "子类", "颜色", "版型", "图案", "向量分数", "图片SHA256", "本地图片文件",
  "期望大类", "期望条件", "候选图", "保留列", "保留列", "保留列", "保留列", "人工相关性", "属性问题", "处置", "备注",
];
review.getRange("A1:AB1").merge();
review.getRange("A1").values = [["r10 变化候选人工复核（只填写 Y:AB）"]];
review.getRange("A1:AB1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center" };
review.getRange("A2:AB2").merge();
review.getRange("A2").values = [["判断标准：图片是否满足查询的核心类别、颜色、版型/材质和否定条件；只看本行真实切图与查询，不修改事实列。"]];
review.getRange("A2:AB2").format = { fill: "#FFF2CC", wrapText: true };
review.getRange("A4:AB4").values = [headers];
review.getRange("A4:AB4").format = { fill: "#2F75B5", font: { bold: true, color: "#FFFFFF" }, wrapText: true, horizontalAlignment: "center" };

const values = rows.map((row, index) => {
  const detail = poolByKey.get(key(row)) || {};
  const query = pool.find((item) => item.holdoutNo === row.holdoutNo);
  return [
    index + 1, row.holdoutNo, row.query, row.reviewReason, "PUBLIC_REFERENCE", row.retrievalChannel,
    row.rank, row.candidateCode, row.displayName, row.categoryCode, row.subCategoryCode, row.color, row.fitCode,
    row.patternCode, row.relevanceScore, row.imageSha256, row.localImagePath, row.expectedCategory || query?.expectedCategory || "",
    query?.criteriaSummary || "", "已嵌入真实切图", "", "", "", "", "", "", "", "",
  ];
});
review.getRange("A5:AB14").values = values;
review.getRange("A4:AB14").format.borders = { preset: "inside", style: "thin", color: "#D9E2F3" };
review.getRange("A5:AB14").format = { wrapText: true, verticalAlignment: "center" };
review.getRange("A5:AB14").format.rowHeight = 108;
review.getRange("Y5:Y14").dataValidation = { rule: { type: "list", values: ["相关", "部分相关", "不相关", "无法判断"] } };
review.getRange("Z5:Z14").dataValidation = { rule: { type: "list", values: ["无", "品类", "颜色", "版型", "图案", "长度", "材质", "多项"] } };
review.getRange("AA5:AA14").dataValidation = { rule: { type: "list", values: ["保留", "降权", "排除", "需要复核"] } };
review.freezePanes.freezeRows(4);
review.freezePanes.freezeColumns(3);
const widths = [10, 10, 24, 30, 18, 20, 9, 48, 24, 10, 16, 12, 12, 12, 12, 66, 52, 12, 44, 16, 10, 10, 10, 10, 14, 12, 14, 30];
widths.forEach((width, index) => review.getRangeByIndexes(0, index, 14, 1).format.columnWidth = width);

rules.getRange("A1:B1").merge();
rules.getRange("A1").values = [["人工复核口径"]];
rules.getRange("A1:B1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center" };
rules.getRange("A3:B8").values = [
  ["人工相关性", "相关：满足核心查询；部分相关：接近但有一项明显偏差；不相关：核心品类或硬条件错误；无法判断：图片证据不足"],
  ["属性问题", "填写最主要问题；例如品类、颜色、版型、图案、长度、材质或多项"],
  ["处置", "相关通常保留；部分相关通常降权；不相关排除；无法判断写需要复核"],
  ["图片口径", "图片是 r10 Shadow 的真实候选切图，不是 AI 生成图"],
  ["范围口径", "只复核本表 10 行；未变化的候选沿用已有人工证据，不重复要求全量审查"],
  ["完成后", "返回填写后的工作簿；未获得人工确认前，不切换 ykd_fashion_wardrobe_v1"],
];
rules.getRange("A3:A8").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
rules.getRange("A3:B8").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
rules.getRange("A:A").format.columnWidth = 18;
rules.getRange("B:B").format.columnWidth = 100;

for (let index = 0; index < rows.length; index++) {
  const bytes = await fs.readFile(rows[index].localImagePath);
  review.images.add({ dataUrl: `data:image/png;base64,${bytes.toString("base64")}`, anchor: { from: { row: index + 4, col: 19 }, extent: { widthPx: 96, heightPx: 96 } } });
}
const errors = await workbook.inspect({ kind: "match", searchTerm: "#REF!|#DIV/0!|#VALUE!|#NAME\\?|#N/A", options: { useRegex: true, maxResults: 100 }, summary: "r10 bounded review formula scan" });
await fs.writeFile(path.join(outputRoot, "workbook-formula-errors.ndjson"), errors.ndjson || "", "utf8");
const preview = await workbook.render({ sheetName: "复评数据", range: "A1:AB14", scale: 0.7, format: "png" });
await fs.writeFile(path.join(outputRoot, "preview-复评数据.png"), new Uint8Array(await preview.arrayBuffer()));
const xlsx = await SpreadsheetFile.exportXlsx(workbook);
await xlsx.save(path.join(outputRoot, "服装检索RAG-v1.1-r10变化候选-10行-待人工确认.xlsx"));
await fs.writeFile(path.join(outputRoot, "review-manifest.json"), JSON.stringify({
  generatedAt: new Date().toISOString(),
  version: "fashion-rag-v1.1-phase22-r10-bounded-review",
  rowCount: rows.length,
  imageCount: rows.length,
  source: "r10 minus r9 query-candidate identities plus all r10 Top1 changes",
  addedQueryCandidatePairs: 7,
  removedQueryCandidatePairs: 7,
  top1ChangedCases,
  servingCollection: "ykd_fashion_wardrobe_v1",
  shadowCollection: "ykd_fashion_wardrobe_v11_shadow_20260807_r10",
  manualColumns: "Y:AB",
  servingSwitch: "BLOCKED_UNTIL_MANUAL_CONFIRMATION",
}, null, 2), "utf8");
console.log(JSON.stringify({ rowCount: rows.length, imageCount: rows.length, outputRoot, top1ChangedCases }, null, 2));
