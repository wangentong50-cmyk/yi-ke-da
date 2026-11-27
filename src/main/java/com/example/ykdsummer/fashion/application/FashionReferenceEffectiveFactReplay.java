package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Replays the applied correction audit over immutable clean reference facts. */
public final class FashionReferenceEffectiveFactReplay {
    private static final Set<String> ALL_VALUE_FIELDS = Set.of(
            "displayName", "subCategoryCode", "colorPrimary", "fitCode", "patternCode",
            "silhouetteCode", "lengthCode", "sleeveCode", "collarCode", "closureCode",
            "legShapeCode", "materialTags");

    public ReplayReport replay(List<EffectiveFact> cleanFacts, List<AppliedCorrection> corrections,
            int expectedFactCount) {
        List<ReplayIssue> issues = new ArrayList<>();
        Map<String, EffectiveFact> facts = new LinkedHashMap<>();
        Set<String> identities = new HashSet<>();
        Set<String> cutoutHashes = new HashSet<>();

        for (EffectiveFact fact : cleanFacts == null ? List.<EffectiveFact>of() : cleanFacts) {
            EffectiveFact normalized = fact.normalized();
            if (normalized.jobId().isBlank()) {
                issues.add(issue("BASE_JOB_ID_MISSING", "", "clean fact has no jobId"));
                continue;
            }
            if (facts.putIfAbsent(normalized.jobId(), normalized) != null) {
                issues.add(issue("BASE_JOB_ID_DUPLICATE", normalized.jobId(), "jobId occurs more than once"));
            }
            String identity = normalized.itemIndex() + "|" + normalized.categoryCode() + "|" + normalized.cutoutSha256();
            if (!identities.add(identity)) {
                issues.add(issue("BASE_IDENTITY_DUPLICATE", normalized.jobId(), "item/category/SHA identity is duplicated"));
            }
            if (!normalized.cutoutSha256().isBlank() && !cutoutHashes.add(normalized.cutoutSha256())) {
                issues.add(issue("BASE_CUTOUT_SHA_DUPLICATE", normalized.jobId(), "cutout SHA is assigned more than once"));
            }
        }
        if (facts.size() != expectedFactCount) {
            issues.add(issue("BASE_FACT_COUNT_MISMATCH", "",
                    "expected=" + expectedFactCount + ", actual=" + facts.size()));
        }

        List<AppliedCorrection> ordered = new ArrayList<>(corrections == null ? List.of() : corrections);
        ordered.sort(Comparator.comparingLong(AppliedCorrection::batchId)
                .thenComparingLong(AppliedCorrection::itemId));
        Set<String> correctionIds = new HashSet<>();
        Set<String> blockedJobs = new HashSet<>();
        List<AppliedCorrection> applied = new ArrayList<>();
        for (AppliedCorrection correction : ordered) {
            AppliedCorrection normalized = correction.normalized();
            if (!correctionIds.add(normalized.correctionId())) {
                issues.add(issue("CORRECTION_ID_DUPLICATE", normalized.jobId(), normalized.correctionId()));
                blockedJobs.add(normalized.jobId());
                continue;
            }
            if (!Set.of("APPLIED", "VERIFIED").contains(normalized.batchStatus())
                    || !Set.of("APPLIED", "VERIFIED").contains(normalized.itemStatus())) {
                issues.add(issue("CORRECTION_NOT_APPLIED", normalized.jobId(), normalized.correctionId()));
                continue;
            }
            EffectiveFact current = facts.get(normalized.jobId());
            if (current == null) {
                issues.add(issue("CORRECTION_TARGET_MISSING", normalized.jobId(), normalized.correctionId()));
                blockedJobs.add(normalized.jobId());
                continue;
            }
            if (blockedJobs.contains(normalized.jobId())) {
                issues.add(issue("CORRECTION_CHAIN_BLOCKED", normalized.jobId(), normalized.correctionId()));
                continue;
            }
            if (current.itemIndex() != normalized.itemIndex()
                    || !current.categoryCode().equals(normalized.categoryCode())
                    || !current.cutoutSha256().equals(normalized.cutoutSha256())) {
                issues.add(issue("CORRECTION_IDENTITY_MISMATCH", normalized.jobId(), normalized.correctionId()));
                blockedJobs.add(normalized.jobId());
                continue;
            }
            if (!current.values().matches(normalized.oldValues(), normalized.trackedFields())) {
                issues.add(issue("CORRECTION_OLD_VALUES_DISCONTINUOUS", normalized.jobId(),
                        normalized.correctionId() + ": expected=" + current.values()
                                + ", auditOld=" + normalized.oldValues()));
                blockedJobs.add(normalized.jobId());
                continue;
            }
            facts.put(normalized.jobId(), current.withValues(
                    current.values().overlay(normalized.newValues(), normalized.trackedFields())));
            applied.add(normalized);
        }

        List<EffectiveFact> effective = facts.values().stream()
                .sorted(Comparator.comparing(EffectiveFact::jobId)).toList();
        return new ReplayReport(effective, List.copyOf(applied), List.copyOf(issues));
    }

    public ReplayReport requireReady(List<EffectiveFact> cleanFacts, List<AppliedCorrection> corrections,
            int expectedFactCount) {
        ReplayReport report = replay(cleanFacts, corrections, expectedFactCount);
        if (!report.ready()) throw new EffectiveFactReplayException(report);
        return report;
    }

    public static EffectiveFact fromCleanAsset(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        JsonNode item = asset.metadata();
        JsonNode construction = item.path("constructionDetails");
        return new EffectiveFact(asset.jobId(), asset.sourceNumber(), asset.itemIndex(), asset.category(),
                asset.cutoutSha256(), new FactValues(
                        text(item, "displayName"),
                        text(item, "subCategoryCode"),
                        text(item.path("colors"), "primaryCode"),
                        text(item, "fitCode"),
                        text(item, "patternCode"),
                        text(item, "silhouetteCode"),
                        text(item, "lengthCode"),
                        text(construction, "sleeve"),
                        text(construction, "collar"),
                        text(construction, "closure"),
                        text(construction, "legShape"),
                        textList(item.path("materialCodes"))));
    }

    public static FactValues valuesFrom(JsonNode node) {
        return new FactValues(text(node, "displayName"), text(node, "subCategoryCode"),
                text(node, "colorPrimary"), text(node, "fitCode"), text(node, "patternCode"),
                text(node, "silhouetteCode"), text(node, "lengthCode"), text(node, "sleeveCode"),
                text(node, "collarCode"), text(node, "closureCode"), text(node, "legShapeCode"),
                textList(node.path("materialTags")));
    }

    public static ParsedAuditValues auditValuesFrom(JsonNode oldNode, JsonNode newNode) {
        if (oldNode == null || newNode == null || !oldNode.isObject() || !newNode.isObject()) {
            throw new IllegalArgumentException("correction audit values must contain old and new JSON objects");
        }
        Set<String> tracked = new LinkedHashSet<>();
        for (String field : ALL_VALUE_FIELDS) {
            if (oldNode.has(field) && newNode.has(field)) tracked.add(field);
        }
        FactValues oldValues = valuesFrom(oldNode);
        FactValues rawNew = valuesFrom(newNode);
        // Correction manifests use a blank new scalar or empty material list to mean "retain current value".
        FactValues newValues = oldValues.overlay(rawNew, tracked, true);
        return new ParsedAuditValues(oldValues, newValues, tracked);
    }

    private static ReplayIssue issue(String code, String jobId, String detail) {
        return new ReplayIssue(code, safe(jobId), safe(detail));
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? "" : value.asText("");
    }

    private static List<String> textList(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<String> values = new ArrayList<>();
        node.forEach(value -> { if (value.isTextual()) values.add(value.asText()); });
        return values;
    }

    private static String safe(String value) {
        return value == null ? "" : value.strip();
    }

    private static String code(String value) {
        return safe(value).toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }

    private static String hash(String value) {
        return safe(value).toLowerCase(Locale.ROOT);
    }

    private static List<String> codes(List<String> values) {
        Set<String> normalized = new LinkedHashSet<>();
        if (values != null) values.stream().map(FashionReferenceEffectiveFactReplay::code)
                .filter(value -> !value.isBlank()).sorted().forEach(normalized::add);
        return List.copyOf(normalized);
    }

    public record FactValues(String displayName, String subCategoryCode, String colorPrimary,
                             String fitCode, String patternCode, String silhouetteCode, String lengthCode,
                             String sleeveCode, String collarCode, String closureCode, String legShapeCode,
                             List<String> materialTags) {
        public FactValues {
            displayName = safe(displayName);
            subCategoryCode = code(subCategoryCode);
            colorPrimary = code(colorPrimary);
            fitCode = code(fitCode);
            patternCode = code(patternCode);
            silhouetteCode = code(silhouetteCode);
            lengthCode = code(lengthCode);
            sleeveCode = code(sleeveCode);
            collarCode = code(collarCode);
            closureCode = code(closureCode);
            legShapeCode = code(legShapeCode);
            materialTags = codes(materialTags);
        }

        boolean matches(FactValues expected, Set<String> fields) {
            for (String field : fields) if (!fieldValue(field).equals(expected.fieldValue(field))) return false;
            return true;
        }

        FactValues overlay(FactValues replacement, Set<String> fields) {
            return overlay(replacement, fields, false);
        }

        private FactValues overlay(FactValues replacement, Set<String> fields, boolean blankMeansRetain) {
            return new FactValues(
                    selected("displayName", displayName, replacement.displayName, fields, blankMeansRetain),
                    selected("subCategoryCode", subCategoryCode, replacement.subCategoryCode, fields, blankMeansRetain),
                    selected("colorPrimary", colorPrimary, replacement.colorPrimary, fields, blankMeansRetain),
                    selected("fitCode", fitCode, replacement.fitCode, fields, blankMeansRetain),
                    selected("patternCode", patternCode, replacement.patternCode, fields, blankMeansRetain),
                    selected("silhouetteCode", silhouetteCode, replacement.silhouetteCode, fields, blankMeansRetain),
                    selected("lengthCode", lengthCode, replacement.lengthCode, fields, blankMeansRetain),
                    selected("sleeveCode", sleeveCode, replacement.sleeveCode, fields, blankMeansRetain),
                    selected("collarCode", collarCode, replacement.collarCode, fields, blankMeansRetain),
                    selected("closureCode", closureCode, replacement.closureCode, fields, blankMeansRetain),
                    selected("legShapeCode", legShapeCode, replacement.legShapeCode, fields, blankMeansRetain),
                    fields.contains("materialTags") && !(blankMeansRetain && replacement.materialTags.isEmpty())
                            ? replacement.materialTags : materialTags);
        }

        private Object fieldValue(String field) {
            return switch (field) {
                case "displayName" -> displayName;
                case "subCategoryCode" -> subCategoryCode;
                case "colorPrimary" -> colorPrimary;
                case "fitCode" -> fitCode;
                case "patternCode" -> patternCode;
                case "silhouetteCode" -> silhouetteCode;
                case "lengthCode" -> lengthCode;
                case "sleeveCode" -> sleeveCode;
                case "collarCode" -> collarCode;
                case "closureCode" -> closureCode;
                case "legShapeCode" -> legShapeCode;
                case "materialTags" -> materialTags;
                default -> throw new IllegalArgumentException("unknown effective fact field: " + field);
            };
        }

        private static String selected(String field, String current, String replacement,
                Set<String> fields, boolean blankMeansRetain) {
            if (!fields.contains(field) || (blankMeansRetain && replacement.isBlank())) return current;
            return replacement;
        }
    }

    public record EffectiveFact(String jobId, String sourceNumber, int itemIndex, String categoryCode,
                                String cutoutSha256, FactValues values) {
        public EffectiveFact {
            values = values == null ? new FactValues("", "", "", "", "", "", "", "", "", "", "", List.of()) : values;
        }

        EffectiveFact normalized() {
            return new EffectiveFact(safe(jobId), safe(sourceNumber), Math.max(1, itemIndex),
                    code(categoryCode), hash(cutoutSha256), values);
        }

        EffectiveFact withValues(FactValues replacement) {
            return new EffectiveFact(jobId, sourceNumber, itemIndex, categoryCode, cutoutSha256, replacement);
        }
    }

    public record AppliedCorrection(long batchId, String batchCode, String batchStatus, long itemId,
                                    String correctionId, String itemStatus, String jobId, int itemIndex,
                                    String categoryCode, String cutoutSha256, FactValues oldValues,
                                    FactValues newValues, Set<String> trackedFields, String appliedAt) {
        public AppliedCorrection(long batchId, String batchCode, String batchStatus, long itemId,
                String correctionId, String itemStatus, String jobId, int itemIndex,
                String categoryCode, String cutoutSha256, FactValues oldValues,
                FactValues newValues, String appliedAt) {
            this(batchId, batchCode, batchStatus, itemId, correctionId, itemStatus, jobId, itemIndex,
                    categoryCode, cutoutSha256, oldValues, newValues, ALL_VALUE_FIELDS, appliedAt);
        }

        public AppliedCorrection {
            trackedFields = trackedFields == null ? Set.of() : Set.copyOf(trackedFields);
        }

        AppliedCorrection normalized() {
            return new AppliedCorrection(batchId, safe(batchCode), code(batchStatus), itemId,
                    safe(correctionId), code(itemStatus), safe(jobId), Math.max(1, itemIndex),
                    code(categoryCode), hash(cutoutSha256), oldValues, newValues, trackedFields, safe(appliedAt));
        }
    }

    public record ParsedAuditValues(FactValues oldValues, FactValues newValues, Set<String> trackedFields) {
        public ParsedAuditValues {
            trackedFields = Set.copyOf(trackedFields);
        }
    }

    public record ReplayIssue(String code, String jobId, String detail) { }

    public record ReplayReport(List<EffectiveFact> facts, List<AppliedCorrection> appliedCorrections,
                               List<ReplayIssue> issues) {
        public boolean ready() { return issues.isEmpty(); }
    }

    public static final class EffectiveFactReplayException extends RuntimeException {
        private final ReplayReport report;

        public EffectiveFactReplayException(ReplayReport report) {
            super("effective fashion fact replay failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }

        public ReplayReport report() { return report; }
    }
}
