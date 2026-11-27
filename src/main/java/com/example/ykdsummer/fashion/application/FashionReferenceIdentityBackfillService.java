package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Backfills only the stable identity of already imported public garments.
 *
 * <p>The clean dataset and the current database row must agree by cutout SHA-256,
 * item index and category before any write is allowed. Existing non-empty identity
 * values are never overwritten. This is deliberately separate from the full
 * reference importer so human-reviewed garment facts cannot be replaced by a
 * re-import during identity reconciliation.</p>
 */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class FashionReferenceIdentityBackfillService {
    private static final String BACKFILL_VERSION = "20260803-identity-v1";

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final CleanFashionDatasetAdapter cleanDataset;
    private final ObjectMapper objectMapper;

    public FashionReferenceIdentityBackfillService(JdbcTemplate jdbc, TransactionTemplate transactions,
            CleanFashionDatasetAdapter cleanDataset, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.cleanDataset = cleanDataset;
        this.objectMapper = objectMapper;
    }

    public IdentityBackfillPreflightReport preflight(Path datasetRoot) {
        CleanFashionDatasetAdapter.PreflightReport dataset = cleanDataset.preflight(datasetRoot);
        List<String> issues = new ArrayList<>();
        dataset.issues().forEach(issue -> issues.add("clean dataset " + issue.code() + " ["
                + issue.jobId() + "]: " + issue.message()));
        List<DatabaseGarment> rows = jdbc.query("""
                SELECT id, reference_look_id, item_index, category_code, cutout_status, cutout_sha256,
                    source_number, job_id, annotation_audit_json
                FROM fashion_reference_garments
                WHERE cutout_status = 'READY'
                ORDER BY id
                """, (rs, row) -> new DatabaseGarment(
                        rs.getLong("id"), rs.getLong("reference_look_id"), rs.getInt("item_index"),
                        rs.getString("category_code"), rs.getString("cutout_status"),
                        rs.getString("cutout_sha256"), rs.getString("source_number"),
                        rs.getString("job_id"), rs.getString("annotation_audit_json")));

        if (dataset.items().size() != rows.size()) {
            issues.add("DATASET_DB_COUNT_MISMATCH: clean=" + dataset.items().size() + ", database=" + rows.size());
        }

        Map<String, List<DatabaseGarment>> rowsBySha = new HashMap<>();
        Set<String> databaseShas = new HashSet<>();
        for (DatabaseGarment row : rows) {
            String sha = safe(row.cutoutSha256()).toLowerCase();
            if (sha.isBlank() || !databaseShas.add(sha)) {
                issues.add("DATABASE_DUPLICATE_OR_MISSING_SHA: garment=" + row.id());
            }
            rowsBySha.computeIfAbsent(sha, ignored -> new ArrayList<>()).add(row);
        }

        Set<String> datasetShas = new HashSet<>();
        List<IdentityPlan> plans = new ArrayList<>();
        for (CleanFashionDatasetAdapter.ResolvedAsset asset : dataset.items()) {
            String sha = safe(asset.cutoutSha256()).toLowerCase();
            if (!datasetShas.add(sha)) {
                issues.add("DATASET_DUPLICATE_SHA: job=" + asset.jobId());
                continue;
            }
            List<DatabaseGarment> matches = rowsBySha.getOrDefault(sha, List.of());
            if (matches.size() != 1) {
                issues.add("DATABASE_SHA_MATCH_NOT_UNIQUE: job=" + asset.jobId() + ", matches=" + matches.size());
                continue;
            }
            DatabaseGarment row = matches.getFirst();
            if (row.itemIndex() != asset.itemIndex()) {
                issues.add("ITEM_INDEX_MISMATCH: job=" + asset.jobId() + ", database=" + row.itemIndex());
            }
            if (!safe(row.categoryCode()).equalsIgnoreCase(asset.category())) {
                issues.add("CATEGORY_MISMATCH: job=" + asset.jobId() + ", database=" + row.categoryCode());
            }
            if (!blank(row.sourceNumber()) && !safe(row.sourceNumber()).equals(asset.sourceNumber())) {
                issues.add("SOURCE_NUMBER_CONFLICT: job=" + asset.jobId() + ", database=" + row.sourceNumber());
            }
            if (!blank(row.jobId()) && !safe(row.jobId()).equals(asset.jobId())) {
                issues.add("JOB_ID_CONFLICT: garment=" + row.id() + ", database=" + row.jobId()
                        + ", dataset=" + asset.jobId());
            }
            plans.add(new IdentityPlan(row.id(), row.referenceLookId(), row.itemIndex(), asset.jobId(),
                    asset.sourceNumber(), sha, auditJson(asset), blank(row.sourceNumber()), blank(row.jobId()),
                    row.annotationAuditJson() == null));
        }

        for (DatabaseGarment row : rows) {
            String sha = safe(row.cutoutSha256()).toLowerCase();
            if (!datasetShas.contains(sha)) {
                issues.add("DATABASE_SHA_NOT_IN_DATASET: garment=" + row.id());
            }
        }
        return new IdentityBackfillPreflightReport(dataset.datasetRoot(), dataset.items().size(), rows.size(),
                plans, issues);
    }

    public IdentityBackfillApplyReport apply(Path datasetRoot) {
        IdentityBackfillPreflightReport report = preflight(datasetRoot);
        if (!report.ready()) throw new IdentityBackfillPreflightException(report);
        int updated = transactions.execute(status -> {
            int count = 0;
            for (IdentityPlan plan : report.plans()) {
                if (!plan.needsWrite()) continue;
                int changed = jdbc.update("""
                        UPDATE fashion_reference_garments
                        SET source_number = CASE WHEN source_number = '' THEN ? ELSE source_number END,
                            job_id = CASE WHEN job_id IS NULL OR job_id = '' THEN ? ELSE job_id END,
                            annotation_audit_json = CASE WHEN annotation_audit_json IS NULL
                                THEN CAST(? AS JSON) ELSE annotation_audit_json END
                        WHERE id = ? AND cutout_sha256 = ?
                            AND (source_number = '' OR source_number = ?)
                            AND (job_id IS NULL OR job_id = '' OR job_id = ?)
                        """, plan.sourceNumber(), plan.jobId(), plan.auditJson(), plan.garmentId(),
                        plan.cutoutSha256(), plan.sourceNumber(), plan.jobId());
                if (changed != 1) {
                    throw new IllegalStateException("identity backfill row changed during update: garment="
                            + plan.garmentId());
                }
                count++;
            }
            return count;
        });
        IdentityBackfillPreflightReport verified = preflight(datasetRoot);
        if (!verified.ready() || verified.plans().stream().anyMatch(IdentityPlan::needsWrite)) {
            throw new IllegalStateException("identity backfill verification failed: " + verified.issues());
        }
        return new IdentityBackfillApplyReport(report.datasetItems(), report.databaseRows(), updated, verified);
    }

    private String auditJson(CleanFashionDatasetAdapter.ResolvedAsset asset) {
        try {
            return objectMapper.writeValueAsString(Map.of(
                    "identityVersion", BACKFILL_VERSION,
                    "identitySource", "CLEAN_DATASET",
                    "jobId", asset.jobId(),
                    "sourceNumber", asset.sourceNumber(),
                    "cutoutSha256", asset.cutoutSha256(),
                    "backfilledAt", Instant.now().toString()));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("cannot serialize identity audit", failure);
        }
    }

    private static String safe(String value) { return value == null ? "" : value.strip(); }
    private static boolean blank(String value) { return safe(value).isBlank(); }

    public record DatabaseGarment(long id, long referenceLookId, int itemIndex, String categoryCode,
                                  String cutoutStatus, String cutoutSha256, String sourceNumber, String jobId,
                                  String annotationAuditJson) { }

    public record IdentityPlan(long garmentId, long referenceLookId, int itemIndex, String jobId,
                               String sourceNumber, String cutoutSha256, String auditJson,
                               boolean sourceNumberMissing, boolean jobIdMissing, boolean auditMissing) {
        public boolean needsWrite() { return sourceNumberMissing || jobIdMissing || auditMissing; }
    }

    public record IdentityBackfillPreflightReport(Path datasetRoot, int datasetItems, int databaseRows,
                                                   List<IdentityPlan> plans, List<String> issues) {
        public IdentityBackfillPreflightReport {
            plans = plans == null ? List.of() : List.copyOf(plans);
            issues = issues == null ? List.of() : List.copyOf(issues);
        }
        public boolean ready() { return issues.isEmpty() && datasetItems == databaseRows; }
        public long pendingWrites() { return plans.stream().filter(IdentityPlan::needsWrite).count(); }
    }

    public record IdentityBackfillApplyReport(int datasetItems, int databaseRows, int rowsUpdated,
                                              IdentityBackfillPreflightReport verified) { }

    public static final class IdentityBackfillPreflightException extends RuntimeException {
        private final IdentityBackfillPreflightReport report;
        public IdentityBackfillPreflightException(IdentityBackfillPreflightReport report) {
            super("fashion reference identity backfill preflight failed: " + report.issues().size() + " issue(s)");
            this.report = report;
        }
        public IdentityBackfillPreflightReport report() { return report; }
    }
}
