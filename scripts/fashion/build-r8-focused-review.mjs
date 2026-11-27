import fs from "node:fs/promises";
import path from "node:path";
import { pathToFileURL } from "node:url";

const artifactModule = process.env.CODEX_NODE_MODULES
  ? pathToFileURL(path.join(process.env.CODEX_NODE_MODULES, "@oai", "artifact-tool", "dist", "artifact_tool.mjs")).href
  : "@oai/artifact-tool";
const { SpreadsheetFile, Workbook } = await import(artifactModule);

const root = "D:/YKD-summer-integration/outputs/fashion-rag-v1.1-20260806/phase20-root-fix-holdout-v7";
const r7Root = path.join(root, "r7-live-export");
const r8Root = path.join(root, "r8-live-export");
const outputRoot = path.join(root, "r8-focused-review-19");
const imageRoot = path.join(outputRoot, "images");

const readJson = async (file) => JSON.parse(await fs.readFile(file, "utf8"));
const key = (row) => `${row.holdoutNo}|${row.candidateCode}`;
const safeName = (value) => String(value).replace(/[<>:"/\\|?*]+/g, "_").slice(0, 100);

const r7 = await readJson(path.join(r7Root, "final-candidates-v7-r7.json"));
const r8 = await readJson(path.join(r8Root, "final-candidates-v7-r8.json"));
const pool = await readJson(path.join(r8Root, "holdout-pool-v7-r8.json"));
const oldKeys = new Set(r7.map(key));
const added = r8.filter((row) => !oldKeys.has(key(row)));
if (added.length !== 19) throw new Error(`Expected 19 query-candidate additions, got ${added.length}`);

await fs.mkdir(imageRoot, { recursive: true });
const rows = [];
for (const [index, row] of added.entries()) {
  const source = path.join(r8Root, row.imageFile);
  const imageName = `${String(index + 1).padStart(3, "0")}_${safeName(row.candidateCode)}.png`;
  const destination = path.join(imageRoot, imageName);
  await fs.copyFile(source, destination);
  rows.push({ ...row, reviewNo: index + 1, imagePath: destination });
}
const dataEnd = rows.length + 4;

const workbook = Workbook.create();
const summary = workbook.worksheets.add("说明与验收");
const review = workbook.worksheets.add("复评数据");
const rules = workbook.worksheets.add("填写规则");
for (const sheet of [summary, review, rules]) sheet.showGridLines = false;

summary.getRange("A1:H1").merge();
summary.getRange("A1").values = [["RAG v1.1 r8 Shadow 新增候选聚焦复核｜2026-08-06"]];
summary.getRange("A1:H1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 15 }, horizontalAlignment: "center" };
summary.getRange("A3:B8").values = [
  ["复核目的", "只确认 r8 相比 r7 新进入某个查询上下文的候选，不重新审核全量数据"],
  ["复核行数", null],
  ["图片数量", null],
  ["自动类别违规", 0],
  ["自动否定条件违规", 0],
  ["当前状态", "等待人工填写"],
];
summary.getRange("B4").formulas = [[`=COUNTA('复评数据'!A5:A${dataEnd})`]];
summary.getRange("B5").formulas = [[`=COUNTA('复评数据'!T5:T${dataEnd})`]];
summary.getRange("A3:A8").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
summary.getRange("A3:B8").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
summary.getRange("A:A").format.columnWidth = 18;
summary.getRange("B:B").format.columnWidth = 62;
summary.getRange("A10:H12").merge(true);
summary.getRange("A10").values = [["人工只填写复评数据的 Y:AB：人工相关性、属性问题、处置、备注。不要修改 A:X 的候选事实和图片身份。确认通过后，才进入 r8 serving 切换申请。"]];
summary.getRange("A10:H12").format = { fill: "#FFF2CC", wrapText: true, verticalAlignment: "center" };

const headers = [
  "评测编号", "查询编号", "查询文本", "变更原因", "来源范围", "召回通道", "排名", "candidateCode",
  "展示名称", "大类", "子类", "颜色", "版型", "图案", "向量分数", "图片SHA256", "本地图片文件",
  "期望大类", "期望条件", "候选图", "保留列", "保留列", "保留列", "保留列", "人工相关性", "属性问题", "处置", "备注",
];
review.getRange("A1:AB1").merge();
review.getRange("A1").values = [["r8 新增候选人工复核（只填写 Y:AB）"]];
review.getRange("A1:AB1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center" };
review.getRange("A2:AB2").merge();
review.getRange("A2").values = [["判断标准：图片是否满足该查询的核心类别、颜色、版型/材质和否定条件；只看本行图片与查询，不修改事实列。"]];
review.getRange("A2:AB2").format = { fill: "#FFF2CC", wrapText: true };
review.getRange("A4:AB4").values = [headers];
review.getRange("A4:AB4").format = { fill: "#2F75B5", font: { bold: true, color: "#FFFFFF" }, wrapText: true, horizontalAlignment: "center" };

const values = rows.map((row) => {
  const query = pool.find((item) => item.holdoutNo === row.holdoutNo);
  return [
    row.reviewNo, row.holdoutNo, row.query, "r8 相比 r7 新进入该查询候选集", "PUBLIC_REFERENCE", row.retrievalChannel,
    row.rank, row.candidateCode, row.displayName, row.categoryCode, row.subCategoryCode, row.color, row.fitCode,
    row.patternCode, row.relevanceScore, row.imageSha256, row.imagePath, row.expectedCategory || query?.expectedCategory || "",
    query?.criteriaSummary || "", "已嵌入真实切图", "", "", "", "", "", "", "", "",
  ];
});
review.getRange(`A5:AB${dataEnd}`).values = values;
review.getRange(`A4:AB${dataEnd}`).format.borders = { preset: "inside", style: "thin", color: "#D9E2F3" };
review.getRange(`A5:AB${dataEnd}`).format = { wrapText: true, verticalAlignment: "center" };
review.getRange(`A5:AB${dataEnd}`).format.rowHeight = 108;
review.getRange(`Y5:Y${dataEnd}`).dataValidation = { rule: { type: "list", values: ["相关", "部分相关", "不相关", "无法判断"] } };
review.getRange(`Z5:Z${dataEnd}`).dataValidation = { rule: { type: "list", values: ["无", "品类", "颜色", "版型", "图案", "长度", "材质", "多项"] } };
review.getRange(`AA5:AA${dataEnd}`).dataValidation = { rule: { type: "list", values: ["保留", "降权", "排除", "需要复核"] } };
review.freezePanes.freezeRows(4);
review.freezePanes.freezeColumns(3);
const widths = [10, 10, 22, 28, 18, 20, 8, 44, 22, 10, 15, 12, 12, 12, 12, 66, 48, 12, 38, 16, 10, 10, 10, 10, 14, 12, 14, 28];
widths.forEach((width, index) => review.getRangeByIndexes(0, index, dataEnd, 1).format.columnWidth = width);

rules.getRange("A1:B1").merge();
rules.getRange("A1").values = [["人工复核口径"]];
rules.getRange("A1:B1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center" };
rules.getRange("A3:B7").values = [
  ["人工相关性", "相关：满足核心查询；部分相关：接近但有一项明显偏差；不相关：核心品类或硬条件错误；无法判断：图片证据不足"],
  ["属性问题", "填写最主要问题；例如品类、颜色、版型、材质、长度或多项"],
  ["处置", "相关通常保留；部分相关通常降权；不相关排除；无法判断写需要复核"],
  ["图片口径", "图片是 r8 Shadow 的真实候选切图，不是 AI 生成图"],
  ["完成后", "仅这 7 行作为 r8 切换前的局部人工门禁，不要求重新审查全量 639 件"]
];
rules.getRange("A3:A7").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
rules.getRange("A3:B7").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
rules.getRange("A:A").format.columnWidth = 18;
rules.getRange("B:B").format.columnWidth = 100;

for (let index = 0; index < rows.length; index++) {
  const bytes = await fs.readFile(rows[index].imagePath);
  review.images.add({ dataUrl: `data:image/png;base64,${bytes.toString("base64")}`, anchor: { from: { row: index + 4, col: 7 }, extent: { widthPx: 96, heightPx: 96 } } });
}
const errors = await workbook.inspect({ kind: "match", searchTerm: "#REF!|#DIV/0!|#VALUE!|#NAME\\?|#N/A", options: { useRegex: true, maxResults: 100 }, summary: "r8 focused review formula scan" });
await fs.writeFile(path.join(outputRoot, "workbook-formula-errors.ndjson"), errors.ndjson || "", "utf8");
const preview = await workbook.render({ sheetName: "复评数据", range: `A1:AB${dataEnd}`, scale: 0.7, format: "png" });
await fs.writeFile(path.join(outputRoot, "preview-复评数据.png"), new Uint8Array(await preview.arrayBuffer()));
const xlsx = await SpreadsheetFile.exportXlsx(workbook);
await xlsx.save(path.join(outputRoot, "服装检索RAG-v1.1-r8新增候选-19行-待人工确认.xlsx"));
await fs.writeFile(path.join(outputRoot, "review-manifest.json"), JSON.stringify({
  generatedAt: new Date().toISOString(), version: "fashion-rag-v1.1-phase20-r8-focused-review",
  rowCount: rows.length, imageCount: rows.length, source: "r8 minus r7 query-candidate keys; r8 net row increase is 6 and 13 old query-candidate keys were removed",
  servingCollection: "ykd_fashion_wardrobe_v1", shadowCollection: "ykd_fashion_wardrobe_v11_shadow_20260806_r8",
  manualColumns: "Y:AB", servingSwitch: "BLOCKED_UNTIL_MANUAL_CONFIRMATION"
}, null, 2), "utf8");
console.log(JSON.stringify({ rowCount: rows.length, imageCount: rows.length, outputRoot }, null, 2));
