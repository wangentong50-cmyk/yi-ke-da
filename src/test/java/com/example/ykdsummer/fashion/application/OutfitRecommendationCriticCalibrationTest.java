package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Twenty labelled hard-Critic controls used as the independent structural
 * calibration gate: ten valid recommendations and ten deliberately corrupted
 * payloads.  This stays provider-free so a transient LLM outage cannot turn a
 * data-integrity regression into a false pass.
 */
class OutfitRecommendationCriticCalibrationTest {
    private final DeterministicOutfitRecommendationCritic critic =
            new DeterministicOutfitRecommendationCritic();

    @TestFactory
    Stream<DynamicTest> twentyLabelledControls() {
        List<Control> controls = List.of(
                pass("P01"), pass("P02"), pass("P03"), pass("P04"), pass("P05"),
                pass("P06"), pass("P07"), pass("P08"), pass("P09"), pass("P10"),
                fail("F01", new OutfitRecommendationCriticInput(42L, 1, false, false, List.of())),
                fail("F02", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of())),
                fail("F03", new OutfitRecommendationCriticInput(42L, 0, true, true, List.of(validCandidate()))),
                fail("F04", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(validCandidate().items().isEmpty()
                        ? validCandidate() : new OutfitRecommendationCriticInput.Candidate("", 80d, Map.of(), Map.of(), List.of())))),
                fail("F05", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(
                        new OutfitRecommendationCriticInput.Candidate("BOTTOM=43|TOP=42", 101d,
                                validCandidate().items(), Map.of(), List.of())))),
                fail("F06", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(
                        new OutfitRecommendationCriticInput.Candidate("BOTTOM=43|TOP=42", 80d, Map.of(), Map.of(), List.of())))),
                fail("F07", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(
                        new OutfitRecommendationCriticInput.Candidate("TOP=999|BOTTOM=43", 80d,
                                validCandidate().items(), Map.of(), List.of())))),
                fail("F08", new OutfitRecommendationCriticInput(42L, 1, true, false,
                        List.of(validCandidate(), validCandidate()))),
                fail("F09", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(
                        new OutfitRecommendationCriticInput.Candidate("TOP=42|BOTTOM=43", 80d,
                                Map.of("TOP", new OutfitRecommendationCriticInput.Item(42L, "BOTTOM", 101L, "top", 1)),
                                Map.of(), List.of())))),
                fail("F10", new OutfitRecommendationCriticInput(42L, 1, true, false, List.of(
                        new OutfitRecommendationCriticInput.Candidate("TOP=42|BOTTOM=43", 80d,
                                Map.of("TOP", new OutfitRecommendationCriticInput.Item(42L, "TOP", 0L, "", 0),
                                        "BOTTOM", new OutfitRecommendationCriticInput.Item(43L, "BOTTOM", 102L, "bottom", 1)),
                                Map.of(), List.of()))))
        );
        assertThat(controls).hasSize(20);
        return controls.stream().map(control -> DynamicTest.dynamicTest(control.id(), () -> {
            OutfitRecommendationCriticReview review = critic.review(control.input());
            assertThat(review.accepted()).as(control.id()).isEqualTo(control.expectedAccepted());
        }));
    }

    private static Control pass(String id) {
        return new Control(id, new OutfitRecommendationCriticInput(42L, 1, true, false,
                List.of(validCandidate())), true);
    }

    private static Control fail(String id, OutfitRecommendationCriticInput input) {
        return new Control(id, input, false);
    }

    private static OutfitRecommendationCriticInput.Candidate validCandidate() {
        Map<String, OutfitRecommendationCriticInput.Item> items = new LinkedHashMap<>();
        items.put("TOP", new OutfitRecommendationCriticInput.Item(42L, "TOP", 101L, "top", 1));
        items.put("BOTTOM", new OutfitRecommendationCriticInput.Item(43L, "BOTTOM", 102L, "bottom", 1));
        return new OutfitRecommendationCriticInput.Candidate("BOTTOM=43|TOP=42", 80d, items,
                Map.of("evidence", 0.8d), List.of());
    }

    private record Control(String id, OutfitRecommendationCriticInput input, boolean expectedAccepted) { }
}
