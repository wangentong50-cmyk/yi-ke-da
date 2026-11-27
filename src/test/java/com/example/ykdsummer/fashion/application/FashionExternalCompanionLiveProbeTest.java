package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Opt-in real-data smoke probe for the quoted-anchor companion retrieval path. */
@EnabledIfEnvironmentVariable(named = "FASHION_RECALL_EVAL", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionExternalCompanionLiveProbeTest {
    @Autowired private FashionReferenceService references;
    @Autowired private FashionDatasetCandidateService candidates;
    @Autowired private FashionExternalCompanionRecommendationService recommendations;
    @Autowired private FashionExternalSelectionStore selections;

    @Test
    void reportsRealAnchorDrivenBottomRetrieval() {
        FashionExternalCandidate anchor = firstTopCandidate();
        assertThat(anchor).as("clean dataset should contain an external top anchor").isNotNull();
        selections.selectAnchor("live-companion-probe", new FashionSentArtifactBinding(
                "EXTERNAL_CANDIDATE", anchor.candidateCode(), anchor.sourceLookCode(), anchor.sourceLookId(),
                anchor.sourceItemIndex(), anchor.imageSha256(), anchor.imageAssetId(), anchor.imageAssetVersion(),
                1, Instant.now(), Instant.now().plusSeconds(600)));

        FashionExternalCompanionRecommendationResult result = recommendations.recommend(
                "live-companion-probe", "BOTTOM",
                new FashionExternalScenarioContext("杭州", "明天", "杭州，31°C，多云，湿度68%",
                        List.of("出游"), List.of("夏季"), List.of(), null), 3);
        long categoryViolations = result.options().stream()
                .filter(option -> !"BOTTOM".equalsIgnoreCase(option.candidate().categoryCode())).count();
        long imageHits = result.options().stream().filter(option -> candidates.image(option.candidate()).isPresent()).count();
        long sameLook = result.options().stream().filter(FashionExternalCompanionRecommendationResult.Option::sameLookEvidence).count();
        System.err.printf("[fashion-companion] anchor=%s target=%s options=%d categoryViolations=%d imageHits=%d sameLookEvidence=%d semanticHits=%d hardMatched=%d%n",
                anchor.candidateCode(), result.targetCategoryCode(), result.options().size(), categoryViolations,
                imageHits, sameLook, result.semanticHits(), result.hardMatched());

        assertThat(result.targetCategoryCode()).isEqualTo("BOTTOM");
        assertThat(categoryViolations).isZero();
        assertThat(result.options()).allMatch(option -> candidates.image(option.candidate()).isPresent());
    }

    private FashionExternalCandidate firstTopCandidate() {
        for (FashionReferenceLook look : references.search(null, 2000)) {
            for (FashionReferenceGarment garment : look.garments()) {
                if (!"TOP".equalsIgnoreCase(garment.categoryCode())
                        && !"OUTERWEAR".equalsIgnoreCase(garment.categoryCode())) continue;
                FashionExternalCandidate candidate = candidates.findByCandidateCode(
                        "DATASET-" + look.referenceCode() + "-" + garment.itemIndex()).orElse(null);
                if (candidate != null && candidates.image(candidate).isPresent()) return candidate;
            }
        }
        return null;
    }
}
