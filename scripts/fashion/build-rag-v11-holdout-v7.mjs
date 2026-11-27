import fs from "node:fs";
import path from "node:path";

const repoRoot = path.resolve(import.meta.dirname, "../..");
const outputRoot = path.join(repoRoot, "outputs", "fashion-rag-v1.1-20260806", "phase20-root-fix-holdout-v7");
const queryOutput = path.join(outputRoot, "query-set-v7.json");
const prefixes = [
  "请帮我找",
  "我想查看",
  "帮我筛选",
  "请从真实候选里返回",
  "给我检索"
];

const groups = [
  ["TOP", [
    "只看灰色的长袖衬衫",
    "深灰针织上衣，面料必须是针织",
    "黑色上衣，但不要背心",
    "白色无袖背心",
    "蓝白配色的格纹衬衫",
    "不要Polo的黑色短袖上衣",
    "不要连帽的灰色上衣",
    "适合炎热天气的浅色薄上衣",
    "夏季透气的灰色上衣"
  ]],
  ["BOTTOM", [
    "不要宽松版型的黑色长裤",
    "黑色裤子，排除宽松和超宽松",
    "蓝色长裤，不要任何牛仔面料",
    "米白色直筒长裤",
    "灰色窄脚长裤",
    "蓝色牛仔短裤",
    "灰色运动短裤",
    "黑色多口袋工装裤",
    "夏季轻薄长裤",
    "卡其色宽腿裤",
    "不要短裤的蓝色下装"
  ]],
  ["OUTERWEAR", [
    "蓝色夹克",
    "浅蓝色牛仔夹克",
    "黑色短款外套",
    "米色风衣",
    "藏青色轻薄外套",
    "夏季薄款外套",
    "通勤深色外套，不要牛仔",
    "防晒浅色薄外套",
    "灰色夹克，不要连帽",
    "宽松户外外套"
  ]]
];

const cases = [];
let index = 0;
for (const [category, phrases] of groups) {
  for (const phrase of phrases) {
    index += 1;
    cases.push({
      query: `${prefixes[(index - 1) % prefixes.length]}：${phrase}`,
      category,
      group: `v7-root-fix-${category.toLowerCase()}`,
      terms: phrase.split(/的|但|，|、|；|，/).filter(Boolean),
      sourceCaseNo: index
    });
  }
}

function jsonFiles(root, result = []) {
  for (const entry of fs.readdirSync(root, { withFileTypes: true })) {
    if ([".git", "target", "node_modules"].includes(entry.name)) continue;
    const full = path.join(root, entry.name);
    if (full === outputRoot || full.startsWith(`${outputRoot}${path.sep}`)) continue;
    if (entry.isDirectory()) jsonFiles(full, result);
    else if (entry.isFile() && entry.name.toLowerCase().endsWith(".json")) result.push(full);
  }
  return result;
}

function collectQueries(value, output) {
  if (Array.isArray(value)) return value.forEach((item) => collectQueries(item, output));
  if (!value || typeof value !== "object") return;
  for (const [key, child] of Object.entries(value)) {
    if (key === "query" && typeof child === "string" && child.trim()) output.add(child.trim());
    collectQueries(child, output);
  }
}

const historicalQueries = new Set();
for (const file of jsonFiles(repoRoot)) {
  try { collectQueries(JSON.parse(fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "")), historicalQueries); }
  catch { /* Non-query JSON is outside the overlap corpus. */ }
}
const queries = cases.map((item) => item.query);
const overlap = queries.filter((query) => historicalQueries.has(query));
const duplicates = queries.filter((query, i) => queries.indexOf(query) !== i);
if (cases.length !== 30 || new Set(queries).size !== 30 || overlap.length || duplicates.length) {
  throw new Error(`v7 freeze failed: count=${cases.length}, overlap=${overlap.length}, duplicates=${duplicates.length}`);
}

fs.mkdirSync(outputRoot, { recursive: true });
fs.writeFileSync(queryOutput, `${JSON.stringify(cases, null, 2)}\n`, "utf8");
fs.writeFileSync(path.join(outputRoot, "query-freeze-preflight.json"), `${JSON.stringify({
  version: "fashion-rag-v1.1-phase20-root-fix-holdout-v7",
  queryCount: cases.length,
  uniqueQueryCount: new Set(queries).size,
  exactHistoricalOverlapCount: overlap.length,
  categoryCounts: Object.fromEntries(["TOP", "BOTTOM", "OUTERWEAR"].map((category) => [
    category, cases.filter((item) => item.category === category).length
  ])),
  source: "new query wording after parser and taxonomy fixes; no manual labels or retrieval results used",
  tuningAllowed: false,
  manualLabels: "PENDING"
}, null, 2)}\n`, "utf8");
console.log(JSON.stringify({ queryOutput, queryCount: cases.length, overlap: overlap.length }, null, 2));
