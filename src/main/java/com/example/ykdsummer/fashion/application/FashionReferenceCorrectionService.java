package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionBatch;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionTarget;
import com.example.ykdsummer.fashion.persistence.FashionReferenceCorrectionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Fail-closed application boundary for human-approved public reference corrections.
 *
 * <p>The clean export, the manifest and the current DB row must all agree before
 * the repository is allowed to write anything. Medium-confidence items are
 * rejected by the approval gate and remain outside the database.</p>
 */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionReferenceCorrectionService {
    private final FashionReferenceCorrectionRepository repository;
    private final CleanFashionDatasetAdapter cleanDataset;
    private final ObjectMapper objectMapper;

    @Autowired
    public FashionReferenceCorrectionService(FashionReferenceCorrectionRepository repository,
            CleanFashionDatasetAdapter cleanDataset, ObjectMapper objectMapper) {
        this.repository = repository;
        this.cleanDataset = cleanDataset;
        this.objectMapper = objectMapper;
    }

    public CorrectionPreflightReport preflight(Path manifestFile, Path datasetRoot) {
        FashionReferenceCorrectionBatch batch = readManifest(manifestFile);
        if (repository.findBatchStatus(batch.batchCode(), batch.manifestSha256())
                .filter(status -> "APPLIED".equals(status) || "VERIFIED".equals(status)).isPresent()) {
            return new CorrectionPreflightReport(batch, List.of(), List.of(), true);
        }
        List<String> issues = new ArrayList<>();
        validateManifest(batch, issues);
        CleanFashionDatasetAdapter.PreflightReport datasetReport = cleanDataset.preflight(datasetRoot);
        datasetReport.issues().forEach(issue -> issues.add("clean dataset " + issue.code() + " ["
                + issue.jobId() + "]: " + issue.message()));
        List<FashionReferenceCorrectionTarget> targets = new ArrayList<>();
        if (datasetReport.ready()) {
            for (FashionReferenceCorrectionItem item : batch.items()) {
                CleanFashionDatasetAdapter.ResolvedAsset asset = datasetReport.items().stream()
                        .filter(value -> value.jobId().equals(item.jobId())).findFirst().orElse(null);
                validateCleanItem(item, asset, issues);
                try {
                    FashionReferenceCorrectionTarget target = repository.findTarget(item).orElse(null);
                    if (target == null) {
                        issues.add("DB_TARGET_MISSING [" + item.correctionId() + "]: " + item.jobId());
                    } else {
                        validateDbTarget(item, target, issues);
                        targets.add(target);
                    }
                } catch (RuntimeException failure) {
                    issues.add("DB_TARGET_LOOKUP_FAILED [" + item.correctionId() + "]: " + rootMessage(failure));
                }
            }
        }
        return new CorrectionPreflightReport(batch, targets, issues, false);
    }

    public CorrectionApplyReport apply(Path manifestFile, Path datasetRoot) {
        CorrectionPreflightReport report = preflight(manifestFile, datasetRoot);
        if (!report.ready()) throw new CorrectionPreflightException(report);
        if (report.alreadyApplied()) return new CorrectionApplyReport(report.batch().batchCode(), true, report.targets().size());
        repository.apply(report.batch(), report.targets());
        return new CorrectionApplyReport(report.batch().batchCode(), false, report.targets().size());
    }

    private FashionReferenceCorrectionBatch readManifest(Path manifestFile) {
        if (manifestFile == null || !Files.isRegularFile(manifestFile)) {
            throw new IllegalArgumentException("correction manifest is missing: " + manifestFile);
        }
        try {
            byte[] bytes = Files.readAllBytes(manifestFile);
            JsonNode root = objectMapper.readTree(bytes);
            if (root == null || !root.isObject()) throw new IllegalArgumentException("correction manifest must be an object");
            List<FashionReferenceCorrectionItem> items = new ArrayList<>();
            JsonNode itemNodes = root.path("items");
            if (itemNodes.isArray()) itemNodes.forEach(node -> items.add(item(node)));
            return new FashionReferenceCorrectionBatch(text(root, "batchId"), text(root, "status"),
                    text(root, "sourceFile"), text(root, "sourceSheet"), text(root, "sourceRange"),
                    sha256(bytes), items);
        } catch (IOException failure) {
            throw new IllegalArgumentException("cannot read correction manifest: " + manifestFile, failure);
        }
    }

    private FashionReferenceCorrectionItem item(JsonNode node) {
        return new FashionReferenceCorrectionItem(
                text(node, "correctionId"), text(node, "reviewId"), text(node, "jobId"),
                Math.max(1, node.path("itemIndex").asInt(1)), text(node, "categoryCode"),
                text(node, "cutoutSha256"), text(node, "oldDisplayName"), text(node, "newDisplayName"),
                text(node, "oldSubCategoryCode"), text(node, "newSubCategoryCode"),
                text(node, "oldColorPrimary"), text(node, "newColorPrimary"),
                text(node, "oldFitCode"), text(node, "newFitCode"),
                text(node, "oldPatternCode"), text(node, "newPatternCode"),
                text(node, "oldSilhouetteCode"), text(node, "newSilhouetteCode"),
                text(node, "oldLengthCode"), text(node, "newLengthCode"),
                text(node, "oldSleeveCode"), text(node, "newSleeveCode"),
                text(node, "oldCollarCode"), text(node, "newCollarCode"),
                text(node, "oldClosureCode"), text(node, "newClosureCode"),
                text(node, "oldLegShapeCode"), text(node, "newLegShapeCode"),
                strings(node.path("oldMaterialTags")), strings(node.path("newMaterialTags")),
                text(node, "confidence"), text(node, "evidence"), text(node, "status"),
                optionalText(node, "cleanOldDisplayName"), optionalText(node, "cleanOldSubCategoryCode"),
                optionalText(node, "cleanOldColorPrimary"), optionalText(node, "cleanOldFitCode"),
                optionalText(node, "cleanOldPatternCode"), optionalText(node, "cleanOldSilhouetteCode"),
                optionalText(node, "cleanOldLengthCode"), optionalText(node, "cleanOldSleeveCode"),
                optionalText(node, "cleanOldCollarCode"), optionalText(node, "cleanOldClosureCode"),
                optionalText(node, "cleanOldLegShapeCode"), optionalStrings(node, "cleanOldMaterialTags"));
    }

    private void validateManifest(FashionReferenceCorrectionBatch batch, List<String> issues) {
        if (blank(batch.batchCode())) issues.add("MANIFEST_BATCH_ID_MISSING");
        if (!"APPROVED".equals(normalizeStatus(batch.status()))) issues.add("MANIFEST_NOT_APPROVED");
        if (batch.items().isEmpty()) issues.add("MANIFEST_ITEMS_EMPTY");
        Set<String> correctionIds = new HashSet<>();
        Set<String> jobIds = new HashSet<>();
        Set<String> shas = new HashSet<>();
        for (FashionReferenceCorrectionItem item : batch.items()) {
            if (blank(item.correctionId()) || !correctionIds.add(item.correctionId())) issues.add("DUPLICATE_OR_MISSING_CORRECTION_ID: " + item.correctionId());
            if (blank(item.jobId()) || !jobIds.add(item.jobId())) issues.add("DUPLICATE_OR_MISSING_JOB_ID: " + item.jobId());
            if (blank(item.cutoutSha256()) || !shas.add(item.cutoutSha256().toLowerCase(Locale.ROOT))) issues.add("DUPLICATE_OR_MISSING_CUTOUT_SHA: " + item.correctionId());
            if (!"APPROVED".equals(normalizeStatus(item.status()))) issues.add("ITEM_NOT_APPROVED: " + item.correctionId());
            if (!isHighConfidence(item.confidence())) issues.add("ITEM_NOT_HIGH_CONFIDENCE: " + item.correctionId());
            if (blank(item.categoryCode())
                    || !Set.of("TOP", "BOTTOM", "OUTERWEAR").contains(item.categoryCode().toUpperCase(Locale.ROOT))) {
                issues.add("ITEM_CATEGORY_NOT_SUPPORTED: " + item.correctionId());
            }
            if (!hasCorrection(item)) issues.add("ITEM_CORRECTION_FIELDS_EMPTY: " + item.correctionId());
            if (!blank(item.newColorPrimary()) && blank(item.oldColorPrimary())) issues.add("COLOR_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newFitCode()) && blank(item.oldFitCode())) issues.add("FIT_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newPatternCode()) && blank(item.oldPatternCode())) issues.add("PATTERN_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newSilhouetteCode()) && blank(item.oldSilhouetteCode())) issues.add("SILHOUETTE_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newLengthCode()) && blank(item.oldLengthCode())) issues.add("LENGTH_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newSleeveCode()) && blank(item.oldSleeveCode())) issues.add("SLEEVE_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newCollarCode()) && blank(item.oldCollarCode())) issues.add("COLLAR_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newClosureCode()) && blank(item.oldClosureCode())) issues.add("CLOSURE_OLD_VALUE_MISSING: " + item.correctionId());
            if (!blank(item.newLegShapeCode()) && blank(item.oldLegShapeCode())) issues.add("LEG_SHAPE_OLD_VALUE_MISSING: " + item.correctionId());
        }
    }

    private void validateCleanItem(FashionReferenceCorrectionItem expected,
            CleanFashionDatasetAdapter.ResolvedAsset asset, List<String> issues) {
        if (asset == null) {
            issues.add("CLEAN_ITEM_MISSING [" + expected.correctionId() + "]: " + expected.jobId());
            return;
        }
        if (!asset.cutoutSha256().equalsIgnoreCase(expected.cutoutSha256())) {
            issues.add("MANIFEST_CUTOUT_SHA_MISMATCH [" + expected.correctionId() + "]");
        }
        JsonNode metadata = asset.metadata();
        compare(expected, text(metadata, "categoryCode"), expected.categoryCode(), "CATEGORY", issues);
        compare(expected, text(metadata, "subCategoryCode"), expected.cleanOldSubCategoryCode(), "SUBCATEGORY", issues);
        compareOptional(expected, text(metadata, "displayName"), expected.cleanOldDisplayName(), "DISPLAY_NAME", issues);
        compareOptional(expected, text(metadata.path("colors"), "primaryCode"), expected.cleanOldColorPrimary(), "COLOR", issues);
        compareOptional(expected, text(metadata, "fitCode"), expected.cleanOldFitCode(), "FIT", issues);
        compareOptional(expected, text(metadata, "patternCode"), expected.cleanOldPatternCode(), "PATTERN", issues);
        compareOptional(expected, text(metadata, "silhouetteCode"), expected.cleanOldSilhouetteCode(), "SILHOUETTE", issues);
        compareOptional(expected, text(metadata, "lengthCode"), expected.cleanOldLengthCode(), "LENGTH", issues);
        JsonNode construction = metadata.path("constructionDetails");
        compareOptional(expected, text(construction, "sleeve"), expected.cleanOldSleeveCode(), "SLEEVE", issues);
        compareOptional(expected, text(construction, "collar"), expected.cleanOldCollarCode(), "COLLAR", issues);
        compareOptional(expected, text(construction, "closure"), expected.cleanOldClosureCode(), "CLOSURE", issues);
        compareOptional(expected, text(construction, "legShape"), expected.cleanOldLegShapeCode(), "LEG_SHAPE", issues);
        if (!expected.cleanOldMaterialTags().isEmpty()
                && !new HashSet<>(strings(metadata.path("materialCodes"))).equals(new HashSet<>(expected.cleanOldMaterialTags()))) {
            issues.add("CLEAN_MATERIAL_MISMATCH [" + expected.correctionId() + "]");
        }
    }

    private void validateDbTarget(FashionReferenceCorrectionItem expected,
            FashionReferenceCorrectionTarget target, List<String> issues) {
        compare(expected, target.categoryCode(), expected.categoryCode(), "DB_CATEGORY", issues);
        compare(expected, target.subCategoryCode(), expected.oldSubCategoryCode(), "DB_SUBCATEGORY", issues);
        compareOptional(expected, target.displayName(), expected.oldDisplayName(), "DB_DISPLAY_NAME", issues);
        compareOptional(expected, target.colorPrimary(), expected.oldColorPrimary(), "DB_COLOR", issues);
        compareOptional(expected, target.fitCode(), expected.oldFitCode(), "DB_FIT", issues);
        compareOptional(expected, target.patternCode(), expected.oldPatternCode(), "DB_PATTERN", issues);
        compareOptional(expected, target.silhouetteCode(), expected.oldSilhouetteCode(), "DB_SILHOUETTE", issues);
        compareOptional(expected, target.lengthCode(), expected.oldLengthCode(), "DB_LENGTH", issues);
        compareOptional(expected, target.sleeveCode(), expected.oldSleeveCode(), "DB_SLEEVE", issues);
        compareOptional(expected, target.collarCode(), expected.oldCollarCode(), "DB_COLLAR", issues);
        compareOptional(expected, target.closureCode(), expected.oldClosureCode(), "DB_CLOSURE", issues);
        compareOptional(expected, target.legShapeCode(), expected.oldLegShapeCode(), "DB_LEG_SHAPE", issues);
        if (!expected.oldMaterialTags().isEmpty()
                && !new HashSet<>(target.materialTags()).equals(new HashSet<>(expected.oldMaterialTags()))) {
            issues.add("DB_MATERIAL_MISMATCH [" + expected.correctionId() + "]");
        }
    }

    private static void compare(FashionReferenceCorrectionItem item, String actual, String expected,
            String field, List<String> issues) {
        if (!safe(actual).equalsIgnoreCase(safe(expected))) issues.add(field + "_MISMATCH [" + item.correctionId()
                + "]: expected=" + expected + ", actual=" + actual);
    }
    private static void compareOptional(FashionReferenceCorrectionItem item, String actual, String expected,
            String field, List<String> issues) {
        if (!blank(expected)) compare(item, actual, expected, field, issues);
    }

    private static boolean isHighConfidence(String value) {
        String normalized = normalizeStatus(value);
        return "HIGH".equals(normalized) || "高".equals(normalized);
    }
    private static boolean hasCorrection(FashionReferenceCorrectionItem item) {
        return !blank(item.newDisplayName()) || !blank(item.newSubCategoryCode())
                || !blank(item.newColorPrimary()) || !blank(item.newFitCode())
                || !blank(item.newPatternCode()) || !blank(item.newSilhouetteCode())
                || !blank(item.newLengthCode()) || !blank(item.newSleeveCode())
                || !blank(item.newCollarCode()) || !blank(item.newClosureCode())
                || !blank(item.newLegShapeCode()) || !item.newMaterialTags().isEmpty();
    }
    private static String normalizeStatus(String value) { return safe(value).toUpperCase(Locale.ROOT); }
    private static List<String> strings(JsonNode node) {
        if (node == null || !node.isArray()) return List.of();
        List<String> result = new ArrayList<>();
        node.forEach(value -> { if (value.isTextual() && !value.asText().isBlank()) result.add(value.asText()); });
        return List.copyOf(result);
    }
    private static List<String> optionalStrings(JsonNode node, String field) {
        return node != null && node.has(field) ? strings(node.get(field)) : null;
    }
    private static String optionalText(JsonNode node, String field) {
        return node != null && node.has(field) ? text(node, field) : null;
    }
    private static String text(JsonNode node, String field) { return node == null ? "" : text(node.get(field)); }
    private static String text(JsonNode node) { return node == null || node.isNull() ? "" : node.asText("").strip(); }
    private static String safe(String value) { return value == null ? "" : value.strip(); }
    private static boolean blank(String value) { return safe(value).isBlank(); }
    private static String rootMessage(Throwable failure) { Throwable current = failure; while (current.getCause() != null) current = current.getCause(); return current.getClass().getSimpleName() + ": " + current.getMessage(); }
    private static String sha256(byte[] bytes) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception failure) { throw new IllegalStateException("SHA-256 is unavailable", failure); }
    }

    public record CorrectionPreflightReport(FashionReferenceCorrectionBatch batch,
            List<FashionReferenceCorrectionTarget> targets, List<String> issues, boolean alreadyApplied) {
        public CorrectionPreflightReport {
            targets = targets == null ? List.of() : List.copyOf(targets);
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
        public boolean ready() { return issues.isEmpty(); }
    }
    public record CorrectionApplyReport(String batchCode, boolean alreadyApplied, int targetCount) { }
    public static final class CorrectionPreflightException extends RuntimeException {
        private final CorrectionPreflightReport report;
        public CorrectionPreflightException(CorrectionPreflightReport report) {
            super("fashion reference correction preflight failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }
        public CorrectionPreflightReport report() { return report; }
    }
}
