package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.AppliedCorrection;
import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.EffectiveFact;
import com.example.ykdsummer.fashion.application.FashionReferenceEffectiveFactReplay.FactValues;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionReferenceEffectiveFactReplayTest {
    private final FashionReferenceEffectiveFactReplay replay = new FashionReferenceEffectiveFactReplay();

    @Test
    void replaysMultipleBatchesInAuditOrder() {
        EffectiveFact base = fact("001_1_top", hash('a'), values("衬衫", "SHIRT", "GRAY"));
        AppliedCorrection color = correction(1, 1, "C-1", base, base.values(),
                values("衬衫", "SHIRT", "PURPLE"));
        AppliedCorrection category = correction(2, 2, "C-2", base, color.newValues(),
                values("短袖T恤", "T_SHIRT", "PURPLE"));

        var report = replay.requireReady(List.of(base), List.of(category, color), 1);

        assertThat(report.facts()).singleElement().extracting(EffectiveFact::values)
                .isEqualTo(category.newValues());
        assertThat(report.appliedCorrections()).extracting(AppliedCorrection::correctionId)
                .containsExactly("C-1", "C-2");
    }

    @Test
    void replaysRepeatedCorrectionsForTheSameJob() {
        EffectiveFact base = fact("002_2_bottom", hash('b'), values("牛仔裤", "JEANS", "GRAY"));
        AppliedCorrection first = correction(3, 3, "C-3", base, base.values(),
                values("牛仔短裤", "DENIM_SHORTS", "GRAY"));
        AppliedCorrection second = correction(4, 4, "C-4", base, first.newValues(),
                values("深灰牛仔短裤", "DENIM_SHORTS", "DARK_GRAY"));

        var report = replay.requireReady(List.of(base), List.of(first, second), 1);

        assertThat(report.facts().getFirst().values()).isEqualTo(second.newValues());
    }

    @Test
    void failsClosedWhenOldValuesAreDiscontinuous() {
        EffectiveFact base = fact("003_1_top", hash('c'), values("上衣", "T_SHIRT", "WHITE"));
        AppliedCorrection broken = correction(5, 5, "C-5", base,
                values("错误旧值", "SHIRT", "BLACK"), values("新值", "SHIRT", "BLUE"));

        assertThatThrownBy(() -> replay.requireReady(List.of(base), List.of(broken), 1))
                .isInstanceOf(FashionReferenceEffectiveFactReplay.EffectiveFactReplayException.class)
                .satisfies(failure -> assertThat(((FashionReferenceEffectiveFactReplay.EffectiveFactReplayException) failure)
                        .report().issues()).extracting(FashionReferenceEffectiveFactReplay.ReplayIssue::code)
                        .contains("CORRECTION_OLD_VALUES_DISCONTINUOUS"));
    }

    @Test
    void failsClosedWhenCutoutShaDoesNotMatch() {
        EffectiveFact base = fact("004_1_outerwear", hash('d'), values("夹克", "JACKET", "BLACK"));
        AppliedCorrection broken = new AppliedCorrection(6, "B-6", "APPLIED", 6, "C-6", "APPLIED",
                base.jobId(), base.itemIndex(), base.categoryCode(), hash('e'), base.values(),
                values("夹克", "JACKET", "NAVY"), "2026-08-06T00:00:00Z");

        var report = replay.replay(List.of(base), List.of(broken), 1);

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).extracting(FashionReferenceEffectiveFactReplay.ReplayIssue::code)
                .contains("CORRECTION_IDENTITY_MISMATCH");
    }

    @Test
    void failsClosedForDuplicateCorrectionIdsAcrossBatches() {
        EffectiveFact first = fact("005_1_top", hash('f'), values("上衣", "T_SHIRT", "WHITE"));
        EffectiveFact second = fact("006_1_top", hash('1'), values("上衣", "T_SHIRT", "BLACK"));
        AppliedCorrection one = correction(7, 7, "DUPLICATE", first, first.values(),
                values("上衣", "T_SHIRT", "BEIGE"));
        AppliedCorrection two = correction(8, 8, "DUPLICATE", second, second.values(),
                values("上衣", "T_SHIRT", "NAVY"));

        var report = replay.replay(List.of(first, second), List.of(one, two), 2);

        assertThat(report.ready()).isFalse();
        assertThat(report.issues()).extracting(FashionReferenceEffectiveFactReplay.ReplayIssue::code)
                .contains("CORRECTION_ID_DUPLICATE");
    }

    @Test
    void preservesAll639Facts() {
        List<EffectiveFact> facts = new ArrayList<>();
        for (int index = 1; index <= 639; index++) {
            facts.add(fact("%03d_1_top".formatted(index), "%064x".formatted(index),
                    values("上衣" + index, "T_SHIRT", "WHITE")));
        }

        var report = replay.requireReady(facts, List.of(), 639);

        assertThat(report.facts()).hasSize(639);
        assertThat(report.facts()).extracting(EffectiveFact::jobId).doesNotHaveDuplicates();
    }

    @Test
    void rejectsMissingCorrectionAuditPayloadsInsteadOfSilentlyApplyingThem() {
        assertThatThrownBy(() -> FashionReferenceEffectiveFactReplay.auditValuesFrom(null, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("audit values");
    }

    private static EffectiveFact fact(String jobId, String sha, FactValues values) {
        return new EffectiveFact(jobId, jobId.substring(0, 3), 1, category(jobId), sha, values);
    }

    private static AppliedCorrection correction(long batchId, long itemId, String correctionId,
            EffectiveFact target, FactValues oldValues, FactValues newValues) {
        return new AppliedCorrection(batchId, "B-" + batchId, "APPLIED", itemId, correctionId, "APPLIED",
                target.jobId(), target.itemIndex(), target.categoryCode(), target.cutoutSha256(),
                oldValues, newValues, "2026-08-06T00:00:00Z");
    }

    private static FactValues values(String name, String subCategory, String color) {
        return new FactValues(name, subCategory, color, "REGULAR", "SOLID", "H_LINE", "REGULAR",
                "SHORT_SLEEVE", "ROUND_NECK", "PULLOVER", "NOT_APPLICABLE", List.of("COTTON_BLEND"));
    }

    private static String category(String jobId) {
        return jobId.substring(jobId.lastIndexOf('_') + 1).toUpperCase();
    }

    private static String hash(char value) {
        return String.valueOf(value).repeat(64);
    }
}
