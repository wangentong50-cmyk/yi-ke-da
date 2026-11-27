package com.example.ykdsummer.fashion.persistence;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL implementation with identity and old-value guards inside one transaction. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionReferenceConstructionBackfillRepository
        implements FashionReferenceConstructionBackfillRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcFashionReferenceConstructionBackfillRepository(JdbcTemplate jdbc,
            TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public Optional<BatchState> findBatch(String batchCode) {
        return jdbc.query("""
                SELECT manifest_sha256, item_count, status
                FROM fashion_reference_attribute_backfill_batches
                WHERE batch_code = ?
                """, (rs, row) -> new BatchState(rs.getString("manifest_sha256"),
                        rs.getInt("item_count"), rs.getString("status")), batchCode).stream().findFirst();
    }

    @Override
    public List<CurrentGarment> findByJobId(String jobId) {
        return jdbc.query("""
                SELECT id, job_id, item_index, category_code, cutout_sha256,
                       sleeve_code, collar_code, closure_code, leg_shape_code
                FROM fashion_reference_garments
                WHERE job_id = ?
                """, (rs, row) -> new CurrentGarment(rs.getLong("id"), rs.getString("job_id"),
                        rs.getInt("item_index"), rs.getString("category_code"),
                        rs.getString("cutout_sha256"), rs.getString("sleeve_code"),
                        rs.getString("collar_code"), rs.getString("closure_code"),
                        rs.getString("leg_shape_code")), jobId);
    }

    @Override
    public void apply(String batchCode, String manifestSha256, List<BackfillWrite> writes) {
        transactions.executeWithoutResult(status -> {
            Optional<BatchState> existing = findBatch(batchCode);
            if (existing.isPresent()) {
                BatchState batch = existing.orElseThrow();
                if (sameHash(batch.manifestSha256(), manifestSha256)
                        && ("APPLIED".equals(batch.status()) || "VERIFIED".equals(batch.status()))) return;
                throw new IllegalStateException("construction backfill batch already exists: " + batchCode);
            }
            jdbc.update("""
                    INSERT INTO fashion_reference_attribute_backfill_batches(
                        batch_code, manifest_sha256, item_count, status)
                    VALUES (?, ?, ?, 'APPLYING')
                    """, batchCode, hash(manifestSha256), writes.size());
            for (BackfillWrite write : writes) applyOne(write);
            int verified = 0;
            for (BackfillWrite write : writes) {
                verified += jdbc.queryForObject("""
                        SELECT COUNT(*) FROM fashion_reference_garments
                        WHERE id = ? AND sleeve_code = ? AND collar_code = ?
                          AND closure_code = ? AND leg_shape_code = ?
                        """, Integer.class, write.current().garmentId(), code(write.sleeveCode()),
                        code(write.collarCode()), code(write.closureCode()), code(write.legShapeCode()));
            }
            if (verified != writes.size()) {
                throw new IllegalStateException("construction backfill verification mismatch: "
                        + verified + "/" + writes.size());
            }
            jdbc.update("""
                    UPDATE fashion_reference_attribute_backfill_batches
                    SET status = 'VERIFIED', applied_at = CURRENT_TIMESTAMP
                    WHERE batch_code = ? AND manifest_sha256 = ? AND status = 'APPLYING'
                    """, batchCode, hash(manifestSha256));
        });
    }

    private void applyOne(BackfillWrite write) {
        CurrentGarment current = write.current();
        int updated = jdbc.update("""
                UPDATE fashion_reference_garments
                SET sleeve_code = ?, collar_code = ?, closure_code = ?, leg_shape_code = ?,
                    updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND job_id = ? AND item_index = ? AND category_code = ? AND cutout_sha256 = ?
                  AND sleeve_code = ? AND collar_code = ? AND closure_code = ? AND leg_shape_code = ?
                """, code(write.sleeveCode()), code(write.collarCode()), code(write.closureCode()),
                code(write.legShapeCode()), current.garmentId(), current.jobId(), current.itemIndex(),
                code(current.categoryCode()), hash(current.cutoutSha256()), code(current.sleeveCode()),
                code(current.collarCode()), code(current.closureCode()), code(current.legShapeCode()));
        if (updated != 1) {
            throw new IllegalStateException("construction attributes changed after preflight: " + current.jobId());
        }
    }

    private static boolean sameHash(String left, String right) {
        return left != null && right != null && left.equalsIgnoreCase(right);
    }
    private static String hash(String value) {
        String normalized = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("sha256 is required");
        return normalized;
    }
    private static String code(String value) {
        String normalized = value == null ? "" : value.strip().toUpperCase(Locale.ROOT)
                .replace(' ', '_').replace('-', '_');
        if (!normalized.matches("[A-Z0-9_]*")) throw new IllegalArgumentException("invalid attribute code");
        return normalized;
    }
}
