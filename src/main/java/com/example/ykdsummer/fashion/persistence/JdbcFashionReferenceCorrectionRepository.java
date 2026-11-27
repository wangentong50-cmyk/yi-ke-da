package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionBatch;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionItem;
import com.example.ykdsummer.fashion.domain.FashionReferenceCorrectionTarget;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL implementation that rechecks old values inside the write transaction. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionReferenceCorrectionRepository implements FashionReferenceCorrectionRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;

    public JdbcFashionReferenceCorrectionRepository(JdbcTemplate jdbc, TransactionTemplate transactions,
            ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.objectMapper = objectMapper;
    }

    @Override
    public Optional<String> findBatchStatus(String batchCode, String manifestSha256) {
        return jdbc.query("SELECT status FROM fashion_reference_correction_batches "
                        + "WHERE batch_code = ? AND manifest_sha256 = ?",
                (rs, row) -> rs.getString("status"), batchCode, manifestSha256).stream().findFirst();
    }

    @Override
    public Optional<FashionReferenceCorrectionTarget> findTarget(FashionReferenceCorrectionItem item) {
        List<FashionReferenceCorrectionTarget> targets = jdbc.query("""
                SELECT g.id AS garment_id, g.reference_look_id, l.reference_code, g.item_index,
                    g.category_code, g.cutout_sha256, g.display_name, g.sub_category_code,
                    g.color_primary, g.fit_code, g.pattern_code, g.silhouette_code, g.length_code,
                    g.sleeve_code, g.collar_code, g.closure_code, g.leg_shape_code,
                    g.material_tags_json, g.attributes_json
                FROM fashion_reference_garments g
                JOIN fashion_reference_looks l ON l.id = g.reference_look_id
                WHERE g.cutout_sha256 = ? AND g.item_index = ? AND g.category_code = ?
                """, (rs, row) -> new FashionReferenceCorrectionTarget(
                        item.correctionId(), rs.getLong("reference_look_id"), rs.getLong("garment_id"),
                        rs.getString("reference_code"), rs.getInt("item_index"), rs.getString("category_code"),
                        rs.getString("cutout_sha256"), rs.getString("display_name"),
                        rs.getString("sub_category_code"), rs.getString("color_primary"),
                        rs.getString("fit_code"), rs.getString("pattern_code"),
                        rs.getString("silhouette_code"), rs.getString("length_code"),
                        rs.getString("sleeve_code"), rs.getString("collar_code"),
                        rs.getString("closure_code"), rs.getString("leg_shape_code"),
                        stringList(rs.getString("material_tags_json")), rs.getString("attributes_json")),
                hash(item.cutoutSha256()), Math.max(1, item.itemIndex()), code(item.categoryCode(), "UNKNOWN"));
        if (targets.size() > 1) throw new IllegalStateException("correction target is not unique: " + item.correctionId());
        return targets.stream().findFirst();
    }

    @Override
    public void apply(FashionReferenceCorrectionBatch batch, List<FashionReferenceCorrectionTarget> targets) {
        if (batch == null || targets == null || targets.size() != batch.items().size()) {
            throw new IllegalArgumentException("correction targets do not match manifest");
        }
        transactions.executeWithoutResult(status -> {
            Long batchId = jdbc.query("SELECT id FROM fashion_reference_correction_batches "
                            + "WHERE batch_code = ? AND manifest_sha256 = ?",
                    (rs, row) -> rs.getLong("id"), batch.batchCode(), hash(batch.manifestSha256()))
                    .stream().findFirst().orElse(null);
            if (batchId != null) {
                String existing = jdbc.queryForObject("SELECT status FROM fashion_reference_correction_batches WHERE id = ?",
                        String.class, batchId);
                if ("APPLIED".equals(existing) || "VERIFIED".equals(existing)) return;
                throw new IllegalStateException("correction batch already exists with status " + existing);
            }
            jdbc.update("""
                    INSERT INTO fashion_reference_correction_batches(
                        batch_code, source_file, source_sheet, source_range, manifest_sha256, status)
                    VALUES (?, ?, ?, ?, ?, 'APPLYING')
                    """, text(batch.batchCode(), 160), text(batch.sourceFile(), 1024), text(batch.sourceSheet(), 128),
                    text(batch.sourceRange(), 64), hash(batch.manifestSha256()));
            long newBatchId = jdbc.queryForObject("SELECT id FROM fashion_reference_correction_batches WHERE batch_code = ?",
                    Long.class, text(batch.batchCode(), 160));
            for (FashionReferenceCorrectionItem item : batch.items()) {
                FashionReferenceCorrectionTarget target = targets.stream()
                        .filter(value -> value.correctionId().equals(item.correctionId())).findFirst()
                        .orElseThrow(() -> new IllegalArgumentException("missing target: " + item.correctionId()));
                applyOne(newBatchId, batch, item, target);
            }
            jdbc.update("UPDATE fashion_reference_correction_batches SET status = 'APPLIED', applied_at = CURRENT_TIMESTAMP "
                    + "WHERE id = ?", newBatchId);
        });
    }

    private void applyOne(long batchId, FashionReferenceCorrectionBatch batch,
            FashionReferenceCorrectionItem item, FashionReferenceCorrectionTarget target) {
        String newDisplayName = blank(item.newDisplayName()) ? target.displayName() : item.newDisplayName();
        String newSubCategory = blank(item.newSubCategoryCode()) ? target.subCategoryCode() : item.newSubCategoryCode();
        String newColor = blank(item.newColorPrimary()) ? target.colorPrimary() : item.newColorPrimary();
        String newFit = blank(item.newFitCode()) ? target.fitCode() : item.newFitCode();
        String newPattern = blank(item.newPatternCode()) ? target.patternCode() : item.newPatternCode();
        String newSilhouette = blank(item.newSilhouetteCode()) ? target.silhouetteCode() : item.newSilhouetteCode();
        String newLength = blank(item.newLengthCode()) ? target.lengthCode() : item.newLengthCode();
        String newSleeve = blank(item.newSleeveCode()) ? target.sleeveCode() : item.newSleeveCode();
        String newCollar = blank(item.newCollarCode()) ? target.collarCode() : item.newCollarCode();
        String newClosure = blank(item.newClosureCode()) ? target.closureCode() : item.newClosureCode();
        String newLegShape = blank(item.newLegShapeCode()) ? target.legShapeCode() : item.newLegShapeCode();
        List<String> newMaterials = item.newMaterialTags().isEmpty() ? target.materialTags() : item.newMaterialTags();
        // A visual-review manifest may omit material tags when material was not part of the approved change.
        // Reuse the preflight-resolved DB value for the optimistic guard instead of comparing against [];
        // SHA, identity and all scalar old values remain mandatory protections in this UPDATE.
        List<String> oldMaterials = item.oldMaterialTags().isEmpty() ? target.materialTags() : item.oldMaterialTags();
        String oldMaterialsJson = jsonArray(oldMaterials);
        String newMaterialsJson = jsonArray(newMaterials);
        String attributes = correctedAttributes(target.attributesJson(), batch.batchCode(), item,
                newDisplayName, newSubCategory, newColor, newFit, newPattern, newSilhouette, newLength,
                newSleeve, newCollar, newClosure, newLegShape, newMaterials);
        int updated = jdbc.update("""
                UPDATE fashion_reference_garments
                SET display_name = ?, sub_category_code = ?, color_primary = ?, fit_code = ?, pattern_code = ?,
                    silhouette_code = ?, length_code = ?, sleeve_code = ?, collar_code = ?, closure_code = ?,
                    leg_shape_code = ?, material_tags_json = ?,
                    attributes_json = ?, updated_at = CURRENT_TIMESTAMP
                WHERE id = ? AND reference_look_id = ? AND item_index = ? AND category_code = ?
                    AND cutout_sha256 = ? AND display_name = ? AND sub_category_code = ?
                    AND color_primary = ? AND fit_code = ? AND pattern_code = ?
                    AND silhouette_code = ? AND length_code = ? AND sleeve_code = ? AND collar_code = ?
                    AND closure_code = ? AND leg_shape_code = ?
                    AND JSON_CONTAINS(material_tags_json, CAST(? AS JSON))
                    AND JSON_CONTAINS(CAST(? AS JSON), material_tags_json)
                """, text(newDisplayName, 128), code(newSubCategory, "UNKNOWN"), code(newColor, ""),
                code(newFit, ""), code(newPattern, ""), code(newSilhouette, ""), code(newLength, ""),
                code(newSleeve, ""), code(newCollar, ""), code(newClosure, ""), code(newLegShape, ""),
                newMaterialsJson, attributes, target.garmentId(), target.referenceLookId(), Math.max(1, item.itemIndex()),
                code(item.categoryCode(), "UNKNOWN"), hash(item.cutoutSha256()), text(target.displayName(), 128),
                code(item.oldSubCategoryCode(), target.subCategoryCode()), code(item.oldColorPrimary(), target.colorPrimary()),
                code(item.oldFitCode(), target.fitCode()), code(item.oldPatternCode(), target.patternCode()),
                code(item.oldSilhouetteCode(), target.silhouetteCode()), code(item.oldLengthCode(), target.lengthCode()),
                code(item.oldSleeveCode(), target.sleeveCode()), code(item.oldCollarCode(), target.collarCode()),
                code(item.oldClosureCode(), target.closureCode()), code(item.oldLegShapeCode(), target.legShapeCode()),
                oldMaterialsJson,
                oldMaterialsJson);
        if (updated != 1) throw new IllegalStateException("old values changed before correction: " + item.correctionId());
        jdbc.update("""
                INSERT INTO fashion_reference_correction_items(
                    batch_id, correction_id, review_id, job_id, reference_look_id, garment_id, item_index,
                    category_code, cutout_sha256, old_values_json, new_values_json, evidence, confidence, status, applied_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'APPLIED', CURRENT_TIMESTAMP)
                """, batchId, text(item.correctionId(), 160), text(item.reviewId(), 64), text(item.jobId(), 128),
                target.referenceLookId(), target.garmentId(), Math.max(1, item.itemIndex()), code(item.categoryCode(), "UNKNOWN"),
                hash(item.cutoutSha256()), valuesJson(target, item, false), valuesJson(target, item, true),
                text(item.evidence(), 1024), text(item.confidence(), 16));
        jdbc.update("""
                INSERT INTO fashion_reference_semantic_index_jobs(reference_look_id, operation, status, attempts, next_attempt_at)
                VALUES (?, 'UPSERT', 'PENDING', 0, CURRENT_TIMESTAMP)
                ON DUPLICATE KEY UPDATE operation = 'UPSERT', status = 'PENDING', attempts = 0,
                    next_attempt_at = CURRENT_TIMESTAMP, lease_until = NULL, failure_summary = ''
                """, target.referenceLookId());
    }

    private String correctedAttributes(String raw, String batchCode, FashionReferenceCorrectionItem item,
            String displayName, String subCategory, String color, String fit, String pattern,
            String silhouette, String length, String sleeve, String collar, String closure,
            String legShape, List<String> materials) {
        try {
            JsonNode parsed = objectMapper.readTree(blank(raw) ? "{}" : raw);
            ObjectNode root = parsed != null && parsed.isObject() ? (ObjectNode) parsed : objectMapper.createObjectNode();
            root.put("displayName", displayName);
            root.put("subCategoryCode", subCategory);
            root.put("subCategoryLabel", subCategoryLabel(subCategory));
            root.put("fitCode", fit);
            root.put("patternCode", pattern);
            root.put("silhouetteCode", silhouette);
            root.put("lengthCode", length);
            JsonNode construction = root.get("constructionDetails");
            ObjectNode constructionObject = construction != null && construction.isObject()
                    ? (ObjectNode) construction : root.putObject("constructionDetails");
            constructionObject.put("sleeve", sleeve);
            constructionObject.put("collar", collar);
            constructionObject.put("closure", closure);
            constructionObject.put("legShape", legShape);
            JsonNode colors = root.get("colors");
            ObjectNode colorObject = colors != null && colors.isObject() ? (ObjectNode) colors : root.putObject("colors");
            colorObject.put("primaryCode", color);
            ArrayNode materialArray = root.putArray("materialCodes");
            materials.forEach(materialArray::add);
            ArrayNode materialLabels = root.putArray("materialLabels");
            materials.forEach(material -> materialLabels.add(materialLabel(material)));
            ObjectNode correction = root.putObject("correctionMetadata");
            correction.put("batchCode", batchCode);
            correction.put("correctionId", item.correctionId());
            correction.put("reviewId", item.reviewId());
            correction.put("status", "APPLIED");
            correction.put("evidence", item.evidence());
            return objectMapper.writeValueAsString(root);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("reference attributes_json is invalid", failure);
        }
    }

    private String valuesJson(FashionReferenceCorrectionTarget target, FashionReferenceCorrectionItem item,
            boolean newValues) {
        try {
            ObjectNode values = objectMapper.createObjectNode();
            values.put("displayName", newValues && !blank(item.newDisplayName()) ? item.newDisplayName() : target.displayName());
            values.put("subCategoryCode", newValues && !blank(item.newSubCategoryCode())
                    ? item.newSubCategoryCode() : target.subCategoryCode());
            values.put("colorPrimary", newValues && !blank(item.newColorPrimary()) ? item.newColorPrimary() : target.colorPrimary());
            values.put("fitCode", newValues && !blank(item.newFitCode()) ? item.newFitCode() : target.fitCode());
            values.put("patternCode", newValues && !blank(item.newPatternCode()) ? item.newPatternCode() : target.patternCode());
            values.put("silhouetteCode", newValues && !blank(item.newSilhouetteCode()) ? item.newSilhouetteCode() : target.silhouetteCode());
            values.put("lengthCode", newValues && !blank(item.newLengthCode()) ? item.newLengthCode() : target.lengthCode());
            values.put("sleeveCode", newValues && !blank(item.newSleeveCode()) ? item.newSleeveCode() : target.sleeveCode());
            values.put("collarCode", newValues && !blank(item.newCollarCode()) ? item.newCollarCode() : target.collarCode());
            values.put("closureCode", newValues && !blank(item.newClosureCode()) ? item.newClosureCode() : target.closureCode());
            values.put("legShapeCode", newValues && !blank(item.newLegShapeCode()) ? item.newLegShapeCode() : target.legShapeCode());
            ArrayNode materials = values.putArray("materialTags");
            (newValues && !item.newMaterialTags().isEmpty() ? item.newMaterialTags() : target.materialTags())
                    .forEach(materials::add);
            return objectMapper.writeValueAsString(values);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("cannot serialize correction audit values", failure);
        }
    }

    private List<String> stringList(String value) {
        try {
            JsonNode node = objectMapper.readTree(blank(value) ? "[]" : value);
            if (node == null || !node.isArray()) return List.of();
            List<String> result = new ArrayList<>();
            node.forEach(item -> { if (item.isTextual()) result.add(item.asText()); });
            return List.copyOf(result);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("reference material_tags_json is invalid", failure);
        }
    }

    private String jsonArray(List<String> values) {
        try { return objectMapper.writeValueAsString(new ArrayList<>(new LinkedHashSet<>(values))); }
        catch (JsonProcessingException failure) { throw new IllegalArgumentException("invalid material tags", failure); }
    }

    private static String hash(String value) {
        String cleaned = text(value, 64).toLowerCase(Locale.ROOT);
        if (!cleaned.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("sha256 is required");
        return cleaned;
    }
    private static String code(String value, String fallback) {
        String cleaned = text(value, 64).toUpperCase(Locale.ROOT).replace(' ', '_').replace('-', '_');
        return cleaned.matches("[A-Z0-9_]*") && !cleaned.isBlank() ? cleaned : fallback;
    }
    private static String subCategoryLabel(String value) {
        return switch (code(value, "")) {
            case "T_SHIRT" -> "T恤";
            case "SHIRT" -> "衬衫";
            case "VEST" -> "马甲";
            case "POLO", "POLO_SHIRT" -> "Polo衫";
            case "LONG_SLEEVE_TOP" -> "长袖上衣";
            case "TROUSERS" -> "西裤";
            case "JEANS" -> "牛仔裤";
            case "DENIM_SHORTS" -> "牛仔短裤";
            default -> value;
        };
    }
    private static String materialLabel(String value) {
        return switch (code(value, "")) {
            case "DENIM" -> "牛仔布";
            case "SYNTHETIC_BLEND" -> "化纤混纺";
            default -> value;
        };
    }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String text(String value, int limit) { String cleaned = value == null ? "" : value.replace('\0', ' ').strip(); return cleaned.length() <= limit ? cleaned : cleaned.substring(0, limit); }
}
