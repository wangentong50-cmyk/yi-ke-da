package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository.BackfillWrite;
import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository.BatchState;
import com.example.ykdsummer.fashion.persistence.FashionReferenceFabricBackfillRepository.CurrentGarment;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Fail-closed 639-row thickness/breathability preflight and backfill boundary. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionReferenceFabricBackfillService {
    static final String MANIFEST_FILE = "metadata/穿搭图片标准化标注_纯净单品.json";
    private static final Set<String> TRACKED_FIELDS = Set.of("thicknessCode", "breathabilityCode");
    private static final Set<String> THICKNESS_CODES = Set.of("LIGHT", "MEDIUM", "HEAVY");
    private static final Set<String> BREATHABILITY_CODES = Set.of("HIGH", "MEDIUM", "LOW", "UNKNOWN");
    private final CleanFashionDatasetAdapter cleanDataset;
    private final FashionReferenceFabricBackfillRepository repository;
    private final ObjectMapper objectMapper;

    public FashionReferenceFabricBackfillService(CleanFashionDatasetAdapter cleanDataset,
            FashionReferenceFabricBackfillRepository repository, ObjectMapper objectMapper) {
        this.cleanDataset = cleanDataset;
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public PreflightReport preflight(Path datasetRoot, String batchCode) {
        return preflight(datasetRoot, null, batchCode);
    }

    public PreflightReport preflight(Path datasetRoot, Path overlayPath, String batchCode) {
        List<String> issues = new ArrayList<>();
        Path manifest = datasetRoot == null ? null : datasetRoot.resolve(MANIFEST_FILE);
        String manifestSha256 = manifestSha(manifest, issues);
        if (blank(batchCode)) issues.add("BATCH_CODE_MISSING");
        Overlay overlay = readOverlay(overlayPath, issues);
        String batchFingerprint = combinedFingerprint(manifestSha256, overlay.sha256());
        CleanFashionDatasetAdapter.PreflightReport dataset = cleanDataset.preflight(datasetRoot);
        dataset.issues().forEach(issue -> issues.add("CLEAN_DATASET_" + issue.code() + " ["
                + issue.jobId() + "]: " + issue.message()));
        List<BackfillWrite> writes = new ArrayList<>();
        Set<String> jobIds = new HashSet<>();
        if (dataset.ready()) {
            for (CleanFashionDatasetAdapter.ResolvedAsset asset : dataset.items()) {
                if (!jobIds.add(asset.jobId())) {
                    issues.add("SOURCE_JOB_ID_DUPLICATE [" + asset.jobId() + "]");
                    continue;
                }
                OverlayItem correction = overlay.items().get(asset.jobId());
                Expected expected = expected(asset, correction, issues);
                List<CurrentGarment> matches;
                try {
                    matches = repository.findByJobId(asset.jobId());
                } catch (RuntimeException failure) {
                    issues.add("DB_TARGET_LOOKUP_FAILED [" + asset.jobId() + "]: " + rootMessage(failure));
                    continue;
                }
                if (matches.isEmpty()) { issues.add("DB_TARGET_MISSING [" + asset.jobId() + "]"); continue; }
                if (matches.size() != 1) { issues.add("DB_TARGET_DUPLICATE [" + asset.jobId() + "]: " + matches.size()); continue; }
                CurrentGarment current = matches.getFirst();
                validateIdentity(expected, current, issues);
                compatible(current.thicknessCode(), expected.cleanThicknessCode(), expected.thicknessCode(),
                        "THICKNESS", expected.jobId(), issues);
                compatible(current.breathabilityCode(), expected.cleanBreathabilityCode(), expected.breathabilityCode(),
                        "BREATHABILITY", expected.jobId(), issues);
                writes.add(new BackfillWrite(current, expected.thicknessCode(), expected.breathabilityCode()));
            }
            for (String overlayJobId : overlay.items().keySet()) {
                if (!jobIds.contains(overlayJobId)) issues.add("OVERLAY_TARGET_NOT_IN_CLEAN_DATASET [" + overlayJobId + "]");
            }
        }
        boolean alreadyApplied = false;
        if (!blank(batchCode) && !blank(batchFingerprint)) {
            BatchState existing = repository.findBatch(batchCode).orElse(null);
            if (existing != null) {
                alreadyApplied = existing.manifestSha256().equalsIgnoreCase(batchFingerprint)
                        && existing.itemCount() == dataset.items().size()
                        && ("APPLIED".equals(existing.status()) || "VERIFIED".equals(existing.status()));
                if (!alreadyApplied) issues.add("BACKFILL_BATCH_CONFLICT [" + batchCode + "]");
            }
        }
        return new PreflightReport(batchCode, batchFingerprint, dataset.items().size(), writes.size(), issues,
                alreadyApplied, writes);
    }

    public ApplyReport apply(Path datasetRoot, String batchCode) {
        return apply(datasetRoot, null, batchCode);
    }

    public ApplyReport apply(Path datasetRoot, Path overlayPath, String batchCode) {
        PreflightReport report = preflight(datasetRoot, overlayPath, batchCode);
        if (!report.ready()) throw new BackfillPreflightException(report);
        if (report.alreadyApplied()) return new ApplyReport(batchCode, true, report.targetCount());
        repository.apply(batchCode, report.manifestSha256(), report.writes());
        return new ApplyReport(batchCode, false, report.targetCount());
    }

    private static Expected expected(CleanFashionDatasetAdapter.ResolvedAsset asset, OverlayItem correction,
            List<String> issues) {
        JsonNode fabric = asset.metadata().path("fabricProperties");
        String cleanThickness = code(fabric.path("thickness").asText());
        String cleanBreathability = code(fabric.path("breathability").asText());
        if (correction == null) {
            return new Expected(asset.jobId(), Math.max(1, asset.metadata().path("itemIndex").asInt(asset.itemIndex())),
                    code(asset.metadata().path("categoryCode").asText()), asset.cutoutSha256(),
                    cleanThickness, cleanBreathability, cleanThickness, cleanBreathability);
        }
        correction.validateAgainst(asset, cleanThickness, cleanBreathability, issues);
        return new Expected(asset.jobId(), asset.itemIndex(), asset.category(), asset.cutoutSha256(),
                correction.newValue("thicknessCode", cleanThickness),
                correction.newValue("breathabilityCode", cleanBreathability),
                cleanThickness, cleanBreathability);
    }
    private static void validateIdentity(Expected e, CurrentGarment c, List<String> issues) {
        if (c.itemIndex() != e.itemIndex()) issues.add("ITEM_INDEX_CONFLICT [" + e.jobId() + "]");
        if (!same(c.categoryCode(), e.categoryCode())) issues.add("CATEGORY_CONFLICT [" + e.jobId() + "]");
        if (!same(c.cutoutSha256(), e.cutoutSha256())) issues.add("CUTOUT_SHA_CONFLICT [" + e.jobId() + "]");
    }
    private static void compatible(String current, String cleanOld, String expected, String field, String jobId,
            List<String> issues) {
        if (!blank(current) && !same(current, cleanOld) && !same(current, expected)) {
            issues.add(field + "_VALUE_CONFLICT [" + jobId
                    + "]: expected=" + expected + ", actual=" + current);
        }
    }

    private Overlay readOverlay(Path overlayPath, List<String> issues) {
        if (overlayPath == null) return Overlay.empty();
        if (!Files.isRegularFile(overlayPath)) {
            issues.add("OVERLAY_MISSING: " + overlayPath);
            return Overlay.empty();
        }
        String sha256;
        try {
            sha256 = sha256(overlayPath);
            JsonNode root = objectMapper.readTree(Files.readString(overlayPath));
            if (!"APPROVED_PENDING_PREFLIGHT".equals(root.path("status").asText()))
                issues.add("OVERLAY_STATUS_INVALID: " + root.path("status").asText());
            if (!root.path("writesPerformed").isBoolean() || root.path("writesPerformed").asBoolean())
                issues.add("OVERLAY_WRITES_ALREADY_PERFORMED");
            JsonNode itemsNode = root.path("items");
            if (!itemsNode.isArray()) {
                issues.add("OVERLAY_ITEMS_MISSING");
                return new Overlay(sha256, Map.of());
            }
            int declaredCount = root.path("correctionCount").asInt(-1);
            if (declaredCount != itemsNode.size()) issues.add("OVERLAY_COUNT_MISMATCH");
            Map<String, OverlayItem> items = new HashMap<>();
            for (JsonNode node : itemsNode) {
                OverlayItem item = OverlayItem.read(node, issues);
                if (item != null && items.put(item.jobId(), item) != null)
                    issues.add("OVERLAY_DUPLICATE_JOB_ID [" + item.jobId() + "]");
            }
            return new Overlay(sha256, items);
        } catch (Exception failure) {
            issues.add("OVERLAY_READ_FAILED: " + rootMessage(failure));
            return new Overlay(sha256(overlayPath, issues), Map.of());
        }
    }

    private static String combinedFingerprint(String manifestSha256, String overlaySha256) {
        if (blank(manifestSha256)) return "";
        if (blank(overlaySha256)) return manifestSha256;
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((manifestSha256 + ":" + overlaySha256).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String sha256(Path path) throws IOException {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(path)));
        } catch (java.security.NoSuchAlgorithmException failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static String sha256(Path path, List<String> issues) {
        try { return sha256(path); }
        catch (Exception failure) { issues.add("OVERLAY_SHA256_FAILED: " + rootMessage(failure)); return ""; }
    }
    private static String manifestSha(Path manifest, List<String> issues) {
        if (manifest == null || !Files.isRegularFile(manifest)) { issues.add("MANIFEST_MISSING: " + manifest); return ""; }
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(manifest))); }
        catch (IOException failure) { issues.add("MANIFEST_READ_FAILED: " + rootMessage(failure)); return ""; }
        catch (Exception failure) { throw new IllegalStateException("SHA-256 is unavailable", failure); }
    }
    private static boolean same(String left, String right) { return safe(left).equalsIgnoreCase(safe(right)); }
    private static String code(String value) { return safe(value).toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_'); }
    private static String safe(String value) { return value == null ? "" : value.strip(); }
    private static boolean blank(String value) { return safe(value).isBlank(); }
    private static String rootMessage(Throwable failure) { Throwable c = failure; while (c.getCause() != null) c = c.getCause(); return c.getClass().getSimpleName() + ": " + c.getMessage(); }

    private record Expected(String jobId, int itemIndex, String categoryCode, String cutoutSha256,
            String thicknessCode, String breathabilityCode, String cleanThicknessCode,
            String cleanBreathabilityCode) { }

    private record Overlay(String sha256, Map<String, OverlayItem> items) {
        private static Overlay empty() { return new Overlay("", Map.of()); }
    }

    private record OverlayItem(String jobId, int itemIndex, String categoryCode, String cutoutSha256,
            Set<String> trackedFields, Map<String, String> oldValues, Map<String, String> newValues,
            String status) {
        private static OverlayItem read(JsonNode node, List<String> issues) {
            String jobId = text(node, "jobId");
            if (jobId.isBlank()) { issues.add("OVERLAY_JOB_ID_MISSING"); return null; }
            Set<String> tracked = new HashSet<>();
            JsonNode trackedNode = node.path("trackedFields");
            if (!trackedNode.isArray() || trackedNode.isEmpty()) issues.add("OVERLAY_TRACKED_FIELDS_MISSING [" + jobId + "]");
            if (trackedNode.isArray()) for (JsonNode field : trackedNode) {
                String value = field.asText("");
                if (!TRACKED_FIELDS.contains(value)) issues.add("OVERLAY_FIELD_INVALID [" + jobId + "]: " + value);
                if (!tracked.add(value)) issues.add("OVERLAY_FIELD_DUPLICATE [" + jobId + "]: " + value);
            }
            Map<String, String> oldValues = values(node.path("oldValues"));
            Map<String, String> newValues = values(node.path("newValues"));
            for (String field : tracked) {
                if (!oldValues.containsKey(field)) issues.add("OVERLAY_OLD_VALUE_MISSING [" + jobId + "]: " + field);
                if (!newValues.containsKey(field)) issues.add("OVERLAY_NEW_VALUE_MISSING [" + jobId + "]: " + field);
            }
            return new OverlayItem(jobId, node.path("itemIndex").asInt(-1), code(text(node, "categoryCode")),
                    text(node, "cutoutSha256"), tracked, oldValues, newValues, text(node, "status"));
        }

        private void validateAgainst(CleanFashionDatasetAdapter.ResolvedAsset asset, String cleanThickness,
                String cleanBreathability, List<String> issues) {
            if (itemIndex != asset.itemIndex()) issues.add("OVERLAY_ITEM_INDEX_CONFLICT [" + jobId + "]");
            if (!same(categoryCode, asset.category())) issues.add("OVERLAY_CATEGORY_CONFLICT [" + jobId + "]");
            if (!same(cutoutSha256, asset.cutoutSha256())) issues.add("OVERLAY_CUTOUT_SHA_CONFLICT [" + jobId + "]");
            if (!"APPROVED_PENDING_PREFLIGHT".equals(status)) issues.add("OVERLAY_ITEM_STATUS_INVALID [" + jobId + "]");
            validateValue("thicknessCode", cleanThickness, THICKNESS_CODES, issues);
            validateValue("breathabilityCode", cleanBreathability, BREATHABILITY_CODES, issues);
            if (trackedFields.contains("thicknessCode") && !same(oldValues.get("thicknessCode"), cleanThickness))
                issues.add("OVERLAY_OLD_VALUE_CONFLICT [" + jobId + "]: thicknessCode");
            if (trackedFields.contains("breathabilityCode") && !same(oldValues.get("breathabilityCode"), cleanBreathability))
                issues.add("OVERLAY_OLD_VALUE_CONFLICT [" + jobId + "]: breathabilityCode");
            for (String field : trackedFields) {
                String value = newValues.get(field);
                Set<String> allowed = "thicknessCode".equals(field) ? THICKNESS_CODES : BREATHABILITY_CODES;
                if (value == null || !allowed.contains(code(value))) issues.add("OVERLAY_NEW_VALUE_INVALID [" + jobId + "]: " + field);
            }
        }

        private String newValue(String field, String fallback) { return trackedFields.contains(field) ? code(newValues.get(field)) : fallback; }
        private static Map<String, String> values(JsonNode node) {
            Map<String, String> result = new HashMap<>();
            if (node.isObject()) node.fields().forEachRemaining(entry -> result.put(entry.getKey(), code(entry.getValue().asText())));
            return result;
        }
        private static void validateValue(String field, String value, Set<String> allowed, List<String> issues) {
            if (!value.isBlank() && !allowed.contains(value)) issues.add("CLEAN_VALUE_INVALID: " + field + "=" + value);
        }
    }

    private static String text(JsonNode node, String field) { return node == null ? "" : node.path(field).asText("").strip(); }
    public record PreflightReport(String batchCode, String manifestSha256, int sourceCount, int targetCount,
            List<String> issues, boolean alreadyApplied, List<BackfillWrite> writes) {
        public PreflightReport { issues = issues == null ? List.of() : List.copyOf(issues); writes = writes == null ? List.of() : List.copyOf(writes); }
        public boolean ready() { return issues.isEmpty() && sourceCount == targetCount; }
    }
    public record ApplyReport(String batchCode, boolean alreadyApplied, int targetCount) { }
    public static final class BackfillPreflightException extends RuntimeException {
        private final PreflightReport report;
        public BackfillPreflightException(PreflightReport report) { super("fashion fabric backfill preflight failed: " + report.issues().size() + " issue(s)"); this.report = report; }
        public PreflightReport report() { return report; }
    }
}
