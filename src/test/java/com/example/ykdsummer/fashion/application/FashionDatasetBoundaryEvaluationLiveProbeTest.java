package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Opt-in live boundary evaluation for the clean public candidate dataset.
 * It is intentionally separate from the broad recall smoke test: a broad BOTTOM
 * query cannot tell us whether SHORTS leaked into a PANTS query.
 */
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
class FashionDatasetBoundaryEvaluationLiveProbeTest {
    private static final Set<String> LONG_PANTS = Set.of(
            "JEANS", "STRAIGHT_PANTS", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS");
    private static final Set<String> SHORTS = Set.of("SHORTS", "DENIM_SHORTS");
    private static final List<Case> CASES = List.of(
            new Case("裤子", "PANTS", LONG_PANTS, SHORTS),
            new Case("长裤", "PANTS", LONG_PANTS, SHORTS),
            new Case("宽松裤", "PANTS", LONG_PANTS, SHORTS),
            new Case("牛仔裤", "JEANS", Set.of("JEANS"), SHORTS),
            new Case("休闲裤", "CASUAL_PANTS", Set.of("CASUAL_PANTS"), SHORTS),
            new Case("短裤", "SHORTS", SHORTS, LONG_PANTS),
            new Case("牛仔短裤", "DENIM_SHORTS", Set.of("DENIM_SHORTS"), LONG_PANTS),
            new Case("不要短裤的下装", "BOTTOM", Set.of("BOTTOM"), SHORTS),
            new Case("不想要牛仔的裤子", "PANTS", LONG_PANTS, Set.of("JEANS", "DENIM_SHORTS")));

    @Autowired private FashionDatasetCandidateService candidates;

    @Test
    void reportsHardBoundaryAndImageQuality() {
        int nonEmpty = 0;
        int rangeAccurate = 0;
        int hardViolations = 0;
        int imageAvailable = 0;
        int returned = 0;
        for (Case testCase : CASES) {
            FashionSearchExclusions exclusions = new FashionSearchExclusions(
                    testCase.forbidden().stream().filter(value -> value.endsWith("PANTS")
                            || value.equals("JEANS") || value.equals("SHORTS") || value.equals("DENIM_SHORTS"))
                            .collect(java.util.stream.Collectors.toSet()),
                    Set.of(), Set.of());
            List<FashionExternalCandidate> result = candidates.search(new FashionProductSearch(
                    testCase.query(), testCase.category(), null, null, null, null, null, null, null, 5, exclusions));
            boolean hasResult = !result.isEmpty();
            boolean rangeHit = hasResult && result.stream().allMatch(value -> inRequestedRange(value, testCase));
            boolean hardViolation = result.stream().anyMatch(value -> testCase.forbidden().contains(
                    value.subCategoryCode().toUpperCase(Locale.ROOT)));
            boolean images = hasResult && result.stream().allMatch(value -> candidates.image(value).isPresent());
            if (hasResult) nonEmpty++;
            if (rangeHit) rangeAccurate++;
            if (hardViolation) hardViolations++;
            if (images) imageAvailable++;
            returned += result.size();
            System.err.printf(Locale.ROOT,
                    "[fashion-boundary] query=%s returned=%d rangeAccurate=%s hardViolation=%s images=%s top=%s%n",
                    testCase.query(), result.size(), rangeHit, hardViolation, images,
                    result.isEmpty() ? "-" : result.getFirst().subCategoryCode());
        }
        System.err.printf(Locale.ROOT,
                "[fashion-boundary-summary] queries=%d nonEmptyRate=%.3f rangeAccuracy=%.3f "
                        + "hardConditionViolationRate=%.3f imageRate=%.3f averageReturned=%.2f%n",
                CASES.size(), ratio(nonEmpty), ratio(rangeAccurate), ratio(hardViolations), ratio(imageAvailable),
                returned / (double) CASES.size());

        assertThat(nonEmpty).as("boundary queries should return candidates")
                .isGreaterThanOrEqualTo((int) Math.ceil(CASES.size() * 0.8d));
        assertThat(rangeAccurate).as("candidates should stay inside the requested family")
                .isGreaterThanOrEqualTo((int) Math.ceil(CASES.size() * 0.8d));
        assertThat(hardViolations).as("explicitly excluded subcategories must not be returned").isZero();
        assertThat(imageAvailable).as("returned candidates should have images")
                .isGreaterThanOrEqualTo((int) Math.ceil(CASES.size() * 0.8d));
    }

    private static double ratio(int value) {
        return value / (double) CASES.size();
    }

    private static boolean inRequestedRange(FashionExternalCandidate candidate, Case testCase) {
        if ("BOTTOM".equals(testCase.category())) {
            return "BOTTOM".equalsIgnoreCase(candidate.categoryCode());
        }
        return testCase.allowed().contains(candidate.subCategoryCode().toUpperCase(Locale.ROOT));
    }

    private record Case(String query, String category, Set<String> allowed, Set<String> forbidden) { }
}
