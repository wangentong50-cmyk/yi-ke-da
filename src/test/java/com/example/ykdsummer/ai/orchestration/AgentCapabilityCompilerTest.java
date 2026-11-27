package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

class AgentCapabilityCompilerTest {
    private final AgentCapabilityCompiler compiler = new AgentCapabilityCompiler();

    @Test
    void candidateAvailabilityDependsOnEvidenceStateAndNotUserWording() {
        ToolCallback inspect = callback("inspect_image");
        ToolCallback weather = callback("get_current_weather");
        ToolCallback chooseTemporary = callback("select_temporary_garment_candidate");
        var callbacks = List.of(inspect, weather, chooseTemporary);
        var stateWithoutImageOrPendingChoice = state(false, false, false);

        assertThat(names(compiler.candidates(callbacks, stateWithoutImageOrPendingChoice)))
                .containsExactlyInAnyOrder("inspect_image", "get_current_weather");
        assertThat(names(compiler.candidates(callbacks, state(true, false, false))))
                .containsExactlyInAnyOrder("inspect_image", "get_current_weather");
        assertThat(names(compiler.candidates(callbacks, state(true, true, false))))
                .containsExactlyInAnyOrder(
                        "inspect_image", "get_current_weather", "select_temporary_garment_candidate");
    }

    @Test
    void externalCompanionToolRequiresVerifiedExternalAnchorState() {
        ToolCallback external = callback("recommend_external_companion_garments");
        var noAnchor = new AgentCapabilityCompiler.RequestState(true, true, false,
                false, true, false, false, false, false, false,
                false, Set.of());
        var verifiedAnchor = new AgentCapabilityCompiler.RequestState(true, false, false,
                false, true, false, false, false, false, false,
                true, Set.of());
        assertThat(names(compiler.candidates(List.of(external), noAnchor))).isEmpty();
        assertThat(names(compiler.candidates(List.of(external), verifiedAnchor)))
                .containsExactly("recommend_external_companion_garments");
    }

    @Test
    void externalBoardCompositionIsReadOnlyButStillRequiresVerifiedCandidateState() {
        ToolCallback compose = callback("compose_external_outfit_board");
        LlmToolRoutePlanner.Plan plan = new LlmToolRoutePlanner.Plan(
                LlmToolRoutePlanner.Decision.ROUTE, List.of("compose_external_outfit_board"), "",
                "OUTFIT_BOARD", "OUTFIT_BOARD", Set.of(), List.of(),
                "EXTERNAL_CANDIDATE", "UNSPECIFIED", null, List.of(), false, 1.0);

        var missingCandidate = compiler.compile(List.of(compose), plan,
                new AgentCapabilityCompiler.RequestState(true, false, false,
                        false, false, false, false, false, false, false, false, Set.of()));
        assertThat(missingCandidate.authorizedTools()).isEmpty();
        assertThat(missingCandidate.rejectedTools())
                .containsEntry("compose_external_outfit_board", "MISSING_EXTERNAL_CANDIDATE_STATE");

        var verifiedCandidate = compiler.compile(List.of(compose), plan,
                new AgentCapabilityCompiler.RequestState(true, false, false,
                        false, true, false, false, false, false, false, true, Set.of()));
        assertThat(verifiedCandidate.authorizedTools()).containsExactly("compose_external_outfit_board");
        assertThat(AgentToolCatalog.find("compose_external_outfit_board").orElseThrow().risk())
                .isEqualTo(AgentToolCatalog.Risk.READ_ONLY);
    }

    @Test
    void modelProposalCannotOverrideTemporaryWorkflowState() {
        ToolCallback compose = callback("compose_temporary_garment_outfit_board");
        LlmToolRoutePlanner.Plan plan = plan("compose_temporary_garment_outfit_board");

        var denied = compiler.compile(List.of(compose), plan, state(true, false, false));
        assertThat(denied.authorizedTools()).isEmpty();
        assertThat(denied.rejectedTools())
                .containsEntry("compose_temporary_garment_outfit_board", "MISSING_EXTERNAL_CANDIDATE_STATE");

        var allowed = compiler.compile(List.of(compose), plan, state(true, false, true,
                Set.of("compose_temporary_garment_outfit_board")));
        assertThat(allowed.authorizedTools()).containsExactly("compose_temporary_garment_outfit_board");
    }

    @Test
    void planningCanSeeStateEligibleWriteButExecutionStillNeedsBackendAuthorization() {
        ToolCallback write = callback("save_person_tryon_template");
        var state = new AgentCapabilityCompiler.RequestState(true, true, false,
                false, false, false, false, false, false, false, Set.of());

        assertThat(names(compiler.candidates(List.of(write), state)))
                .containsExactly("save_person_tryon_template");
        var denied = compiler.compile(List.of(write), plan("save_person_tryon_template"), state);
        assertThat(denied.rejectedTools())
                .containsEntry("save_person_tryon_template", "WRITE_NOT_AUTHORIZED_BY_BACKEND_STATE");
    }

    @Test
    void historicalImageInspectionNeedsUserScopeRatherThanANewAttachment() {
        ToolCallback inspect = callback("inspect_image");
        var result = compiler.compile(List.of(inspect), plan("inspect_image"),
                new AgentCapabilityCompiler.RequestState(true, false, false,
                        false, false, false, false, false, false, false, Set.of()));

        assertThat(result.callbacks()).containsExactly(inspect);
        var anonymous = compiler.compile(List.of(inspect), plan("inspect_image"),
                new AgentCapabilityCompiler.RequestState(false, false, false,
                        false, false, false, false, false, false, false, Set.of()));
        assertThat(anonymous.callbacks()).isEmpty();
        assertThat(anonymous.rejectedTools()).containsEntry("inspect_image", "MISSING_USER_SCOPE");
    }

    @Test
    void temporaryTryOnRequiresExplicitImageIntentCandidateTemplateAndBackendAuthorization() {
        ToolCallback tryOn = callback("virtual_try_on_temporary_outfit");
        var state = new AgentCapabilityCompiler.RequestState(true, false, false,
                false, true, false, false, true, false, false,
                Set.of("virtual_try_on_temporary_outfit"));

        var noImageIntent = compiler.compile(List.of(tryOn), plan("virtual_try_on_temporary_outfit"), state);
        assertThat(noImageIntent.authorizedTools()).isEmpty();
        assertThat(noImageIntent.rejectedTools())
                .containsEntry("virtual_try_on_temporary_outfit", "IMAGE_GENERATION_NOT_IN_ROUTE_PLAN");

        var explicitIntent = compiler.compile(List.of(tryOn),
                planWithImageIntent("virtual_try_on_temporary_outfit"), state);
        assertThat(explicitIntent.authorizedTools()).containsExactly("virtual_try_on_temporary_outfit");

        var missingTemplate = compiler.compile(List.of(tryOn),
                planWithImageIntent("virtual_try_on_temporary_outfit"),
                new AgentCapabilityCompiler.RequestState(true, false, false,
                        false, true, false, false, false, false, false,
                        Set.of("virtual_try_on_temporary_outfit")));
        assertThat(missingTemplate.rejectedTools())
                .containsEntry("virtual_try_on_temporary_outfit", "MISSING_PERSON_TEMPLATE");

        var missingBackendAuthorization = compiler.compile(List.of(tryOn),
                planWithImageIntent("virtual_try_on_temporary_outfit"),
                new AgentCapabilityCompiler.RequestState(true, false, false,
                        false, true, false, false, true, false, false, Set.of()));
        assertThat(missingBackendAuthorization.rejectedTools())
                .containsEntry("virtual_try_on_temporary_outfit", "EXTERNAL_EFFECT_NOT_AUTHORIZED_BY_BACKEND_STATE");
    }

    @Test
    void temporaryTryOnCanUseTheSingleFreshPersonPhotoAsItsTemplate() {
        ToolCallback tryOn = callback("virtual_try_on_temporary_outfit");
        var state = new AgentCapabilityCompiler.RequestState(true, true, false,
                false, true, false, false, false, false, false,
                Set.of("virtual_try_on_temporary_outfit"));

        try (CurrentVisualTurn.Scope ignored = CurrentVisualTurn.open(
                true, false, List.of(), List.of(new CurrentVisualTurn.Image("img_person", 1)))) {
            assertThat(names(compiler.candidates(List.of(tryOn), state)))
                    .containsExactly("virtual_try_on_temporary_outfit");
            assertThat(compiler.compile(List.of(tryOn),
                    planWithImageIntent("virtual_try_on_temporary_outfit"), state).authorizedTools())
                    .containsExactly("virtual_try_on_temporary_outfit");
        }
        assertThat(names(compiler.candidates(List.of(tryOn), state))).isEmpty();
    }

    @Test
    void confirmedStorefrontTryOnPhotoMayAuthorizeSelectedOutfitToolWithoutOldTemplate() {
        ToolCallback tryOn = callback("virtual_try_on_selected_outfit");
        var state = new AgentCapabilityCompiler.RequestState(true, true, false,
                true, false, false, false, false, false, false,
                false, Set.of("virtual_try_on_selected_outfit"));
        LlmToolRoutePlanner.Plan plan = semanticPlan("TRY_ON_SELECTED_OUTFIT", "TRY_ON_SELECTED_OUTFIT",
                "virtual_try_on_selected_outfit");

        try (CurrentVisualTurn.Scope visual = CurrentVisualTurn.open(true, false, List.of(),
                     List.of(new CurrentVisualTurn.Image("person-photo", 1)));
             CurrentAgentWorkflowIntent.Scope intent = CurrentAgentWorkflowIntent.open(
                     CurrentAgentWorkflowIntent.TRY_ON_SELECTED_OUTFIT, "board-request")) {
            assertThat(names(compiler.candidates(List.of(tryOn), state)))
                    .containsExactly("virtual_try_on_selected_outfit");
            assertThat(compiler.compile(List.of(tryOn), plan, state).authorizedTools())
                    .containsExactly("virtual_try_on_selected_outfit");
        }

        try (CurrentVisualTurn.Scope visual = CurrentVisualTurn.open(true, false, List.of(),
                List.of(new CurrentVisualTurn.Image("person-photo", 1)))) {
            assertThat(names(compiler.candidates(List.of(tryOn), state))).isEmpty();
        }
    }

    @Test
    void structuredIntentMustMatchTheSelectedTemporaryTerminalTool() {
        var board = callback("compose_temporary_garment_outfit_board");
        var state = new AgentCapabilityCompiler.RequestState(true, false, false,
                false, true, false, true, true, false, false,
                Set.of("compose_temporary_garment_outfit_board"));
        var tryOnIntent = semanticPlan("TRY_ON_TEMPORARY_OUTFIT", "TRY_ON_TEMPORARY_OUTFIT",
                "compose_temporary_garment_outfit_board");

        var result = compiler.compile(List.of(board), tryOnIntent, state);

        assertThat(result.authorizedTools()).isEmpty();
        assertThat(result.rejectedTools()).containsEntry(
                "compose_temporary_garment_outfit_board",
                "TOOL_INTENT_MISMATCH_TRY_ON_REQUIRES_VIRTUAL_TRY_ON");
    }

    private static AgentCapabilityCompiler.RequestState state(
            boolean image, boolean pendingSelection, boolean boardAvailable
    ) {
        return state(image, pendingSelection, boardAvailable, Set.of());
    }

    private static AgentCapabilityCompiler.RequestState state(
            boolean image, boolean pendingSelection, boolean boardAvailable,
            Set<String> authorizedRiskyTools
    ) {
        return new AgentCapabilityCompiler.RequestState(true, image, image,
                false, boardAvailable || pendingSelection, pendingSelection, boardAvailable,
                false, false, false, authorizedRiskyTools);
    }

    private static LlmToolRoutePlanner.Plan plan(String... names) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(names), "", "TEST", "TEST", Set.of(), List.of(),
                "UNSPECIFIED", "UNSPECIFIED", null, List.of(), false, 1.0);
    }

    private static LlmToolRoutePlanner.Plan planWithImageIntent(String... names) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(names), "", "TEST", "TEST", Set.of(), List.of(),
                "UNSPECIFIED", "UNSPECIFIED", null, List.of(), true, 1.0);
    }

    private static LlmToolRoutePlanner.Plan semanticPlan(String intent, String action, String... names) {
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,
                List.of(names), "", intent, action, Set.of(), List.of(),
                "TEMPORARY_IMAGE", "UNSPECIFIED", null, List.of(), true, 1.0);
    }

    private static Set<String> names(List<ToolCallback> callbacks) {
        return callbacks.stream().map(value -> value.getToolDefinition().name())
                .collect(java.util.stream.Collectors.toSet());
    }

    private static ToolCallback callback(String name) {
        ToolCallback callback = mock(ToolCallback.class);
        when(callback.getToolDefinition()).thenReturn(ToolDefinition.builder()
                .name(name).description(name).inputSchema("{}").build());
        return callback;
    }
}
