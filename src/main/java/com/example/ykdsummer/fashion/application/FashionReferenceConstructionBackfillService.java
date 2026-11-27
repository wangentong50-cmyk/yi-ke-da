package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository;
import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository.BackfillWrite;
import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository.BatchState;
import com.example.ykdsummer.fashion.persistence.FashionReferenceConstructionBackfillRepository.CurrentGarment;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Fail-closed 639-row construction-attribute preflight and backfill boundary. */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionReferenceConstructionBackfillService {
    static final String MANIFEST_FILE = "metadata/穿搭图片标准化标注_纯净单品.json";
    private final CleanFashionDatasetAdapter cleanDataset;
    private final FashionReferenceConstructionBackfillRepository repository;

    public FashionReferenceConstructionBackfillService(CleanFashionDatasetAdapter cleanDataset,
            FashionReferenceConstructionBackfillRepository repository) {
        this.cleanDataset = cleanDataset;
        this.repository = repository;
    }

    public PreflightReport preflight(Path datasetRoot, String batchCode) {
        List<String> issues = new ArrayList<>();
        Path manifest = datasetRoot == null ? null : datasetRoot.resolve(MANIFEST_FILE);
        String manifestSha256 = manifestSha(manifest, issues);
        if (blank(batchCode)) issues.add("BATCH_CODE_MISSING");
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
                Expected expected = expected(asset);
                List<CurrentGarment> matches;
                try {
                    matches = repository.findByJobId(asset.jobId());
                } catch (RuntimeException failure) {
                    issues.add("DB_TARGET_LOOKUP_FAILED [" + asset.jobId() + "]: " + rootMessage(failure));
                    continue;
                }
                if (matches.isEmpty()) {
                    issues.add("DB_TARGET_MISSING [" + asset.jobId() + "]");
                    continue;
                }
                if (matches.size() != 1) {
                    issues.add("DB_TARGET_DUPLICATE [" + asset.jobId() + "]: " + matches.size());
                    continue;
                }
                CurrentGarment current = matches.getFirst();
                validateIdentity(expected, current, issues);
                validateCurrentValues(expected, current, issues);
                writes.add(new BackfillWrite(current, expected.sleeveCode(), expected.collarCode(),
                        expected.closureCode(), expected.legShapeCode()));
            }
        }
        boolean alreadyApplied = false;
        if (!blank(batchCode) && !blank(manifestSha256)) {
            BatchState existing = repository.findBatch(batchCode).orElse(null);
            if (existing != null) {
                alreadyApplied = existing.manifestSha256().equalsIgnoreCase(manifestSha256)
                        && existing.itemCount() == dataset.items().size()
                        && ("APPLIED".equals(existing.status()) || "VERIFIED".equals(existing.status()));
                if (!alreadyApplied) issues.add("BACKFILL_BATCH_CONFLICT [" + batchCode + "]");
            }
        }
        return new PreflightReport(batchCode, manifestSha256, dataset.items().size(), writes.size(),
                issues, alreadyApplied, writes);
    }

    public ApplyReport apply(Path datasetRoot, String batchCode) {
        PreflightReport report = preflight(datasetRoot, batchCode);
        if (!report.ready()) throw new BackfillPreflightException(report);
        if (report.alreadyApplied()) return new ApplyReport(batchCode, true, report.targetCount());
        repository.apply(batchCode, report.manifestSha256(), report.writes());
        return new ApplyReport(batchCode, false, report.targetCount());
    }

    private static Expected expected(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        JsonNode metadata = asset.metadata();
        JsonNode construction = metadata.path("constructionDetails");
        return new Expected(asset.jobId(), Math.max(1, metadata.path("itemIndex").asInt(asset.itemIndex())),
                code(metadata.path("categoryCode").asText()), asset.cutoutSha256(),
                code(construction.path("sleeve").asText()), code(construction.path("collar").asText()),
                code(construction.path("closure").asText()), code(construction.path("legShape").asText()));
    }

    private static void validateIdentity(Expected expected, CurrentGarment current, List<String> issues) {
        if (current.itemIndex() != expected.itemIndex()) issues.add("ITEM_INDEX_CONFLICT [" + expected.jobId() + "]");
        if (!same(current.categoryCode(), expected.categoryCode())) issues.add("CATEGORY_CONFLICT [" + expected.jobId() + "]");
        if (!same(current.cutoutSha256(), expected.cutoutSha256())) issues.add("CUTOUT_SHA_CONFLICT [" + expected.jobId() + "]");
    }

    private static void validateCurrentValues(Expected expected, CurrentGarment current, List<String> issues) {
        compatible(current.sleeveCode(), expected.sleeveCode(), "SLEEVE", expected.jobId(), issues);
        compatible(current.collarCode(), expected.collarCode(), "COLLAR", expected.jobId(), issues);
        compatible(current.closureCode(), expected.closureCode(), "CLOSURE", expected.jobId(), issues);
        compatible(current.legShapeCode(), expected.legShapeCode(), "LEG_SHAPE", expected.jobId(), issues);
    }

    private static void compatible(String current, String expected, String field, String jobId, List<String> issues) {
        if (!blank(current) && !same(current, expected)) issues.add(field + "_VALUE_CONFLICT [" + jobId
                + "]: expected=" + expected + ", actual=" + current);
    }

    private static String manifestSha(Path manifest, List<String> issues) {
        if (manifest == null || !Files.isRegularFile(manifest)) {
            issues.add("MANIFEST_MISSING: " + manifest);
            return "";
        }
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(Files.readAllBytes(manifest)));
        } catch (IOException failure) {
            issues.add("MANIFEST_READ_FAILED: " + rootMessage(failure));
            return "";
        } catch (Exception failure) {
            throw new IllegalStateException("SHA-256 is unavailable", failure);
        }
    }

    private static boolean same(String left, String right) { return safe(left).equalsIgnoreCase(safe(right)); }
    private static String code(String value) {
        return safe(value).toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
    }
    private static String safe(String value) { return value == null ? "" : value.strip(); }
    private static boolean blank(String value) { return safe(value).isBlank(); }
    private static String rootMessage(Throwable failure) {
        Throwable current = failure;
        while (current.getCause() != null) current = current.getCause();
        return current.getClass().getSimpleName() + ": " + current.getMessage();
    }

    private record Expected(String jobId, int itemIndex, String categoryCode, String cutoutSha256,
            String sleeveCode, String collarCode, String closureCode, String legShapeCode) { }

    public record PreflightReport(String batchCode, String manifestSha256, int sourceCount, int targetCount,
            List<String> issues, boolean alreadyApplied, List<BackfillWrite> writes) {
        public PreflightReport {
            issues = issues == null ? List.of() : List.copyOf(issues);
            writes = writes == null ? List.of() : List.copyOf(writes);
        }
        public boolean ready() { return issues.isEmpty() && sourceCount == targetCount; }
    }
    public record ApplyReport(String batchCode, boolean alreadyApplied, int targetCount) { }
    public static final class BackfillPreflightException extends RuntimeException {
        private final PreflightReport report;
        public BackfillPreflightException(PreflightReport report) {
            super("fashion construction backfill preflight failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }
        public PreflightReport report() { return report; }
    }
}
