package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionSearchFeedbackExportServiceTest {

    @Test
    void exportsOnlyBoundedQueryContextAndFeedbackFields() {
        FashionSearchFeedbackRecorder recorder = new FashionSearchFeedbackRecorder();
        FashionSearchContext context = new FashionSearchContext(
                FashionSearchScope.EXTERNAL_CANDIDATE, "黑色裤子", "黑色裤子", "PANTS", "BLACK",
                List.of(), "", "", List.of(), List.of(), "", 5,
                new FashionSearchExclusions(Set.of("SHORTS"), Set.of("WHITE"), Set.of("DENIM")));
        recorder.record("private-user", new FashionSearchFeedbackEvent(
                java.time.Instant.parse("2026-08-02T00:00:00Z"), "UNSATISFIED", "不要短裤", context));

        FashionSearchFeedbackSnapshot snapshot = new FashionSearchFeedbackExportService(recorder)
                .snapshot("private-user", 10).getFirst();

        assertThat(snapshot.outcome()).isEqualTo("UNSATISFIED");
        assertThat(snapshot.rawQuery()).isEqualTo("黑色裤子");
        assertThat(snapshot.scope()).isEqualTo(FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(snapshot.excludedCategoryCodes()).containsExactly("SHORTS");
        assertThat(snapshot.excludedColors()).containsExactly("WHITE");
        assertThat(snapshot.excludedMaterials()).containsExactly("DENIM");
        assertThat(snapshot.toString()).doesNotContain("private-user");
    }
}
