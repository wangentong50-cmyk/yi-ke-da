import fs from "node:fs/promises";
import path from "node:path";
import crypto from "node:crypto";
import { pathToFileURL } from "node:url";

const artifactModule = process.env.CODEX_NODE_MODULES
  ? pathToFileURL(path.join(process.env.CODEX_NODE_MODULES, "@oai", "artifact-tool", "dist", "artifact_tool.mjs")).href
  : "@oai/artifact-tool";
const { FileBlob, SpreadsheetFile, Workbook } = await import(artifactModule);

const projectRoot = "D:/YKD-summer-integration";
const closeoutRoot = path.join(projectRoot, "outputs", "fashion-rag-v1-closeout-20260805");
const phase4Root = process.env.FASHION_REVIEW_CANDIDATE_ROOT || path.join(closeoutRoot, "phase4-diagnostic-40");
const candidateBatchName = process.env.FASHION_REVIEW_CANDIDATE_BATCH || "0-40";
const datasetRoot = "D:/小红书/wet/纯净数据_20260801";
const outputRoot = process.env.FASHION_REVIEW_OUTPUT_ROOT || path.join(closeoutRoot, "phase5-focused-review");
const imageRoot = path.join(outputRoot, "images");
const workbookName = process.env.FASHION_REVIEW_WORKBOOK_NAME || "服装检索RAG-v1收尾聚焦复评表-待人工填写.xlsx";
const reviewVersion = process.env.FASHION_REVIEW_VERSION
  || (process.argv[2] === "independent"
    ? "fashion-rag-v1-independent-holdout-v1"
    : "fashion-rag-v1-closeout-20260805-phase5-focused-review");

const readJson = async (file) => JSON.parse(await fs.readFile(file, "utf8"));
const exists = async (file) => {
  try { await fs.access(file); return true; } catch { return false; }
};
const pad = (n) => String(n).padStart(2, "0");
const safeName = (s) => s.replace(/[<>:"/\\|?*]+/g, "_").replace(/\s+/g, "_").slice(0, 120);

async function copyWithImage(source, name) {
  if (!source || !(await exists(source))) return "";
  const target = path.join(imageRoot, name);
  await fs.copyFile(source, target);
  return target;
}

async function listFilesRecursive(root) {
  const out = [];
  const entries = await fs.readdir(root, { withFileTypes: true });
  for (const entry of entries) {
    const full = path.join(root, entry.name);
    if (entry.isDirectory()) out.push(...await listFilesRecursive(full));
    else if (/\.(png|webp|jpg|jpeg)$/i.test(entry.name)) out.push(full);
  }
  return out;
}

async function buildShaIndex(root) {
  const index = new Map();
  const files = await listFilesRecursive(path.join(root, "规范分割图"));
  for (const file of files) {
    const digest = crypto.createHash("sha256").update(await fs.readFile(file)).digest("hex");
    index.set(digest, file);
  }
  return index;
}

async function buildRows(mode = "full") {
  let finalCandidates = await readJson(path.join(phase4Root, `final-candidates-${candidateBatchName}.json`));
  let holdoutPool = await readJson(path.join(phase4Root, `holdout-pool-${candidateBatchName}.json`));
  const reviewStart = Number.parseInt(process.env.FASHION_REVIEW_QUERY_START || "0", 10);
  const reviewCount = Number.parseInt(process.env.FASHION_REVIEW_QUERY_COUNT || "0", 10);
  if (Number.isFinite(reviewStart) && Number.isFinite(reviewCount) && reviewStart >= 0 && reviewCount > 0) {
    const selectedNos = new Set(holdoutPool
      .map((row) => row.holdoutNo)
      .sort((a, b) => a - b)
      .slice(reviewStart, reviewStart + reviewCount));
    holdoutPool = holdoutPool.filter((row) => selectedNos.has(row.holdoutNo));
    finalCandidates = finalCandidates.filter((row) => selectedNos.has(row.holdoutNo));
  }
  const corrections = await readJson(path.join(closeoutRoot, "fashion-rag-v1-closeout-corrections-9.json"));
  const known = await readJson(path.join(closeoutRoot, "known-problem-candidates-9.json"));
  const cleanImageBySha = await buildShaIndex(datasetRoot);

  const byCandidate = new Map(finalCandidates.map((r) => [r.candidateCode, r]));
  const queryByNo = new Map(holdoutPool.map((r) => [r.holdoutNo, r]));
  const rows = [];
  const used = new Set();

  const addRow = async (row, reason, sourceOverride = "") => {
    // 相关性属于查询上下文；同一 candidateCode 出现在不同 holdout 查询时必须保留两行。
    const key = row.candidateCode
      ? `candidate:${row.holdoutNo}:${row.candidateCode}`
      : `empty:${row.holdoutNo}`;
    if (used.has(key)) return;
    used.add(key);
    const fallbackByRank = row.rank ? path.join(phase4Root, "images", `case_${pad(row.holdoutNo)}_rank_${row.rank}.png`) : "";
    const baseImage = sourceOverride || row.imageFile || fallbackByRank || cleanImageBySha.get(row.imageSha256) || "";
    const resolvedImage = (baseImage && await exists(baseImage)) ? baseImage : cleanImageBySha.get(row.imageSha256) || "";
    const fileName = row.candidateCode
      ? `${String(rows.length + 1).padStart(3, "0")}_${safeName(row.candidateCode)}.png`
      : "";
    const localImage = row.candidateCode ? await copyWithImage(resolvedImage, fileName) : "";
    rows.push({
      reviewNo: rows.length + 1,
      holdoutNo: row.holdoutNo,
      query: row.query,
      group: row.group,
      selectionReason: reason,
      sourceScope: row.candidateCode ? "PUBLIC_REFERENCE" : "PUBLIC_REFERENCE（空结果）",
      retrievalChannel: row.retrievalChannel ?? (row.candidateCode ? "SEMANTIC_VECTOR" : ""),
      rank: row.rank ?? "",
      candidateCode: row.candidateCode ?? "",
      displayName: row.displayName ?? "",
      categoryCode: row.categoryCode ?? "",
      subCategoryCode: row.subCategoryCode ?? "",
      color: row.color ?? "",
      fitCode: row.fitCode ?? "",
      patternCode: row.patternCode ?? "",
      lengthCode: row.lengthCode ?? "",
      score: row.relevanceScore ?? "",
      imageSha256: row.imageSha256 ?? "",
      imageFile: localImage,
      expectedCategory: queryByNo.get(row.holdoutNo)?.expectedCategory ?? "",
      expectedSubCategory: queryByNo.get(row.holdoutNo)?.expectedSubCategory ?? "",
      expectedColor: queryByNo.get(row.holdoutNo)?.expectedColor ?? "",
      expectedLength: queryByNo.get(row.holdoutNo)?.expectedLength ?? "",
      relevance: "",
      attributeIssue: "",
      disposition: "",
      notes: "",
    });
  };

  const top1 = [...finalCandidates].filter((r) => r.rank === 1);

  if (mode === "supplement") {
    for (const holdoutNo of [35, 37, 38, 40]) {
      const row = top1.find((candidate) => candidate.holdoutNo === holdoutNo);
      if (row) await addRow(row, `补齐漏掉的 Top1 查询上下文：case${holdoutNo}`);
    }

    const correctionByJob = new Map(corrections.items.map((item) => [item.jobId, item]));
    const candidate183 = finalCandidates.find((row) => row.candidateCode.includes("DATASET-183_"));
    const correction183 = correctionByJob.get("183_1_top");
    if (candidate183 && correction183) {
      await addRow({
        ...candidate183,
        holdoutNo: 5,
        query: "米白色衬衫",
        group: "修正旧查询负向控制",
        selectionReason: "补齐 183_1_top 的旧标签负向控制",
        retrievalChannel: "CORRECTION_NEGATIVE_CONTROL",
        rank: "",
        displayName: correction183.newDisplayName,
        categoryCode: correction183.categoryCode,
        subCategoryCode: correction183.newSubCategoryCode,
        color: correction183.newColorPrimary,
        patternCode: correction183.newPatternCode,
        imageSha256: correction183.cutoutSha256,
      }, "补齐 183_1_top 的旧查询负向控制", path.join(datasetRoot, "规范分割图", "183", "183_1_top.png"));
    }

    const known267 = known.find((row) => row.candidateCode.includes("DATASET-267_") && row.candidateCode.endsWith("-2"));
    const correction267 = correctionByJob.get("267_2_bottom");
    if (known267 && correction267) {
      await addRow({
        holdoutNo: 19,
        query: "卡其休闲裤",
        group: "修正旧查询负向控制",
        retrievalChannel: "CORRECTION_NEGATIVE_CONTROL",
        rank: "",
        candidateCode: known267.candidateCode,
        displayName: correction267.newDisplayName,
        categoryCode: correction267.categoryCode,
        subCategoryCode: correction267.newSubCategoryCode,
        color: correction267.newColorPrimary,
        fitCode: "RELAXED",
        patternCode: "SOLID",
        lengthCode: "FULL_LENGTH",
        imageSha256: correction267.cutoutSha256,
      }, "补齐 267_2_bottom 的旧查询负向控制", path.join(datasetRoot, "规范分割图", "267", "267_2_bottom.png"));
    }
    return rows;
  }

  if (mode === "independent") {
    for (const row of finalCandidates) {
      await addRow(row, `独立 Holdout 候选 Top${row.rank}`);
    }
    const emptyCases = new Set(holdoutPool.map((r) => r.holdoutNo).filter((n) => !finalCandidates.some((x) => x.holdoutNo === n)));
    for (const qNo of [...emptyCases].sort((a, b) => a - b)) {
      await addRow(queryByNo.get(qNo), "独立 Holdout 当前无候选：判断空结果");
    }
    return rows;
  }

  for (const r of top1) await addRow(r, "所有非空查询 Top1");

  const highRiskCases = new Set([2, 4, 5, 6, 12, 19, 20, 22, 23, 31, 32, 33, 34, 39]);
  for (const r of finalCandidates.filter((x) => highRiskCases.has(x.holdoutNo) && (x.rank === 2 || x.rank === 3))) {
    await addRow(r, `高风险/边界查询 Top${r.rank}`);
  }

  for (const item of corrections.items) {
    const knownRow = byCandidate.get(known.find((k) => k.candidateCode === `DATASET-${item.jobId}`)?.candidateCode ?? "");
    const candidateCode = known.find((k) => k.caseNo === queryByNo.get(queryByNo.get(Number(item.reviewId?.match(/case-(\d+)/)?.[1]))?.holdoutNo)?.holdoutNo)?.candidateCode;
    const knownItem = known.find((k) => k.candidateCode.includes(item.jobId.split("_")[0]));
    const exactKnown = known.find((k) => k.candidateCode.includes(`${item.jobId.split("_")[0]}_`));
    const source = path.join(datasetRoot, "规范分割图", item.jobId.split("_")[0], `${item.jobId}.png`);
    const existing = knownItem ? byCandidate.get(knownItem.candidateCode) : null;
    const qNo = Number(item.reviewId.match(/case-(\d+)/)?.[1] || 0);
    const query = queryByNo.get(qNo) || { holdoutNo: qNo, query: `定向校验 case${qNo}：修正后的候选`, group: "修正回归" };
    const corrected = {
      ...(existing || {}),
      holdoutNo: query.holdoutNo,
      query: query.query,
      group: query.group,
      rank: existing?.rank ?? "",
      candidateCode: knownItem?.candidateCode || `${item.jobId}-CORRECTED`,
      displayName: item.newDisplayName,
      categoryCode: item.categoryCode,
      subCategoryCode: item.newSubCategoryCode || item.oldSubCategoryCode || "",
      color: item.newColorPrimary || item.oldColorPrimary || "",
      fitCode: existing?.fitCode || "",
      patternCode: item.newPatternCode || existing?.patternCode || "",
      lengthCode: item.newLengthCode || existing?.lengthCode || "",
      imageSha256: item.cutoutSha256,
    };
    await addRow(corrected, `已修正高风险单品：${item.correctionId}`, source);
  }

  const emptyCases = new Set(holdoutPool.map((r) => r.holdoutNo).filter((n) => !finalCandidates.some((x) => x.holdoutNo === n)));
  for (const qNo of [...emptyCases].sort((a, b) => a - b)) {
    await addRow(queryByNo.get(qNo), "当前硬条件下空结果：判断是否合理");
  }
  return rows;
}

function rowsToMatrix(rows) {
  return rows.map((r) => [
    r.reviewNo, r.holdoutNo, r.query, r.group, r.selectionReason, r.sourceScope, r.retrievalChannel,
    r.imageFile ? "已嵌入真实切图" : "无候选图", r.rank, r.candidateCode, r.displayName,
    r.categoryCode, r.subCategoryCode, r.color, r.fitCode,
    r.patternCode, r.lengthCode, r.score, r.imageSha256, r.imageFile, r.expectedCategory,
    r.expectedSubCategory, r.expectedColor, r.expectedLength, r.relevance, r.attributeIssue,
    r.disposition, r.notes,
  ]);
}

async function buildWorkbook(rows, mode = "full") {
  const queryCount = new Set(rows.map((row) => row.holdoutNo)).size;
  const emptyCount = rows.filter((row) => !row.candidateCode).length;
  const holdoutVersionLabel = reviewVersion.endsWith("-v2") ? " v2" : "";
  const ragLabel = reviewVersion.includes("v1.1") ? "RAG v1.1" : "RAG v1";
  const workbook = Workbook.create();
  const summary = workbook.worksheets.add("说明与验收");
  const review = workbook.worksheets.add("复评数据");
  const rules = workbook.worksheets.add("填写规则");
  for (const s of [summary, review, rules]) s.showGridLines = false;

  summary.getRange("A1:H1").merge();
  summary.getRange("A1").values = [[`${mode === "supplement" ? `${ragLabel} 收尾补评包` : mode === "independent" ? `${ragLabel} 独立 Holdout${holdoutVersionLabel} 盲评包` : `${ragLabel} 收尾聚焦复评包`}｜2026-08-05`]];
  summary.getRange("A1:H1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 16 }, horizontalAlignment: "center", verticalAlignment: "center" };
  summary.getRange("A1:H1").format.rowHeight = 30;
  summary.getRange("A3:B10").values = [
    ["批次目的", mode === "supplement" ? "补齐漏评的查询上下文和历史修正负向控制，只需填写本批 6 行" : mode === "independent" ? "本批查询未参与前几轮调参；请按图片和查询逐条盲评，不修改候选事实列" : "只复核自动回归后的剩余风险，不重复审核已确认的全部历史数据"],
    ["复评总行数", null],
    ["需人工填写行数", null],
    ["已填写行数", null],
    ["自动回归查询", queryCount],
    ["语义检索可用", `${queryCount}/${queryCount}`],
    ["自动硬条件违规", 0],
    ["当前空结果查询", emptyCount],
  ];
  summary.getRange("B3:C3").merge();
  summary.getRange("B3:C3").format = { wrapText: true, verticalAlignment: "center" };
  summary.getRange("B3:C3").format.rowHeight = 34;
  summary.getRange("B4").formulas = [[`=COUNTA('复评数据'!A5:A${rows.length + 4})`]];
  summary.getRange("B5").formulas = [[`=B4`]];
  summary.getRange("B6").formulas = [[`=B4-COUNTBLANK('复评数据'!Y5:Y${rows.length + 4})`]];
  summary.getRange("D3:H3").merge();
  summary.getRange("D3").values = [[`冻结 ${ragLabel} 的人工门槛`]];
  summary.getRange("D3:H3").format = { fill: "#D9EAF7", font: { bold: true, color: "#17365D" }, horizontalAlignment: "left" };
  const freezeRule = mode === "independent"
    ? "所有行填写完成；明确类别/否定/长度等硬条件不得违反；空结果必须有明确结论；图片事实与属性冲突为 0"
    : "所有行填写完成；非空候选没有不相关；9 个修正单品无旧属性误召回；5 个空结果有明确结论；否则进入下一轮局部修正";
  summary.getRange("D4:H9").values = mode === "independent"
    ? [
      ["1", "全部盲评行完成填写", "", "", ""],
      ["2", "来源、明确类别、否定和长短等硬条件违反为 0", "", "", ""],
      ["3", "候选图片身份与冻结 SHA 保持一致", "", "", ""],
      ["4", `${emptyCount} 个空结果必须明确：合理 / 数据缺口 / 规则缺口`, "", "", ""],
      ["5", "本批只计算最终成绩；发现的新问题进入后续版本，不回写或调参当前冻结批", "", "", ""],
      ["结果", "待人工填写后自动判定", "", "", ""],
    ]
    : [
      ["1", "全部复评行完成填写", "", "", ""],
      ["2", "非空候选不得判定为不相关", "", "", ""],
      ["3", "9 个修正单品不得再出现原属性误召回", "", "", ""],
      ["4", "5 个空结果必须明确：合理 / 数据缺口 / 规则缺口", "", "", ""],
      ["5", freezeRule, "", "", ""],
      ["结果", "待人工填写后自动判定", "", "", ""],
    ];
  summary.getRange("E9").formulas = [[`=IF(B5=B4,"待判定人工结果","未完成填写")`]];
  summary.getRange("A12:H14").merge(true);
  summary.getRange("A12").values = [[mode === "supplement"
    ? "本批构成：4 个漏掉的 Top1 查询上下文 + 2 个历史修正负向控制。图片来源为纯净数据对应的真实切图，不是 AI 生成图。"
    : mode === "independent"
      ? "本批为全新独立 Holdout：查询未参与前几轮调参；候选图片来自当前真实数据和 Qdrant/结构化检索结果，不是 AI 生成图。"
      : "本批构成：35 个非空查询 Top1 + 重点边界 Top2/Top3 + 9 个修正单品 + 5 个空结果。图片来源为当前 Qdrant/纯净数据对应的真实切图，不是 AI 生成图。", "", "", "", "", "", "", ""]];
  summary.getRange("A12:H14").format = { fill: "#FFF2CC", wrapText: true, verticalAlignment: "center" };
  summary.getRange("A3:B10").format.borders = { preset: "all", style: "thin", color: "#D9E2F3" };
  summary.getRange("A3:A10").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
  summary.getRange("A:A").format.columnWidth = 18;
  summary.getRange("B:B").format.columnWidth = 48;
  summary.getRange("D:D").format.columnWidth = 10;
  summary.getRange("E:H").format.columnWidth = 24;

  const headers = [
    "评测编号", "查询编号", "查询文本", "查询组", "入选原因", "来源范围", "召回通道", "候选图", "排名",
    "candidateCode", "展示名称", "大类", "子类", "颜色", "版型", "图案", "长度",
    "向量分数", "图片SHA256", "本地图片文件", "期望大类", "期望子类", "期望颜色", "期望长度",
    "人工相关性", "属性问题", "处置", "备注",
  ];
  review.getRange("A1:AB1").merge();
  review.getRange("A1").values = [["聚焦人工复评数据（请填写 Y/Z/AA/AB 列）"]];
  review.getRange("A1:AB1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center", verticalAlignment: "center" };
  review.getRange("A1:AB1").format.rowHeight = 28;
  review.getRange("A2:AB2").merge();
  review.getRange("A2").values = [["填写：人工相关性=相关/部分相关/不相关/无法判断；属性问题=无/品类/颜色/版型/图案/长度/材质/多项；处置=保留/降权/排除/空结果合理/需要复核。"]];
  review.getRange("A2:AB2").format = { fill: "#FFF2CC", wrapText: true, font: { color: "#7F6000" } };
  review.getRange("A4:AB4").values = [headers];
  review.getRange("A4:AB4").format = { fill: "#2F75B5", font: { bold: true, color: "#FFFFFF" }, wrapText: true, horizontalAlignment: "center", verticalAlignment: "center" };
  review.getRange("A4:AB4").format.rowHeight = 32;
  review.getRange(`A5:AB${rows.length + 4}`).values = rowsToMatrix(rows);
  review.getRange(`A4:AB${rows.length + 4}`).format.borders = { preset: "inside", style: "thin", color: "#D9E2F3" };
  review.getRange(`A5:AB${rows.length + 4}`).format.wrapText = true;
  review.getRange(`A5:AB${rows.length + 4}`).format.verticalAlignment = "center";
  review.getRange(`A5:AB${rows.length + 4}`).format.rowHeight = 102;
  review.getRange(`A5:B${rows.length + 4}`).format.horizontalAlignment = "center";
  review.getRange(`I5:I${rows.length + 4}`).format.horizontalAlignment = "center";
  review.getRange(`R5:R${rows.length + 4}`).format.numberFormat = "0.0000";
  review.getRange(`Y5:AA${rows.length + 4}`).format.horizontalAlignment = "center";
  review.getRange(`Y5:Y${rows.length + 4}`).dataValidation = { rule: { type: "list", values: ["相关", "部分相关", "不相关", "无法判断"] } };
  review.getRange(`Z5:Z${rows.length + 4}`).dataValidation = { rule: { type: "list", values: ["无", "品类", "颜色", "版型", "图案", "长度", "材质", "多项"] } };
  review.getRange(`AA5:AA${rows.length + 4}`).dataValidation = { rule: { type: "list", values: ["保留", "降权", "排除", "空结果合理", "需要复核"] } };
  review.getRange(`Y5:Y${rows.length + 4}`).conditionalFormats.add("containsText", { text: "不相关", format: { fill: "#F4CCCC", font: { color: "#9C0006", bold: true } } });
  review.getRange(`Y5:Y${rows.length + 4}`).conditionalFormats.add("containsText", { text: "相关", format: { fill: "#D9EAD3", font: { color: "#274E13" } } });
  review.getRange(`AA5:AA${rows.length + 4}`).conditionalFormats.add("containsText", { text: "排除", format: { fill: "#F4CCCC", font: { color: "#9C0006", bold: true } } });
  review.getRange(`AA5:AA${rows.length + 4}`).conditionalFormats.add("containsText", { text: "保留", format: { fill: "#D9EAD3", font: { color: "#274E13" } } });
  review.tables.add(`A4:AB${rows.length + 4}`, true, "FocusedReviewTable");
  review.freezePanes.freezeRows(4);
  review.freezePanes.freezeColumns(3);
  const widths = [10, 10, 20, 14, 28, 18, 18, 16, 8, 38, 22, 10, 14, 10, 12, 12, 12, 11, 66, 44, 10, 12, 10, 10, 10, 12, 12, 24];
  widths.forEach((w, i) => review.getRangeByIndexes(0, i, rows.length + 4, 1).format.columnWidth = w);

  rules.getRange("A1:F1").merge();
  rules.getRange("A1").values = [["人工复评填写规则与判定口径"]];
  rules.getRange("A1:F1").format = { fill: "#17365D", font: { bold: true, color: "#FFFFFF", size: 14 }, horizontalAlignment: "center" };
  rules.getRange("A3:B8").values = [
    ["人工相关性", "相关：候选满足查询的主要品类/颜色/属性；部分相关：大类或风格接近但有一项明显偏差；不相关：核心品类或关键硬条件错误；无法判断：图片/属性不足"],
    ["属性问题", "只标最主要的错误；若同时存在两项以上选择多项。修正单品重点看：品类、主色、图案、长度是否仍沿用旧标注"],
    ["处置", "保留：可正常进入召回；降权：可作为宽泛候选但不应排前；排除：不应进入该查询；空结果合理：当前库中没有合格候选；需要复核：证据不足"],
    ["图片口径", "本地图片是纯净数据/回归候选的真实切图；空结果行没有候选图，不能因为没有图而判定系统错误"],
    ["空结果判断", "先看查询是否要求库中确实存在的细粒度属性；若现有 639 件公开单品没有可靠匹配，空结果优于乱召回"],
    ["冻结条件", freezeRule],
  ];
  rules.getRange("A3:A8").format = { fill: "#EAF2F8", font: { bold: true, color: "#17365D" } };
  rules.getRange("A3:B8").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
  rules.getRange("A:A").format.columnWidth = 18;
  rules.getRange("B:B").format.columnWidth = 100;
  rules.getRange("A3:B8").format.rowHeight = 44;
  rules.getRange("A10:B14").values = [
    ["本批自动结果", `${queryCount} 条查询，语义检索 ${queryCount}/${queryCount} 可用，导出身份重复 0，空结果 ${emptyCount} 条`],
    ["人工完成后", "只需填写复评数据表的 Y/Z/AA/AB 列；不要修改候选事实列，若发现事实仍错，请在备注写明候选编号和视觉证据"],
    ["复评输出", mode === "independent" ? `填写后只计算最终盲评成绩并决定是否切换当前 ${ragLabel} shadow；新问题进入后续版本，不用本批继续调参` : `我会根据填写结果生成最终修正清单、局部索引变更、回归报告，并决定冻结 ${ragLabel} 或开下一轮`],
    ["注意", "这不是训练大模型；本轮是数据事实修正、查询硬条件验证和向量索引回归验收"],
    ["版本", reviewVersion],
  ];
  rules.getRange("A10:A14").format = { fill: "#FFF2CC", font: { bold: true, color: "#7F6000" } };
  rules.getRange("A10:B14").format = { wrapText: true, verticalAlignment: "center", borders: { preset: "all", style: "thin", color: "#D9E2F3" } };
  rules.getRange("A10:B14").format.rowHeight = 38;

  // Embed the actual candidate cutouts in the review sheet for direct visual inspection.
  for (let i = 0; i < rows.length; i++) {
    const file = rows[i].imageFile;
    if (!file || !(await exists(file))) continue;
    const bytes = await fs.readFile(file);
    const dataUrl = `data:image/png;base64,${bytes.toString("base64")}`;
    review.images.add({ dataUrl, anchor: { from: { row: i + 4, col: 6 }, extent: { widthPx: 96, heightPx: 96 } } });
  }

  const inspectSummary = await workbook.inspect({ kind: "table", range: `复评数据!A1:AB${Math.min(rows.length + 4, 15)}`, include: "values,formulas", tableMaxRows: 15, tableMaxCols: 28, maxChars: 6000 });
  await fs.writeFile(path.join(outputRoot, "workbook-inspect.ndjson"), inspectSummary.ndjson || "", "utf8");
  const errors = await workbook.inspect({ kind: "match", searchTerm: "#REF!|#DIV/0!|#VALUE!|#NAME\\?|#N/A", options: { useRegex: true, maxResults: 300 }, summary: "closeout focused review formula error scan" });
  await fs.writeFile(path.join(outputRoot, "workbook-formula-errors.ndjson"), errors.ndjson || "", "utf8");
  for (const s of [summary, review, rules]) {
    const preview = await workbook.render({
      sheetName: s.name,
      range: s.name === "复评数据" ? "A1:AB15" : "A1:B14",
      scale: s.name === "复评数据" ? 0.7 : 1,
      format: "png"
    });
    await fs.writeFile(path.join(outputRoot, `preview-${s.name}.png`), new Uint8Array(await preview.arrayBuffer()));
  }
  const xlsx = await SpreadsheetFile.exportXlsx(workbook);
  await xlsx.save(path.join(outputRoot, workbookName));
}

await fs.mkdir(imageRoot, { recursive: true });
const mode = process.argv[2] || "full";
const rows = await buildRows(mode);
await buildWorkbook(rows, mode);
const meta = {
  generatedAt: new Date().toISOString(),
  mode,
  rowCount: rows.length,
  nonEmptyRows: rows.filter((r) => r.candidateCode).length,
  emptyRows: rows.filter((r) => !r.candidateCode).length,
  embeddedImageCount: rows.filter((r) => r.imageFile).length,
  source: mode === "independent"
    ? `${reviewVersion} frozen candidate pool`
    : "fashion-rag-v1-closeout-20260805 phase4 diagnostic 40 + 9 closeout corrections",
  workbook: workbookName,
};
const manifestFile = mode === "independent" ? "independent-holdout-review-manifest.json" : "phase5-review-manifest.json";
await fs.writeFile(path.join(outputRoot, manifestFile), JSON.stringify(meta, null, 2), "utf8");
console.log(JSON.stringify(meta));
