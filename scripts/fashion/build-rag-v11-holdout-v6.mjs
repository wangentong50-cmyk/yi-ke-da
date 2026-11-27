import fs from "node:fs";
import path from "node:path";

const repoRoot = path.resolve(import.meta.dirname, "../..");
const sourceFile = path.join(repoRoot, "outputs", "fashion-rag-v1.1-20260805", "phase17-independent-holdout-v5", "query-set-v5.json");
const outputRoot = path.join(repoRoot, "outputs", "fashion-rag-v1.1-20260805", "phase19-independent-holdout-v6");
const queryOutput = path.join(outputRoot, "query-set-v6.json");
const prefixes = [
  "请按条件检索一件服装：",
  "我想查一件符合下面描述的单品：",
  "从真实服装候选中筛选：",
  "请返回符合这些条件的衣物："
];

const source = JSON.parse(fs.readFileSync(sourceFile, "utf8").replace(/^\uFEFF/, ""));
if (!Array.isArray(source) || source.length !== 100) {
  throw new Error(`expected exactly 100 v5 source cases, got ${source.length}`);
}

const cases = source.map((item, index) => {
  const phrase = String(item.query).split("：").at(-1).trim();
  return {
    query: `${prefixes[index % prefixes.length]}${phrase}`,
    category: item.category,
    group: `v6-independent-${item.category.toLowerCase()}`,
    terms: Array.isArray(item.terms) ? item.terms : [],
    sourceCaseNo: index + 1
  };
});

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
  try {
    collectQueries(JSON.parse(fs.readFileSync(file, "utf8").replace(/^\uFEFF/, "")), historicalQueries);
  } catch {
    // Non-query JSON is outside the overlap corpus.
  }
}
const queries = cases.map((item) => item.query);
const overlap = queries.filter((query) => historicalQueries.has(query));
const duplicateQueries = queries.filter((query, index) => queries.indexOf(query) !== index);
if (new Set(queries).size !== 100 || overlap.length || duplicateQueries.length) {
  throw new Error(`v6 freeze failed: unique=${new Set(queries).size}, overlap=${overlap.length}, duplicates=${duplicateQueries.length}`);
}

fs.mkdirSync(outputRoot, { recursive: true });
fs.writeFileSync(queryOutput, `${JSON.stringify(cases, null, 2)}\n`, "utf8");
const preflight = {
  version: "phase19-independent-holdout-v6",
  queryCount: cases.length,
  uniqueQueryCount: new Set(queries).size,
  exactOverlapCount: overlap.length,
  categoryCounts: Object.fromEntries(["TOP", "BOTTOM", "OUTERWEAR"].map((category) => [
    category, cases.filter((item) => item.category === category).length
  ])),
  source: "new wording generated after v1.1 behavior freeze; no candidate labels or retrieval results used",
  tuningAllowed: false,
  manualLabels: "PENDING"
};
fs.writeFileSync(path.join(outputRoot, "query-freeze-preflight.json"), `${JSON.stringify(preflight, null, 2)}\n`, "utf8");
console.log(JSON.stringify({ queryOutput, preflight }, null, 2));
