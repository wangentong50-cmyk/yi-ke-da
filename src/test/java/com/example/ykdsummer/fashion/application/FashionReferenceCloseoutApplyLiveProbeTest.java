package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Explicit live MySQL apply and idempotency probe for the closeout correction batch. */
@EnabledIfSystemProperty(named = "fashion.closeout.apply.live", matches = "true")
@SpringBootTest(properties = {
        "ilink.enabled=false",
        "app.persistence.enabled=true",
        "app.persistence.redis.enabled=false",
        "app.admin.enabled=false",
        "app.reminder.enabled=false",
        "app.fashion.reference.enabled=true",
        "app.fashion.reference.import-enabled=false",
        "app.fashion.semantic.enabled=false",
        "app.fashion.reference.correction-enabled=false",
        "app.fashion.reference.correction-apply-enabled=false",
        "spring.main.web-application-type=none"
}, webEnvironment = SpringBootTest.WebEnvironment.NONE)
class FashionReferenceCloseoutApplyLiveProbeTest {
    @Autowired private FashionReferenceCorrectionService corrections;
    @Autowired private JdbcTemplate jdbc;

    @Test
    void appliesCloseoutCorrectionsAndIsIdempotent() {
        Path manifest = Path.of(System.getProperty("fashion.correction.manifest"));
        Path dataset = Path.of(System.getProperty("fashion.correction.dataset"));
        String batch = System.getProperty("fashion.correction.batch", "fashion-rag-v1-closeout-20260805-9");
        int expectedTargets = Integer.parseInt(System.getProperty("fashion.correction.expected-targets", "9"));

        var preflight = corrections.preflight(manifest, dataset);
        assertThat(preflight.ready()).as(preflight.issues().toString()).isTrue();
        boolean alreadyApplied = preflight.alreadyApplied();
        if (!alreadyApplied) assertThat(preflight.targets()).hasSize(expectedTargets);

        var result = corrections.apply(manifest, dataset);
        assertThat(result.batchCode()).isEqualTo(batch);
        assertThat(result.alreadyApplied()).isEqualTo(alreadyApplied);
        assertThat(result.targetCount()).isEqualTo(alreadyApplied ? 0 : expectedTargets);

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches
                WHERE batch_code = ? AND status = 'APPLIED'
                """, Integer.class, batch)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_items item
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ? AND item.status = 'APPLIED'
                """, Integer.class, batch)).isEqualTo(expectedTargets);

        if (batch.equals("fashion-rag-v1.1-20260806-phase19-objective-facts-2")) {
            assertPhase19ObjectiveBatch(jdbc, batch);
        } else if (batch.equals("fashion-rag-v1.1-20260806-phase19-review-141-sleeve")) {
            assertPhase19SleeveBatch(jdbc, batch);
        } else if (expectedTargets == 2) {
            assertPhaseTenBatch(jdbc, batch);
        } else if (expectedTargets == 4) {
            assertFourItemBatch(jdbc, batch);
        } else if (expectedTargets == 14) {
            assertPhaseSixBatch(jdbc, batch);
        } else {
            assertNineItemBatch(jdbc, batch);
        }

        var rerun = corrections.apply(manifest, dataset);
        assertThat(rerun.alreadyApplied()).isTrue();
        assertThat(rerun.targetCount()).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_correction_batches WHERE batch_code = ?
                """, Integer.class, batch)).isEqualTo(1);
    }

    private void assertNineItemBatch(JdbcTemplate jdbc, String batch) {

        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, pattern_code,
                       material_tags_json, length_code
                FROM fashion_reference_garments
                WHERE job_id IN ('049_1_top', '021_1_top', '256_1_top', '183_1_top',
                                 '267_1_top', '129_1_top', '267_2_bottom', '276_2_bottom', '189_1_top')
                ORDER BY job_id
                """);
        assertThat(garments).hasSize(9);
        assertRow(garments, "049_1_top", "黑色短袖T恤", "T_SHIRT", "BLACK", null, null);
        assertRow(garments, "021_1_top", "浅紫色衬衫", "SHIRT", "PURPLE", null, null);
        assertRow(garments, "256_1_top", "浅军绿色短袖衬衫", "SHIRT", "GREEN", null, null);
        assertRow(garments, "183_1_top", "白色短袖T恤", "T_SHIRT", "WHITE", "PRINT", null);
        assertRow(garments, "267_1_top", "棕灰色格纹衬衫", "SHIRT", "BROWN", "CHECKED", null);
        assertRow(garments, "129_1_top", "浅蓝色牛仔马甲", "VEST", "BLUE", null, null);
        assertRow(garments, "267_2_bottom", "米灰色宽松休闲裤", "CASUAL_PANTS", "BEIGE", null, "FULL_LENGTH");
        assertRow(garments, "276_2_bottom", "黑色宽松短裤", "SHORTS", "BLACK", null, "SHORTS_LENGTH");
        assertRow(garments, "189_1_top", "白色条纹运动上衣", "OTHER_TOP", "WHITE", "STRIPED", null);

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(8);
    }

    private void assertFourItemBatch(JdbcTemplate jdbc, String batch) {
        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, pattern_code,
                       material_tags_json, length_code
                FROM fashion_reference_garments
                WHERE job_id IN ('218_1_top', '141_1_top', '255_1_top', '229_2_bottom')
                ORDER BY job_id
                """);
        assertThat(garments).hasSize(4);
        assertRow(garments, "218_1_top", "黑色印花短袖T恤", "T_SHIRT", "BLACK", "PRINT", null);
        assertRow(garments, "141_1_top", "深灰色圆领短袖T恤", "T_SHIRT", "DARK_GRAY", "SOLID", null);
        assertRow(garments, "255_1_top", "浅灰色纯色多口袋马甲", "VEST", "LIGHT_GRAY", "SOLID", null);
        assertRow(garments, "229_2_bottom", "深灰色宽松直筒休闲裤", "CASUAL_PANTS", "DARK_GRAY", "SOLID", "FULL_LENGTH");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(4);
    }

    private void assertPhaseTenBatch(JdbcTemplate jdbc, String batch) {
        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, pattern_code,
                       material_tags_json, length_code
                FROM fashion_reference_garments
                WHERE job_id IN ('217_1_top', '259_1_top')
                ORDER BY job_id
                """);
        assertThat(garments).hasSize(2);
        assertRow(garments, "217_1_top", "蓝绿色分层Polo衫", "POLO", "BLUE", "CHECKED", null);
        assertRow(garments, "259_1_top", "浅蓝色短袖牛仔衬衫", "SHIRT", "LIGHT_BLUE", "SOLID", null);
        assertThat(row(garments, "259_1_top").get("material_tags_json").toString()).contains("DENIM");

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(2);
    }

    private void assertPhase19ObjectiveBatch(JdbcTemplate jdbc, String batch) {
        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, pattern_code,
                       material_tags_json, length_code
                FROM fashion_reference_garments
                WHERE job_id IN ('236_2_bottom', '184_1_outerwear')
                ORDER BY job_id
                """);
        assertThat(garments).hasSize(2);
        assertRow(garments, "236_2_bottom", "灰色彩色涂鸦牛仔短裤", "DENIM_SHORTS", "GRAY", "GRAPHIC", "SHORTS_LENGTH");
        assertRow(garments, "184_1_outerwear", "藏青色图案牛仔夹克", "DENIM_JACKET", "NAVY", "GRAPHIC", "REGULAR");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(2);
    }

    private void assertPhase19SleeveBatch(JdbcTemplate jdbc, String batch) {
        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, pattern_code,
                       material_tags_json, length_code, sleeve_code
                FROM fashion_reference_garments
                WHERE job_id = '141_1_top'
                """);
        assertThat(garments).hasSize(1);
        Map<String, Object> row = garments.getFirst();
        assertThat(row.get("display_name")).isEqualTo("深灰色圆领短袖T恤");
        assertThat(row.get("sub_category_code")).isEqualTo("T_SHIRT");
        assertThat(row.get("color_primary")).isEqualTo("DARK_GRAY");
        assertThat(row.get("sleeve_code")).isEqualTo("SHORT_SLEEVE");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(1);
    }

    private void assertPhaseSixBatch(JdbcTemplate jdbc, String batch) {
        List<Map<String, Object>> garments = jdbc.queryForList("""
                SELECT job_id, display_name, sub_category_code, color_primary, fit_code,
                       pattern_code, material_tags_json, length_code
                FROM fashion_reference_garments
                WHERE job_id IN ('036_1_top', '072_1_top', '083_2_bottom', '098_2_bottom',
                                 '106_2_top', '190_1_top', '198_1_top', '200_2_bottom',
                                 '214_2_bottom', '220_2_bottom', '223_2_bottom', '230_1_top',
                                 '237_2_bottom', '265_2_bottom')
                ORDER BY job_id
                """);
        assertThat(garments).hasSize(14);
        assertRow(garments, "036_1_top", "米白色肌理针织Polo衫", "POLO", "OFF_WHITE", "TEXTURED", null);
        assertRow(garments, "072_1_top", "白色提花图案Polo衫", "POLO", "WHITE", "GRAPHIC", null);
        assertRow(garments, "083_2_bottom", "黑色宽松工装短裤", "SHORTS", "BLACK", "SOLID", "SHORTS_LENGTH");
        assertRow(garments, "098_2_bottom", "浅卡其色工装裤", "CARGO_PANTS", "LIGHT_KHAKI", "SOLID", "FULL_LENGTH");
        assertRow(garments, "106_2_top", "米白色小印花短袖T恤", "T_SHIRT", "OFF_WHITE", "GRAPHIC", null);
        assertRow(garments, "190_1_top", "米白色狗图案长袖卫衣", "SWEATSHIRT", "OFF_WHITE", "GRAPHIC", null);
        assertRow(garments, "198_1_top", "白色条纹短袖针织上衣", "KNIT_TOP", "WHITE", "STRIPED", null);
        assertRow(garments, "200_2_bottom", "灰白色迷彩工装裤", "CARGO_PANTS", "GRAY", "CAMOUFLAGE", "FULL_LENGTH");
        assertRow(garments, "214_2_bottom", "黑色宽松工装短裤", "SHORTS", "BLACK", "SOLID", "SHORTS_LENGTH");
        assertRow(garments, "220_2_bottom", "橄榄绿棕色迷彩宽松工装裤", "CARGO_PANTS", "OLIVE", "CAMOUFLAGE", "FULL_LENGTH");
        assertRow(garments, "223_2_bottom", "黑色宽松直筒牛仔裤", "JEANS", "BLACK", "SOLID", "FULL_LENGTH");
        assertRow(garments, "230_1_top", "藏蓝色小字母印花短袖T恤", "T_SHIRT", "NAVY", "GRAPHIC", null);
        assertRow(garments, "237_2_bottom", "白色印花宽松休闲裤", "CASUAL_PANTS", "WHITE", "GRAPHIC", "FULL_LENGTH");
        assertRow(garments, "265_2_bottom", "黑色直筒牛仔长裤", "JEANS", "BLACK", "SOLID", "FULL_LENGTH");

        Map<String, Object> jeans223 = row(garments, "223_2_bottom");
        Map<String, Object> jeans265 = row(garments, "265_2_bottom");
        assertThat(jeans223.get("material_tags_json").toString()).contains("DENIM");
        assertThat(jeans265.get("material_tags_json").toString()).contains("DENIM");
        assertThat(jeans265.get("fit_code")).isEqualTo("REGULAR");

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_reference_semantic_index_jobs job
                JOIN fashion_reference_correction_items item ON item.reference_look_id = job.reference_look_id
                JOIN fashion_reference_correction_batches batch ON batch.id = item.batch_id
                WHERE batch.batch_code = ?
                """, Integer.class, batch)).isGreaterThanOrEqualTo(14);
    }

    private static void assertRow(List<Map<String, Object>> rows, String jobId, String displayName,
            String subCategory, String color, String pattern, String length) {
        Map<String, Object> row = row(rows, jobId);
        assertThat(row.get("display_name")).isEqualTo(displayName);
        assertThat(row.get("sub_category_code")).isEqualTo(subCategory);
        assertThat(row.get("color_primary")).isEqualTo(color);
        if (pattern != null) assertThat(row.get("pattern_code")).isEqualTo(pattern);
        if (length != null) assertThat(row.get("length_code")).isEqualTo(length);
    }

    private static Map<String, Object> row(List<Map<String, Object>> rows, String jobId) {
        return rows.stream()
                .filter(value -> jobId.equals(value.get("job_id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing job " + jobId));
    }
}
