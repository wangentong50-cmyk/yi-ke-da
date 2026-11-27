import crypto from "node:crypto";
import fs from "node:fs/promises";
import path from "node:path";

const repoRoot = process.cwd();
const outputRoot = path.join(
  repoRoot,
  "outputs",
  "fashion-rag-v1.1-20260807",
  "phase22-r10-shadow",
);
const r9ExportRoot = path.join(
  repoRoot,
  "outputs",
  "fashion-rag-v1.1-20260807",
  "phase21-r9-fabric-targeted",
  "r9-live-export",
);
const r10ExportRoot = path.join(outputRoot, "r10-live-export");
const reviewRoot = path.join(outputRoot, "bounded-review-10");
const qdrantUrl = process.env.QDRANT_URL || "http://127.0.0.1:6333";
const servingCollection = "ykd_fashion_wardrobe_v1";
const r9Collection = "ykd_fashion_wardrobe_v11_shadow_20260807_r9";
const r10Collection = "ykd_fashion_wardrobe_v11_shadow_20260807_r10";

const expectedChangedCases = [3, 7, 8, 9, 12, 13, 16];
const expectedTop1ChangedCases = [7, 8, 16];

const canonicalize = (value) => {
  if (Array.isArray(value)) return value.map(canonicalize);
  if (value && typeof value === "object") {
    return Object.fromEntries(
      Object.keys(value)
        .sort()
        .map((key) => [key, canonicalize(value[key])]),
    );
  }
  return value;
};

const sha256 = (value) => {
  const hash = crypto.createHash("sha256");
  hash.update(
    typeof value === "string" || Buffer.isBuffer(value)
      ? value
      : JSON.stringify(canonicalize(value)),
  );
  return hash.digest("hex");
};

const sha256File = async (file) => sha256(await fs.readFile(file));
const readJson = async (file) => JSON.parse(await fs.readFile(file, "utf8"));
const writeJson = async (file, value) => fs.writeFile(file, `${JSON.stringify(value, null, 2)}\n`, "utf8");

const fetchJson = async (url, options = {}) => {
  const response = await fetch(url, options);
  if (!response.ok) {
    throw new Error(`${options.method || "GET"} ${url} failed: ${response.status} ${await response.text()}`);
  }
  return response.json();
};

const collectionInfo = async (name) => {
  const response = await fetchJson(`${qdrantUrl}/collections/${encodeURIComponent(name)}`);
  return response.result;
};

const scrollCollection = async (name) => {
  const points = [];
  let offset;
  const seenOffsets = new Set();
  do {
    const body = {
      limit: 256,
      with_payload: true,
      with_vector: true,
      ...(offset === undefined ? {} : { offset }),
    };
    const response = await fetchJson(
      `${qdrantUrl}/collections/${encodeURIComponent(name)}/points/scroll`,
      {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify(body),
      },
    );
    points.push(...response.result.points);
    offset = response.result.next_page_offset ?? null;
    if (offset !== null) {
      const offsetKey = JSON.stringify(offset);
      if (seenOffsets.has(offsetKey)) throw new Error(`Qdrant repeated scroll offset for ${name}: ${offsetKey}`);
      seenOffsets.add(offsetKey);
    }
  } while (offset !== null);
  return points;
};

const pointId = (point) => JSON.stringify(point.id);
const pointHashes = (points, field) => new Map(
  points.map((point) => [pointId(point), sha256(point[field])]),
);
const aggregateHash = (hashes) => sha256(
  [...hashes.entries()].sort(([left], [right]) => left.localeCompare(right)),
);

const compareHashMaps = (source, target) => {
  const missingIds = [...source.keys()].filter((id) => !target.has(id)).sort();
  const unexpectedIds = [...target.keys()].filter((id) => !source.has(id)).sort();
  const mismatchIds = [...source.keys()]
    .filter((id) => target.has(id) && source.get(id) !== target.get(id))
    .sort();
  return { missingIds, unexpectedIds, mismatchIds };
};

const groupCandidates = (rows) => {
  const byCase = new Map();
  for (const row of rows) {
    const candidates = byCase.get(row.holdoutNo) || [];
    candidates.push(row);
    byCase.set(row.holdoutNo, candidates);
  }
  for (const candidates of byCase.values()) candidates.sort((left, right) => left.rank - right.rank);
  return byCase;
};

const sameArray = (left, right) => JSON.stringify(left) === JSON.stringify(right);
const candidateCodes = (byCase, caseNo) => (byCase.get(caseNo) || []).map((row) => row.candidateCode);
const queryCandidateKey = (row) => `${row.holdoutNo}|${row.candidateCode}`;

const duplicateCandidates = (rows) => {
  const duplicates = [];
  for (const [caseNo, candidates] of groupCandidates(rows)) {
    const seen = new Set();
    for (const candidate of candidates) {
      if (seen.has(candidate.candidateCode)) duplicates.push({ caseNo, candidateCode: candidate.candidateCode });
      seen.add(candidate.candidateCode);
    }
  }
  return duplicates;
};

await fs.mkdir(outputRoot, { recursive: true });

const [servingInfo, r9Info, r10Info, r9Points, r10Points] = await Promise.all([
  collectionInfo(servingCollection),
  collectionInfo(r9Collection),
  collectionInfo(r10Collection),
  scrollCollection(r9Collection),
  scrollCollection(r10Collection),
]);

const r9PayloadHashes = pointHashes(r9Points, "payload");
const r10PayloadHashes = pointHashes(r10Points, "payload");
const r9VectorHashes = pointHashes(r9Points, "vector");
const r10VectorHashes = pointHashes(r10Points, "vector");
const identityComparison = compareHashMaps(
  new Map(r9Points.map((point) => [pointId(point), "present"])),
  new Map(r10Points.map((point) => [pointId(point), "present"])),
);
const payloadComparison = compareHashMaps(r9PayloadHashes, r10PayloadHashes);
const vectorComparison = compareHashMaps(r9VectorHashes, r10VectorHashes);

const r9Jar = path.join(repoRoot, "target", "ykd-summer-0.0.1-SNAPSHOT-r9.jar");
const r10Jar = path.join(repoRoot, "target", "ykd-summer-0.0.1-SNAPSHOT-r10.jar");
const mainJar = path.join(repoRoot, "target", "ykd-summer-0.0.1-SNAPSHOT.jar");
const workbook = path.join(reviewRoot, "服装检索RAG-v1.1-r10变化候选-10行-待人工确认.xlsx");

const equivalenceReady = [
  r9Info.status === "green",
  r10Info.status === "green",
  r9Info.points_count === 959,
  r10Info.points_count === 959,
  identityComparison.missingIds.length === 0,
  identityComparison.unexpectedIds.length === 0,
  payloadComparison.mismatchIds.length === 0,
  vectorComparison.mismatchIds.length === 0,
].every(Boolean);

const equivalenceReport = {
  generatedAt: new Date().toISOString(),
  ready: equivalenceReady,
  purpose: "Prove that the r10 shadow cloned from complete r9 preserves every indexed identity, payload, and vector.",
  creationReason: "DashScope text-embedding-v4 was unstable during rebuild; r10 changes query parsing and reranking only, so Qdrant init_from preserved the complete r9 index.",
  sourceCollection: {
    name: r9Collection,
    status: r9Info.status,
    pointsCount: r9Info.points_count,
    vectorSize: r9Info.config.params.vectors.size,
    distance: r9Info.config.params.vectors.distance,
  },
  targetCollection: {
    name: r10Collection,
    status: r10Info.status,
    pointsCount: r10Info.points_count,
    vectorSize: r10Info.config.params.vectors.size,
    distance: r10Info.config.params.vectors.distance,
  },
  servingCollection: {
    name: servingCollection,
    status: servingInfo.status,
    pointsCount: servingInfo.points_count,
    trafficSwitched: false,
  },
  identityComparison: {
    sourceCount: r9Points.length,
    targetCount: r10Points.length,
    missingCount: identityComparison.missingIds.length,
    unexpectedCount: identityComparison.unexpectedIds.length,
    ...identityComparison,
  },
  payloadComparison: {
    sourceAggregateSha256: aggregateHash(r9PayloadHashes),
    targetAggregateSha256: aggregateHash(r10PayloadHashes),
    mismatchCount: payloadComparison.mismatchIds.length,
    mismatchIds: payloadComparison.mismatchIds,
  },
  vectorComparison: {
    sourceAggregateSha256: aggregateHash(r9VectorHashes),
    targetAggregateSha256: aggregateHash(r10VectorHashes),
    mismatchCount: vectorComparison.mismatchIds.length,
    mismatchIds: vectorComparison.mismatchIds,
  },
  buildArtifacts: {
    r9ExecutableJarSha256: await sha256File(r9Jar),
    r10ExecutableJarSha256: await sha256File(r10Jar),
    mainJarSha256: await sha256File(mainJar),
    mainJarRole: "Restored verified r9 deployment baseline; r10 remains unserved pending human approval.",
  },
};

const r9CandidatesFile = path.join(r9ExportRoot, "final-candidates-r9-0-30.json");
const r10CandidatesFile = path.join(r10ExportRoot, "final-candidates-r10-0-30.json");
const r9PoolFile = path.join(r9ExportRoot, "holdout-pool-r9-0-30.json");
const r10PoolFile = path.join(r10ExportRoot, "holdout-pool-r10-0-30.json");
const [r9Candidates, r10Candidates, r9Pool, r10Pool] = await Promise.all([
  readJson(r9CandidatesFile),
  readJson(r10CandidatesFile),
  readJson(r9PoolFile),
  readJson(r10PoolFile),
]);
const r9ByCase = groupCandidates(r9Candidates);
const r10ByCase = groupCandidates(r10Candidates);
const allCaseNumbers = [...new Set([...r9Pool, ...r10Pool].map((item) => item.holdoutNo))].sort((a, b) => a - b);
const changedCases = allCaseNumbers.filter((caseNo) => !sameArray(
  candidateCodes(r9ByCase, caseNo),
  candidateCodes(r10ByCase, caseNo),
));
const top1Changes = changedCases
  .map((caseNo) => ({
    caseNo,
    query: r10Pool.find((item) => item.holdoutNo === caseNo)?.query || "",
    r9: (r9ByCase.get(caseNo) || [])[0]?.candidateCode || null,
    r10: (r10ByCase.get(caseNo) || [])[0]?.candidateCode || null,
  }))
  .filter((change) => change.r9 !== change.r10);
const r9Keys = new Set(r9Candidates.map(queryCandidateKey));
const r10Keys = new Set(r10Candidates.map(queryCandidateKey));
const addedPairs = r10Candidates
  .filter((row) => !r9Keys.has(queryCandidateKey(row)))
  .map((row) => ({ caseNo: row.holdoutNo, rank: row.rank, candidateCode: row.candidateCode }));
const removedPairs = r9Candidates
  .filter((row) => !r10Keys.has(queryCandidateKey(row)))
  .map((row) => ({ caseNo: row.holdoutNo, rank: row.rank, candidateCode: row.candidateCode }));
const r9EmptyCases = r9Pool.filter((item) => item.finalReturned === 0).map((item) => item.holdoutNo);
const r10EmptyCases = r10Pool.filter((item) => item.finalReturned === 0).map((item) => item.holdoutNo);
const categoryMismatches = r10Candidates
  .filter((row) => row.categoryCode !== row.expectedCategory)
  .map((row) => ({ caseNo: row.holdoutNo, candidateCode: row.candidateCode, expected: row.expectedCategory, actual: row.categoryCode }));
const duplicates = duplicateCandidates(r10Candidates);
const case11 = r10Pool.find((item) => item.holdoutNo === 11);
const case16 = r10Pool.find((item) => item.holdoutNo === 16);

const regressionReady = [
  r9Pool.length === 30,
  r10Pool.length === 30,
  r9Candidates.length === 104,
  r10Candidates.length === 104,
  r10Pool.every((item) => item.finalSearchDiagnostics?.semanticAvailable === true),
  categoryMismatches.length === 0,
  duplicates.length === 0,
  sameArray(r9EmptyCases, r10EmptyCases),
  sameArray(changedCases, expectedChangedCases),
  sameArray(top1Changes.map((change) => change.caseNo), expectedTop1ChangedCases),
  addedPairs.length === 7,
  removedPairs.length === 7,
  case11?.criteriaSummary?.includes("FIT EXCLUDE RELAXED"),
  !case11?.criteriaSummary?.includes("FIT INCLUDE OVERSIZED"),
  case16?.criteriaSummary?.includes("STYLE INCLUDE ATHLEISURE"),
].every(Boolean);

const regressionReport = {
  generatedAt: new Date().toISOString(),
  ready: regressionReady,
  scope: "Frozen 30-query v7 regression, PUBLIC_REFERENCE clean-dataset candidates.",
  inputs: {
    r9CandidatesSha256: await sha256File(r9CandidatesFile),
    r10CandidatesSha256: await sha256File(r10CandidatesFile),
    r9PoolSha256: await sha256File(r9PoolFile),
    r10PoolSha256: await sha256File(r10PoolFile),
  },
  totals: {
    queryCount: r10Pool.length,
    r9CandidateRows: r9Candidates.length,
    r10CandidateRows: r10Candidates.length,
    semanticAvailable: r10Pool.filter((item) => item.finalSearchDiagnostics?.semanticAvailable === true).length,
    categoryMismatchCount: categoryMismatches.length,
    duplicateCandidateCount: duplicates.length,
  },
  emptyResultComparison: {
    r9Cases: r9EmptyCases,
    r10Cases: r10EmptyCases,
    newEmptyRegression: r10EmptyCases.filter((caseNo) => !r9EmptyCases.includes(caseNo)),
  },
  resultSetChanges: {
    changedCaseCount: changedCases.length,
    changedCases,
    addedPairCount: addedPairs.length,
    removedPairCount: removedPairs.length,
    addedPairs,
    removedPairs,
  },
  top1Changes: {
    count: top1Changes.length,
    cases: top1Changes,
  },
  rootFixEvidence: {
    coordinatedFitNegation: {
      caseNo: 11,
      criteriaSummary: case11?.criteriaSummary || null,
      hasRelaxedExclusion: case11?.criteriaSummary?.includes("FIT EXCLUDE RELAXED") || false,
      hasIncorrectPositiveOversized: case11?.criteriaSummary?.includes("FIT INCLUDE OVERSIZED") || false,
    },
    sportGarmentIntent: {
      caseNo: 16,
      criteriaSummary: case16?.criteriaSummary || null,
      hasAthleisureIntent: case16?.criteriaSummary?.includes("STYLE INCLUDE ATHLEISURE") || false,
      returnedCandidates: (r10ByCase.get(16) || []).map((row) => ({
        rank: row.rank,
        candidateCode: row.candidateCode,
        displayName: row.displayName,
        subCategoryCode: row.subCategoryCode,
      })),
    },
  },
  violations: { categoryMismatches, duplicateCandidates: duplicates },
  humanGate: {
    workbook,
    workbookSha256: await sha256File(workbook),
    rowCount: 10,
    manualColumns: "Y:AB",
    status: "PENDING",
    servingSwitch: "BLOCKED_UNTIL_MANUAL_CONFIRMATION",
  },
};

const equivalenceFile = path.join(outputRoot, "r10-shadow-equivalence-report.json");
const regressionFile = path.join(outputRoot, "r9-r10-regression-comparison-report.json");
await Promise.all([
  writeJson(equivalenceFile, equivalenceReport),
  writeJson(regressionFile, regressionReport),
]);

console.log(JSON.stringify({
  equivalenceFile,
  equivalenceReady,
  regressionFile,
  regressionReady,
  changedCases,
  top1ChangedCases: top1Changes.map((change) => change.caseNo),
}, null, 2));

if (!equivalenceReady || !regressionReady) process.exitCode = 1;
