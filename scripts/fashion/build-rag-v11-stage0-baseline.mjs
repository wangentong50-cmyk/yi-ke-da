import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";
import { execFileSync } from "node:child_process";

const projectRoot = path.resolve(process.env.FASHION_RAG_PROJECT_ROOT || "D:/YKD-summer-integration");
const datasetRoot = path.resolve(process.env.FASHION_RAG_DATASET_ROOT || "D:/小红书/wet/纯净数据_20260801");
const outputRoot = path.resolve(process.env.FASHION_RAG_STAGE0_OUTPUT_ROOT
  || path.join(projectRoot, "outputs/fashion-rag-v1.1-20260805/phase0-baseline"));
const cleanItemsFile = path.join(datasetRoot, "metadata/穿搭图片标准化标注_纯净单品.json");
const cleanLooksFile = path.join(datasetRoot, "metadata/穿搭图片标准化标注_纯净套装.json");
const mysqlSnapshotFile = path.join(outputRoot, "mysql-live-snapshot.json");

const reviewedSources = [
  {
    path: "outputs/fashion-rag-v1-closeout-20260805/phase5-focused-review/phase5-filled-v2-analysis.json",
    role: "phase5_focused_review_machine_analysis",
    rowFields: ["problematicRows", "emptyRows"],
  },
  {
    path: "outputs/fashion-rag-v1-closeout-20260805/phase5-supplement-6/phase5-supplement-filled-analysis.json",
    role: "phase5_supplement_machine_analysis",
    rowFields: ["rows"],
  },
  {
    path: "outputs/fashion-rag-v1-closeout-20260805/phase6-independent-holdout-v1/analysis/phase6-independent-filled-analysis.json",
    role: "phase6_independent_holdout_v1_machine_analysis",
    rowFields: ["problemRows", "emptyRows"],
  },
  {
    path: "outputs/fashion-rag-v1-closeout-20260805/phase6-independent-holdout-v2/analysis-v2-readonly/analysis.json",
    role: "phase6_independent_holdout_v2_machine_analysis",
    rowFields: ["problemRows", "emptyRows"],
  },
];

const correctionSources = [
  "outputs/fashion-correction-audit-20260803/fashion-correction-approved-6-20260804.json",
  "outputs/fashion-correction-audit-20260803/fashion-correction-approved-remaining-20-20260804.json",
  "outputs/fashion-rag-v1-closeout-20260805/fashion-rag-v1-closeout-corrections-9.json",
  "outputs/fashion-rag-v1-closeout-20260805/phase6-independent-holdout-v1/closeout-fixes/fashion-rag-v1-phase6-corrections-14.json",
];

const confirmedDataCandidates = new Set([
  "DATASET-305_166_left.jpg-1",
  "DATASET-231_林小幺_黑色宽松短袖T恤_白色宽腿长裤.webp-1",
  "DATASET-96_阿kong_米白针织Polo米白阔腿裤_正面裁切.webp-1",
  "DATASET-253_月月朋_浅蓝细条纹短外套_白色T恤_米白阔腿长裤.webp-1",
]);

const readJson = async (file) => JSON.parse((await fs.readFile(file, "utf8")).replace(/^\uFEFF/, ""));
const exists = async (file) => {
  try { await fs.access(file); return true; } catch { return false; }
};
const sha256 = async (file) => crypto.createHash("sha256").update(await fs.readFile(file)).digest("hex");
const statFingerprint = async (file, role = "") => {
  const stat = await fs.stat(file);
  return { path: path.relative(projectRoot, file).replaceAll("\\", "/"), role, bytes: stat.size,
    lastWrite: stat.mtime.toISOString(), sha256: await sha256(file) };
};
const safeJson = (value) => JSON.stringify(value, null, 2);
const asArray = (value) => Array.isArray(value) ? value : [];
const firstArray = (value) => {
  if (Array.isArray(value)) return value;
  if (!value || typeof value !== "object") return [];
  for (const child of Object.values(value)) if (Array.isArray(child)) return child;
  return [];
};
const text = (value) => value == null ? "" : String(value);
const normalized = (value) => text(value).trim().toUpperCase();

function git(command, args = []) {
  try {
    return execFileSync("git", [command, ...args], { cwd: projectRoot, encoding: "utf8" }).trim();
  } catch (error) {
    return `ERROR:${error.message}`;
  }
}

function classify(row, correctionKeys) {
  const query = text(row.query);
  const notes = text(row.notes);
  const code = text(row.candidateCode);
  const disposition = text(row.disposition);
  if (!code && /库中|库存|没有|缺口|无.*候选/.test(notes)) {
    return { primaryRootCause: "INVENTORY_GAP", suspectedLayer: "INVENTORY_POLICY", confidence: "HIGH" };
  }
  if (correctionKeys.has(candidateIdentity(row))) {
    return { primaryRootCause: "DATA_ERROR_CONFIRMED", suspectedLayer: "CORRECTION_OVERLAY", confidence: "HIGH" };
  }
  if (confirmedDataCandidates.has(code)) {
    return { primaryRootCause: "DATA_ERROR_CONFIRMED", suspectedLayer: "SOURCE_METADATA", confidence: "HIGH" };
  }
  if (/不要|不想要|不需要|排除|去掉|别要/.test(query) && /不相关|排除/.test(`${row.relevance} ${disposition}`)) {
    return { primaryRootCause: "HARD_FILTER", suspectedLayer: "QUERY_PARSE_OR_FILTER", confidence: "HIGH" };
  }
  if (/长袖|短袖|无袖/.test(query) && /长度/.test(`${row.attributeIssue} ${notes}`)) {
    return { primaryRootCause: "SCHEMA_GAP", suspectedLayer: "MISSING_SLEEVE_FIELD", confidence: "HIGH" };
  }
  if (/运动风|运动款|运动感/.test(query)) {
    return { primaryRootCause: "QUERY_PARSE_OR_RERANK", suspectedLayer: "STYLE_ONTOLOGY_OR_RERANK", confidence: "MEDIUM" };
  }
  if (/颜色|色调|版型|图案/.test(text(row.attributeIssue)) || /偏深|偏浅|接近|边界/.test(notes)) {
    return { primaryRootCause: "SOFT_RERANK_OR_VISUAL_BOUNDARY", suspectedLayer: "RERANK_OR_ATTRIBUTE_GRANULARITY", confidence: "MEDIUM" };
  }
  if (/实际|实为|误标|标注|不是/.test(notes)) {
    return { primaryRootCause: "DATA_ERROR_CANDIDATE", suspectedLayer: "SOURCE_METADATA", confidence: "MEDIUM" };
  }
  return { primaryRootCause: "AMBIGUOUS_REVIEW", suspectedLayer: "NEEDS_HUMAN_TRIAGE", confidence: "LOW" };
}

function candidateIdentity(row) {
  const sha = text(row.imageSha256).toLowerCase();
  if (sha) return `sha256:${sha}`;
  const code = text(row.candidateCode);
  return code ? `candidate:${code}` : `empty:case-${text(row.holdoutNo)}`;
}

function correctionIdentity(item) {
  const sha = text(item.cutoutSha256).toLowerCase();
  return sha ? `sha256:${sha}` : `job:${text(item.jobId)}:${text(item.itemIndex)}`;
}

async function collectCandidateRows(source) {
  const file = path.join(projectRoot, source.path);
  if (!(await exists(file))) return { source, missing: true, rows: [] };
  const data = await readJson(file);
  const rows = [];
  for (const field of source.rowFields) {
    for (const row of asArray(data[field])) {
      if (field === "rows" && text(row.relevance) === "相关" && text(row.attributeIssue) === "无") continue;
      rows.push({ ...row, sourceFile: source.path, sourceField: field });
    }
  }
  return { source, missing: false, rows };
}

async function main() {
  await fs.mkdir(outputRoot, { recursive: true });
  const sourceFiles = [];
  for (const source of reviewedSources) {
    const file = path.join(projectRoot, source.path);
    if (await exists(file)) sourceFiles.push(await statFingerprint(file, source.role));
  }
  const correctionFiles = [];
  const correctionItems = [];
  for (const relative of correctionSources) {
    const file = path.join(projectRoot, relative);
    if (!(await exists(file))) continue;
    correctionFiles.push(await statFingerprint(file, "approved_or_historical_correction_manifest"));
    const data = await readJson(file);
    for (const item of asArray(data.items)) correctionItems.push({ ...item, correctionSource: relative });
  }
  const correctionKeys = new Set(correctionItems.map(correctionIdentity));
  const collected = (await Promise.all(reviewedSources.map(collectCandidateRows))).flatMap((r) => r.rows);
  const issueMap = new Map();
  for (const row of collected) {
    const identity = candidateIdentity(row);
    const classification = classify(row, correctionKeys);
    const occurrence = {
      sourceFile: row.sourceFile,
      holdoutNo: row.holdoutNo ?? null,
      query: text(row.query),
      rank: row.rank ?? null,
      candidateCode: text(row.candidateCode),
      imageSha256: text(row.imageSha256),
      relevance: text(row.relevance),
      attributeIssue: text(row.attributeIssue || row.normalizedAttributeIssue),
      disposition: text(row.disposition),
      notes: text(row.notes),
    };
    const existing = issueMap.get(identity);
    if (existing) {
      existing.occurrences.push(occurrence);
      continue;
    }
    issueMap.set(identity, {
      issueId: `RAG11-${String(issueMap.size + 1).padStart(4, "0")}`,
      identity,
      candidateCode: text(row.candidateCode),
      imageSha256: text(row.imageSha256),
      primaryRootCause: classification.primaryRootCause,
      suspectedLayer: classification.suspectedLayer,
      confidence: classification.confidence,
      status: classification.primaryRootCause === "DATA_ERROR_CONFIRMED" ? "KNOWN_CORRECTION_OR_CONFIRMED" : "TRIAGE_REQUIRED",
      occurrences: [occurrence],
    });
  }
  const correctionLedger = correctionItems.map((item) => ({
    correctionId: text(item.correctionId),
    identity: correctionIdentity(item),
    jobId: text(item.jobId),
    itemIndex: item.itemIndex ?? null,
    oldValues: { displayName: text(item.oldDisplayName), subCategoryCode: text(item.oldSubCategoryCode), colorPrimary: text(item.oldColorPrimary), patternCode: text(item.oldPatternCode), lengthCode: text(item.oldLengthCode) },
    newValues: { displayName: text(item.newDisplayName), subCategoryCode: text(item.newSubCategoryCode), colorPrimary: text(item.newColorPrimary), patternCode: text(item.newPatternCode), lengthCode: text(item.newLengthCode) },
    confidence: text(item.confidence), evidence: text(item.evidence), status: text(item.status), sourceFile: text(item.correctionSource),
  }));
  const correctionChainMap = new Map();
  for (const revision of correctionLedger) {
    const chain = correctionChainMap.get(revision.identity) || { identity: revision.identity, revisions: [] };
    chain.revisions.push(revision);
    correctionChainMap.set(revision.identity, chain);
  }
  const correctionChains = [...correctionChainMap.values()].map((chain) => {
    const effective = {};
    const continuityIssues = [];
    for (const revision of chain.revisions) {
      for (const field of Object.keys(revision.oldValues)) {
        const oldValue = text(revision.oldValues[field]);
        if (oldValue && effective[field] && normalized(oldValue) !== normalized(effective[field])) {
          continuityIssues.push({ correctionId: revision.correctionId, field, expectedOldValue: effective[field], manifestOldValue: oldValue });
        }
        if (!effective[field] && oldValue) effective[field] = oldValue;
        const newValue = text(revision.newValues[field]);
        if (newValue) effective[field] = newValue;
      }
    }
    return { ...chain, terminalValues: effective, continuityIssues };
  });

  const datasetFiles = [];
  for (const relative of ["metadata/穿搭图片标准化标注_纯净单品.json", "metadata/穿搭图片标准化标注_纯净套装.json", "metadata/outfit-recomposition-index.json"]) {
    const file = path.join(datasetRoot, relative);
    if (await exists(file)) datasetFiles.push(await statFingerprint(file, "clean_dataset_manifest"));
  }
  const cleanItems = await readJson(cleanItemsFile);
  const cleanLooks = await readJson(cleanLooksFile);
  const items = firstArray(cleanItems);
  const looks = firstArray(cleanLooks);
  const cutoutRoot = path.join(datasetRoot, "规范分割图");
  const cutoutFiles = [];
  async function visit(directory) {
    for (const entry of await fs.readdir(directory, { withFileTypes: true })) {
      const full = path.join(directory, entry.name);
      if (entry.isDirectory()) await visit(full);
      else if (/\.(png|jpe?g|webp)$/i.test(entry.name)) cutoutFiles.push(full);
    }
  }
  await visit(cutoutRoot);
  cutoutFiles.sort((a, b) => a.localeCompare(b));
  const cutoutAggregate = crypto.createHash("sha256");
  const cutoutContentHashes = [];
  for (const file of cutoutFiles) {
    const digest = await sha256(file);
    cutoutContentHashes.push(digest);
    cutoutAggregate.update(path.relative(cutoutRoot, file).replaceAll("\\", "/"));
    cutoutAggregate.update("\0");
    cutoutAggregate.update(digest);
    cutoutAggregate.update("\n");
  }
  const duplicateCutoutContentCount = [...cutoutContentHashes.reduce((map, digest) => map.set(digest, (map.get(digest) || 0) + 1), new Map()).values()]
    .filter((count) => count > 1).reduce((sum, count) => sum + count - 1, 0);
  const configFile = path.join(projectRoot, "src/main/resources/application.properties");
  const configLines = (await exists(configFile) ? await fs.readFile(configFile, "utf8") : "")
    .split(/\r?\n/).filter((line) => /qdrant|fashion\.reference|mysql|datasource/i.test(line) && !/password|secret|token|api[-_.]?key/i.test(line))
    .map((line) => line.replace(/=.*/, "=<redacted-or-value-fingerprint>"));
  const migrationFiles = [];
  const migrationRoot = path.join(projectRoot, "src/main/resources/db/migration");
  if (await exists(migrationRoot)) {
    for (const name of (await fs.readdir(migrationRoot)).filter((n) => /^V\d+.*\.sql$/i.test(n)).sort()) {
      migrationFiles.push(await statFingerprint(path.join(migrationRoot, name), "flyway_migration"));
    }
  }
  const gitStatus = git("status", ["--porcelain=v1"]);
  const qdrantBaseUrl = process.env.FASHION_RAG_QDRANT_HTTP_URL || "http://127.0.0.1:6333";
  let qdrantSnapshot = { ready: false, baseUrl: qdrantBaseUrl, collections: [], error: "not probed" };
  try {
    const collectionResponse = await fetch(`${qdrantBaseUrl}/collections`);
    if (!collectionResponse.ok) throw new Error(`collection list returned HTTP ${collectionResponse.status}`);
    const collectionBody = await collectionResponse.json();
    const collections = [];
    for (const entry of asArray(collectionBody?.result?.collections)) {
      const response = await fetch(`${qdrantBaseUrl}/collections/${encodeURIComponent(entry.name)}`);
      if (!response.ok) throw new Error(`${entry.name} returned HTTP ${response.status}`);
      const body = await response.json();
      const result = body.result || {};
      collections.push({ name: entry.name, status: result.status, optimizerStatus: result.optimizer_status,
        pointsCount: result.points_count, indexedVectorsCount: result.indexed_vectors_count,
        segmentsCount: result.segments_count, vectorSize: result.config?.params?.vectors?.size,
        distance: result.config?.params?.vectors?.distance, payloadSchemaKeys: Object.keys(result.payload_schema || {}).sort() });
    }
    qdrantSnapshot = { ready: true, baseUrl: qdrantBaseUrl, collections };
  } catch (error) {
    qdrantSnapshot = { ready: false, baseUrl: qdrantBaseUrl, collections: [], error: error.message };
  }
  const mysqlSnapshot = await exists(mysqlSnapshotFile) ? await readJson(mysqlSnapshotFile) : { ready: false, error: "snapshot missing" };
  const ambiguousCount = [...issueMap.values()].filter((issue) => issue.primaryRootCause === "AMBIGUOUS_REVIEW").length;
  const missingOccurrenceSourceCount = [...issueMap.values()].flatMap((issue) => issue.occurrences)
    .filter((occurrence) => !occurrence.sourceFile).length;
  const duplicateIssueIdCount = [...issueMap.values()].map((issue) => issue.issueId)
    .reduce((map, id) => map.set(id, (map.get(id) || 0) + 1), new Map());
  const validation = {
    cleanItemCountMatchesCutouts: items.length === cutoutFiles.length,
    missingOccurrenceSourceCount,
    duplicateIssueIdCount: [...duplicateIssueIdCount.values()].filter((count) => count > 1).length,
    ambiguousReviewCount: ambiguousCount,
    missingReviewedSourceCount: reviewedSources.length - sourceFiles.length,
    missingCorrectionSourceCount: correctionSources.length - correctionFiles.length,
    duplicateCorrectionIdCount: correctionLedger.map((item) => item.correctionId)
      .reduce((map, id) => map.set(id, (map.get(id) || 0) + 1), new Map()),
    correctionChainIdentityCount: correctionChains.length,
    correctionRevisionCount: correctionLedger.length,
    sequentialCorrectionIdentityCount: correctionChains.filter((chain) => chain.revisions.length > 1).length,
    correctionContinuityIssueCount: correctionChains.reduce((sum, chain) => sum + chain.continuityIssues.length, 0),
    mysqlSnapshotReady: mysqlSnapshot.ready === true && mysqlSnapshot.writesPerformed === false,
    qdrantSnapshotReady: qdrantSnapshot.ready === true && qdrantSnapshot.collections.every((collection) => collection.status === "green"),
  };
  validation.duplicateCorrectionIdCount = [...validation.duplicateCorrectionIdCount.values()].filter((count) => count > 1).length;
  validation.ready = validation.cleanItemCountMatchesCutouts
    && validation.missingOccurrenceSourceCount === 0
    && validation.duplicateIssueIdCount === 0
    && validation.missingReviewedSourceCount === 0
    && validation.missingCorrectionSourceCount === 0
    && validation.duplicateCorrectionIdCount === 0
    && validation.correctionContinuityIssueCount === 0
    && validation.mysqlSnapshotReady
    && validation.qdrantSnapshotReady;
  const baseline = {
    version: "fashion-rag-v1.1-stage0-baseline-20260805",
    generatedAt: new Date().toISOString(),
    workspace: projectRoot.replaceAll("\\", "/"),
    branch: git("branch", ["--show-current"]),
    gitCommit: git("rev-parse", ["HEAD"]),
    worktree: { clean: gitStatus === "", changedFileCount: gitStatus ? gitStatus.split(/\r?\n/).filter(Boolean).length : 0 },
    dataset: { root: datasetRoot.replaceAll("\\", "/"), itemCount: items.length, lookCount: looks.length,
      cutoutImageCount: cutoutFiles.length, duplicateCutoutContentCount,
      cutoutAggregateSha256: cutoutAggregate.digest("hex"), files: datasetFiles },
    reviewedSources: sourceFiles,
    correctionSources: correctionFiles,
    schemaInputs: { applicationPropertiesFile: await statFingerprint(configFile, "runtime_configuration"), applicationProperties: configLines, migrationFiles },
    runtime: { mysql: mysqlSnapshot, qdrant: qdrantSnapshot },
    issueLedger: { uniqueIdentityCount: issueMap.size, occurrenceCount: collected.length,
      correctionIdentityCount: correctionChains.length, correctionRevisionCount: correctionLedger.length },
    validation,
    policy: { originalCleanDatasetReadOnly: true, mysqlMutated: false, qdrantMutated: false, finalHoldoutRequired: 100 },
  };
  const ledger = {
    version: baseline.version,
    generatedAt: baseline.generatedAt,
    rootCauseTaxonomy: ["DATA_ERROR_CONFIRMED", "DATA_ERROR_CANDIDATE", "SCHEMA_GAP", "HARD_FILTER", "QUERY_PARSE_OR_RERANK", "SOFT_RERANK_OR_VISUAL_BOUNDARY", "INVENTORY_GAP", "AMBIGUOUS_REVIEW"],
    uniqueIssues: [...issueMap.values()],
    correctionItems: correctionLedger,
    correctionChains,
  };
  await fs.writeFile(path.join(outputRoot, "rag-v1.1-baseline-manifest.json"), safeJson(baseline), "utf8");
  await fs.writeFile(path.join(outputRoot, "rag-v1.1-issue-ledger.json"), safeJson(ledger), "utf8");
  const counts = Object.groupBy ? Object.groupBy([...issueMap.values()], (x) => x.primaryRootCause) : [...issueMap.values()].reduce((out, x) => { (out[x.primaryRootCause] ||= []).push(x); return out; }, {});
  const report = [
    "# Fashion RAG v1.1 阶段 0 基线验收报告", "", `生成时间：${baseline.generatedAt}`, `Git：${baseline.branch} @ ${baseline.gitCommit}`, "",
    "## 结果", "", `- 阶段状态：${validation.ready ? "PASS" : "FAIL"}`, `- 纯净单品：${items.length}`, `- 纯净切图：${cutoutFiles.length}`, `- 纯净套装：${looks.length}`, `- 问题唯一身份：${issueMap.size}`, `- 问题出现次数：${collected.length}`, `- correction 身份：${correctionChains.length}`, `- correction 历史版本：${correctionLedger.length}`, `- 连续修正身份：${validation.sequentialCorrectionIdentityCount}`, `- 歧义队列：${ambiguousCount}`, `- 工作区：${baseline.worktree.clean ? "干净" : `存在 ${baseline.worktree.changedFileCount} 个既有改动，已记录且未触碰`}`, "",
    "## 根因分布", "", ...Object.entries(counts).map(([key, value]) => `- ${key}: ${value.length}`), "",
    "## 阶段边界", "", "- 本阶段只生成基线和台账。", "- 未修改业务代码、MySQL、Qdrant、纯净 JSON 或历史评测表。", "- Holdout v2 继续作为诊断回归，不能作为 v1.1 最终成绩。", "- 下一阶段才会修改属性模型和数据库迁移。", "",
    "## 验收", "", `- 输入文件完整：${validation.missingReviewedSourceCount === 0 && validation.missingCorrectionSourceCount === 0 ? "PASS" : "FAIL"}`, `- 单品/切图数量一致：${validation.cleanItemCountMatchesCutouts ? "PASS" : "FAIL"}`, `- MySQL 只读快照：${validation.mysqlSnapshotReady ? "PASS" : "FAIL"}`, `- Qdrant 只读快照：${validation.qdrantSnapshotReady ? "PASS" : "FAIL"}`, `- 问题出现来源缺失：${validation.missingOccurrenceSourceCount}`, `- 重复 issueId：${validation.duplicateIssueIdCount}`, `- 重复 correctionId：${validation.duplicateCorrectionIdCount}`, `- correction 历史衔接冲突：${validation.correctionContinuityIssueCount}`, "- 问题按图片 SHA/candidateCode 聚合。", "- correction chain 保留每次旧值、新值、证据、来源和最终有效值。", "- 未确认歧义进入 AMBIGUOUS_REVIEW，未自动写入数据。",
  ];
  await fs.writeFile(path.join(outputRoot, "stage0-acceptance-report.md"), report.join("\n"), "utf8");
  console.log(safeJson({ outputRoot, ready: validation.ready, itemCount: items.length, cutoutImageCount: cutoutFiles.length, lookCount: looks.length, uniqueIssues: issueMap.size, occurrences: collected.length, correctionIdentities: correctionChains.length, correctionRevisions: correctionLedger.length, ambiguousReviewCount: ambiguousCount, worktreeClean: baseline.worktree.clean }));
}

main().catch((error) => { console.error(error.stack || error); process.exitCode = 1; });
