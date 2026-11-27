package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Opt-in probe for the imported clean dataset as external visual candidates. */
@EnabledIfEnvironmentVariable(named = "FASHION_EXTERNAL_CANDIDATE_LIVE", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.reminder.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionDatasetCandidateLiveProbeTest {
    @Autowired private FashionDatasetCandidateService candidates;

    @Test
    void searchesImportedCutoutsAsExternalCandidates() {
        var result = candidates.search(new FashionProductSearch(
                "宽松裤", "BOTTOM", null, "休闲", null, null, null, null, 3));

        assertThat(result).isNotEmpty().allSatisfy(candidate -> {
            assertThat(candidate.candidateCode()).startsWith("DATASET-");
            assertThat(candidate.imageAssetId()).startsWith("img_");
            assertThat(candidates.image(candidate)).isPresent();
        });
    }
}
