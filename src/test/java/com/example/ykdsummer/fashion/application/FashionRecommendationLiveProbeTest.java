package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Opt-in end-to-end recommendation probe without writing a recommendation snapshot or starting image rendering. */
@EnabledIfEnvironmentVariable(named = "FASHION_RECOMMENDATION_EVAL", matches = "true")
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
class FashionRecommendationLiveProbeTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private FashionCoreService wardrobe;
    @Autowired private FashionReferenceSemanticSearchService publicSearch;
    @Autowired private OutfitRecommendationEngine engine;

    @Test
    void recommendsFromRealUserWardrobeWithPublicLookEvidence() {
        String userId = jdbc.queryForObject(
                "SELECT external_user_id FROM app_users WHERE id = 23", String.class);
        List<WardrobeItem> active = wardrobe.activeWardrobeItems(userId, 1000);
        WardrobeItem anchor = active.stream().filter(item -> item.id() == 20L).findFirst().orElseThrow();
        WardrobeSearchCriteria sameRole = WardrobeSearchCriteria.from(
                OutfitRecommendationEngine.role(anchor), null, List.of(), null, null,
                List.of(), List.of(), null);
        var evidence = publicSearch.searchGarments("灰色宽松T恤休闲夏季", sameRole, 20);
        var result = engine.recommend(anchor, active, evidence, wardrobe.preferences(userId), Set.of(),
                new OutfitRecommendationRequest(userId, anchor.id(), List.of(), List.of("SUMMER"),
                        "", List.of("CASUAL"), "", 3));

        System.err.printf("[fashion-recommendation] wardrobe=%d publicEvidence=%d options=%d missing=%s%n",
                active.size(), evidence.size(), result.candidates().size(), result.missingItem() == null ? "none" : result.missingItem().summary());
        result.candidates().forEach(candidate -> System.err.printf(
                "[fashion-recommendation-option] items=%s score=%.2f evidence=%s%n",
                candidate.items().values().stream().map(item -> item.id() + ":" + item.displayName()).toList(),
                candidate.totalScore(), candidate.evidence().stream().map(value -> value.referenceCode()
                        + ":" + value.companionSummary()).toList()));

        assertThat(active).isNotEmpty();
        assertThat(evidence).isNotEmpty();
        assertThat(result.candidates()).isNotEmpty();
        assertThat(result.candidates().getFirst().items().keySet()).contains("TOP", "BOTTOM");
    }
}
