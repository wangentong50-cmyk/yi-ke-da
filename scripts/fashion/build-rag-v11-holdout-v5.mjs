import fs from "node:fs";
import path from "node:path";

const repoRoot = path.resolve(import.meta.dirname, "../..");
const outputRoot = path.join(repoRoot, "outputs", "fashion-rag-v1.1-20260805", "phase17-independent-holdout-v5");
const queryOutput = path.join(outputRoot, "query-set-v5.json");

const prefixes = ["请帮我检索", "我想查看", "给我推荐", "帮我挑选"];

const top = [
  "白色Polo衫", "黑色Polo衫", "灰色Polo衫", "蓝色Polo衫", "白色短袖T恤",
  "黑色短袖T恤", "灰色短袖T恤", "浅灰色短袖T恤", "卡其色短袖衬衫", "米色短袖衬衫",
  "蓝色短袖衬衫", "灰色长袖衬衫", "白色长袖衬衫", "深色条纹衬衫", "蓝白格纹衬衫",
  "黑色圆领上衣", "灰色圆领上衣", "白色翻领上衣", "浅色针织上衣", "深灰针织上衣",
  "黑色背心", "白色背心", "灰色无袖上衣", "黑色连帽卫衣", "灰色套头卫衣",
  "黑色拉链卫衣", "宽松灰色上衣", "修身白色上衣", "轻薄蓝色上衣", "夏天透气上衣",
  "通勤浅色上衣", "周末休闲上衣", "旅行拍照上衣", "不要印花的白色上衣", "不要Polo的黑色上衣",
  "不要长袖的灰色上衣", "短袖但不要格纹的衬衫", "适合杭州夏天的上衣", "日常简约衬衣", "适合防晒的薄上衣"
];

const bottom = [
  "黑色西裤", "灰色西裤", "藏青色西裤", "米色西裤", "黑色直筒裤",
  "灰色直筒裤", "米白色直筒裤", "卡其色直筒裤", "黑色宽松长裤", "灰色宽松长裤",
  "深蓝色宽松牛仔裤", "浅蓝色直筒牛仔裤", "灰色牛仔裤", "白色牛仔裤", "黑色休闲裤",
  "米色休闲裤", "卡其色休闲裤", "深灰色工装裤", "米色工装裤", "黑色多口袋裤",
  "白色短裤", "卡其色短裤", "灰色运动短裤", "蓝色牛仔短裤", "灰色卫裤",
  "黑色卫裤", "黑色窄脚裤", "灰色窄脚长裤", "黑色宽腿长裤", "卡其色宽腿裤",
  "浅色长裤", "深色长裤", "轻薄夏季长裤", "杭州夏季出游长裤", "日常通勤长裤",
  "周末休闲宽腿裤", "不要牛仔的黑色裤子", "不要短裤的蓝色下装", "不要工装的灰色长裤", "不要宽松的黑色长裤"
];

const outerwear = [
  "黑色夹克", "灰色夹克", "蓝色夹克", "浅蓝色牛仔夹克", "深色牛仔夹克",
  "卡其色休闲外套", "黑色短款外套", "灰色拉链外套", "深棕色工装外套", "米色风衣",
  "深色防风夹克", "浅色丹宁夹克", "藏青色轻薄外套", "棕色日常夹克", "宽松户外外套",
  "夏天薄款外套", "通勤深色外套", "防晒浅色薄外套", "不要牛仔的蓝色外套", "不要连帽的灰色夹克"
];

function makeCases(values, category, group) {
  return values.map((phrase, index) => ({
    query: `${prefixes[index % prefixes.length]}：${phrase}`,
    category,
    group,
    terms: phrase.split(/的|但|，|、/).filter(Boolean)
  }));
}

function jsonFiles(root) {
  const result = [];
  for (const entry of fs.readdirSync(root, { withFileTypes: true })) {
    if ([".git", "target", "node_modules"].includes(entry.name)) continue;
    const full = path.join(root, entry.name);
    if (full === outputRoot || full.startsWith(`${outputRoot}${path.sep}`)) continue;
    if (entry.isDirectory()) result.push(...jsonFiles(full));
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

const cases = [
  ...makeCases(top, "TOP", "v5-top-attributes-and-scenes"),
  ...makeCases(bottom, "BOTTOM", "v5-bottom-attributes-and-scenes"),
  ...makeCases(outerwear, "OUTERWEAR", "v5-outerwear-attributes-and-scenes")
];
if (cases.length !== 100 || new Set(cases.map((item) => item.query)).size !== 100) {
  throw new Error(`v5 query count/uniqueness failed: ${cases.length}`);
}

const historicalQueries = new Set();
for (const file of jsonFiles(repoRoot)) {
  try { collectQueries(JSON.parse(fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "")), historicalQueries); }
  catch { /* Non-query JSON is not part of the overlap corpus. */ }
}
const overlap = cases.map((item) => item.query).filter((query) => historicalQueries.has(query));
if (overlap.length) throw new Error(`v5 exact query overlap detected: ${overlap.join(" | ")}`);

fs.mkdirSync(outputRoot, { recursive: true });
fs.writeFileSync(queryOutput, `${JSON.stringify(cases, null, 2)}\n`, "utf8");
const coverage = {
  version: "phase17-independent-holdout-v5",
  queryCount: cases.length,
  uniqueQueryCount: new Set(cases.map((item) => item.query)).size,
  exactOverlapCount: overlap.length,
  categoryCounts: Object.fromEntries(["TOP", "BOTTOM", "OUTERWEAR"].map((category) => [
    category, cases.filter((item) => item.category === category).length
  ])),
  groupCount: new Set(cases.map((item) => item.group)).size,
  source: "newly generated query wording; no candidate labels or retrieval results used"
};
fs.writeFileSync(path.join(outputRoot, "query-freeze-preflight.json"), `${JSON.stringify(coverage, null, 2)}\n`, "utf8");
console.log(JSON.stringify({ queryOutput, coverage }, null, 2));
