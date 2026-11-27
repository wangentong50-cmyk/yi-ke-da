import fs from "node:fs";
import path from "node:path";

const projectRoot = process.cwd();
const previousOverlayPath = path.join(projectRoot,
  "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/reconciliation/" +
  "fabric-correction-overlay-final-70.json");
const auditRoot = path.join(projectRoot,
  "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision-full/items");
const outputPath = path.join(projectRoot,
  "outputs/fashion-rag-v1.1-20260807/phase21-r9-fabric-targeted/" +
  "fabric-correction-overlay-cumulative-76.json");

const targetJobIds = [
  "239_2_bottom",
  "263_2_bottom",
  "265_2_bottom",
  "268_2_bottom",
  "290_2_bottom",
  "299_2_bottom",
];

const readJson = (file) => JSON.parse(fs.readFileSync(file, "utf8").replace(/^\uFEFF/, ""));
const required = (condition, message) => {
  if (!condition) throw new Error(message);
};

const previous = readJson(previousOverlayPath);
required(previous.status === "APPROVED_PENDING_PREFLIGHT", "previous overlay is not approved");
required(previous.writesPerformed === false, "previous overlay records unexpected writes");
required(Array.isArray(previous.items) && previous.items.length === 70, "previous overlay must contain 70 items");

const merged = [...previous.items];
const existingJobIds = new Set(merged.map((item) => item.jobId));
required(existingJobIds.size === merged.length, "previous overlay contains duplicate job IDs");

targetJobIds.forEach((jobId, index) => {
  required(!existingJobIds.has(jobId), `target already exists in previous overlay: ${jobId}`);
  const auditPath = path.join(auditRoot, `${jobId}.json`);
  const audit = readJson(auditPath);
  required(audit.jobId === jobId, `audit identity mismatch: ${jobId}`);
  required(audit.itemIndex === 2, `unexpected item index: ${jobId}`);
  required(audit.categoryCode === "BOTTOM", `unexpected category: ${jobId}`);
  required(/^[0-9a-f]{64}$/.test(audit.cutoutSha256), `invalid cutout SHA-256: ${jobId}`);
  required(audit.sourceThickness === "LIGHT", `unexpected source thickness: ${jobId}`);
  required(audit.visionThickness === "MEDIUM", `unexpected vision thickness: ${jobId}`);
  required(audit.sourceBreathability === audit.visionBreathability,
    `breathability must remain unchanged: ${jobId}`);
  required(Number(audit.visionThicknessConfidence) >= 0.9,
    `thickness confidence below 0.9: ${jobId}`);
  required(audit.thicknessFieldStatus === "CHANGE_CANDIDATE",
    `audit did not mark thickness as a change candidate: ${jobId}`);

  merged.push({
    correctionId: `PHASE21-R9-FABRIC-${String(index + 1).padStart(3, "0")}`,
    jobId,
    itemIndex: audit.itemIndex,
    categoryCode: audit.categoryCode,
    cutoutSha256: audit.cutoutSha256,
    oldValues: {
      thicknessCode: audit.sourceThickness,
      breathabilityCode: audit.sourceBreathability,
    },
    newValues: {
      thicknessCode: audit.visionThickness,
      breathabilityCode: audit.sourceBreathability,
    },
    trackedFields: ["thicknessCode"],
    confidence: "HIGH",
    evidence: audit.visionThicknessEvidence,
    sourceAudit: path.relative(projectRoot, auditPath).replaceAll("\\", "/"),
    approvalBasis: "User approved the r9 targeted correction stage after visual audit reconciliation.",
    status: "APPROVED_PENDING_PREFLIGHT",
  });
});

required(new Set(merged.map((item) => item.jobId)).size === 76, "merged overlay identity count mismatch");

const output = {
  version: "fashion-rag-v1.1-r9-fabric-overlay-v1",
  generatedAt: "2026-08-07T01:45:00Z",
  status: "APPROVED_PENDING_PREFLIGHT",
  datasetRoot: "D:/小红书/wet/纯净数据_20260801",
  scope: "Cumulative effective fabric facts: preserve 70 applied corrections and add 6 denim thickness corrections.",
  sourceBatches: [
    path.relative(projectRoot, previousOverlayPath).replaceAll("\\", "/"),
    "outputs/fashion-rag-v1.1-20260805/phase19-fabric-properties/auto-vision-full/items",
  ],
  correctionCount: merged.length,
  writesPerformed: false,
  readyForMySqlWrite: false,
  issues: [],
  targetedJobIds: targetJobIds,
  items: merged,
};

fs.mkdirSync(path.dirname(outputPath), { recursive: true });
fs.writeFileSync(outputPath, `${JSON.stringify(output, null, 2)}\n`, "utf8");
process.stdout.write(`${outputPath}\nitems=${merged.length}\ntargeted=${targetJobIds.length}\n`);
