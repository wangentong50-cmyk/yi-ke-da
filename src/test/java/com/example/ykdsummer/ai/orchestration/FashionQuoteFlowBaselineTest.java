package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Locks the real-world failure mode before the quoted-image orchestration is changed.
 *
 * <p>This is intentionally a data-contract test rather than a production behavior test.
 * The current values describe what the captured run did; the expected values describe the
 * behavior that later phases must satisfy.</p>
 */
class FashionQuoteFlowBaselineTest {

    private static final String FIXTURE = "/ilink/fashion-quote-flow/quoted-fashion-flow-baseline.json";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void baselineContainsAllFourObservedFailureStages() throws IOException {
        JsonNode root = readFixture();
        JsonNode cases = root.path("cases");

        assertThat(cases.isArray()).isTrue();
        assertThat(cases).hasSize(4);
        Set<String> caseIds = new HashSet<>();
        cases.forEach(caseNode -> caseIds.add(caseNode.path("caseId").asText()));
        assertThat(caseIds).containsExactlyInAnyOrder(
                "scene-external-hangzhou",
                "quoted-denim-vest-companion",
                "three-options-real-board",
                "generation-status-followup");
    }

    @Test
    void baselineCapturesTheQuotedImageProtocolGap() throws IOException {
        JsonNode quoted = caseById(readFixture(), "quoted-denim-vest-companion");

        assertThat(quoted.path("observed").path("topLevelMessageType").asText()).isEqualTo("TEXT");
        assertThat(quoted.path("observed").path("refPresentInSdk").asBoolean()).isTrue();
        assertThat(quoted.path("observed").path("refNestedMessageType").asText()).isEqualTo("IMAGE");
        assertThat(quoted.path("observed").path("applicationObservedRefImage").asBoolean()).isFalse();
        assertThat(quoted.path("observed").path("modelImageCount").asInt()).isZero();
        assertThat(quoted.path("expected").path("mustExtractReferencedImage").asBoolean()).isTrue();
        assertThat(quoted.path("expected").path("mustResolveUniqueAnchorCandidate").asBoolean()).isTrue();
        assertThat(quoted.path("expected").path("mustNotInventAnchor").asBoolean()).isTrue();
    }

    @Test
    void baselineCapturesTheGenerationAndStatusEvidenceGap() throws IOException {
        JsonNode board = caseById(readFixture(), "three-options-real-board");
        JsonNode status = caseById(readFixture(), "generation-status-followup");

        assertThat(board.path("observed").path("toolCalls")).isEmpty();
        assertThat(board.path("observed").path("responseClaimedGenerationInProgress").asBoolean()).isTrue();
        assertThat(board.path("observed").path("createdTaskId").isNull()).isTrue();
        assertThat(board.path("expected").path("mustCreateThreeRealOutfitBoards").asBoolean()).isTrue();
        assertThat(board.path("expected").path("mustNotClaimAsyncGenerationWithoutTask").asBoolean()).isTrue();

        assertThat(status.path("observed").path("statusQueryCalled").asBoolean()).isFalse();
        assertThat(status.path("observed").path("createdTaskId").isNull()).isTrue();
        assertThat(status.path("observed").path("responseClaimedStillGenerating").asBoolean()).isTrue();
        assertThat(status.path("expected").path("mustQueryPersistedTaskOrBoardStatus").asBoolean()).isTrue();
        assertThat(status.path("expected").path("mustNotClaimRunningWithoutTask").asBoolean()).isTrue();
    }

    @Test
    void baselineRequiresScenarioAndJointRankingForExternalRecommendation() throws IOException {
        JsonNode scene = caseById(readFixture(), "scene-external-hangzhou");

        assertThat(scene.path("observed").path("weatherToolCalled").asBoolean()).isFalse();
        assertThat(scene.path("observed").path("jointOutfitRankingCalled").asBoolean()).isFalse();
        assertThat(scene.path("observed").path("realCandidateImagesSent").asInt()).isEqualTo(6);
        assertThat(scene.path("expected").path("mustResolveScenario").asBoolean()).isTrue();
        assertThat(scene.path("expected").path("mustCallWeather").asBoolean()).isTrue();
        assertThat(scene.path("expected").path("mustJointRankOutfits").asBoolean()).isTrue();
        assertThat(scene.path("expected").path("mustNotCallGenericImageGeneration").asBoolean()).isTrue();
    }

    private JsonNode readFixture() throws IOException {
        try (InputStream input = getClass().getResourceAsStream(FIXTURE)) {
            assertThat(input).as("baseline fixture must be on the test classpath").isNotNull();
            return objectMapper.readTree(input);
        }
    }

    private JsonNode caseById(JsonNode root, String caseId) {
        for (JsonNode caseNode : root.path("cases")) {
            if (caseId.equals(caseNode.path("caseId").asText())) {
                return caseNode;
            }
        }
        throw new AssertionError("Missing baseline case: " + caseId);
    }
}
