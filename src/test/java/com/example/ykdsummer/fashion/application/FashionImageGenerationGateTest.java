package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionImageGenerationGateTest {
    private final FashionImageGenerationGate gate = new FashionImageGenerationGate();

    @Test
    void allowsOnlyAValidatedConceptImageRoute() {
        assertThat(gate.check("user-1", plan("GENERATE_CONCEPT_IMAGE", true, "generate_image")).allowed())
                .isTrue();
    }

    @Test
    void rejectsMissingOrMismatchedPlanWithoutInspectingText() {
        assertThat(gate.check("user-1", null).allowed()).isFalse();
        assertThat(gate.check("user-1", plan("OUTFIT_BOARD", true, "generate_image")).allowed()).isFalse();
        assertThat(gate.check("user-1", plan("GENERATE_CONCEPT_IMAGE", false, "generate_image")).allowed())
                .isFalse();
        assertThat(gate.check("user-1", plan("GENERATE_CONCEPT_IMAGE", true, "search_wardrobe")).allowed())
                .isFalse();
    }

    @Test
    void requiresAUserScope() {
        assertThat(gate.check("unknown", plan("GENERATE_CONCEPT_IMAGE", true, "generate_image")).allowed())
                .isFalse();
    }

    private static LlmToolRoutePlanner.Plan plan(String intent, boolean generateImage, String tool) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(tool), "", intent, intent, Set.of(), List.of(), "UNSPECIFIED", "UNSPECIFIED",
                LlmToolRoutePlanner.Constraints.empty(), List.of(), generateImage, 1.0);
    }
}
