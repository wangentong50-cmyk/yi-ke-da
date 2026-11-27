package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog.Evidence;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog.Risk;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * Compiles a model-proposed plan against request-scoped backend facts.
 *
 * <p>This class deliberately does not inspect user wording. The model proposes
 * the semantic action; this compiler only checks catalog metadata, evidence,
 * user scope, image availability, and temporary-workflow state.</p>
 */
@Component
public final class AgentCapabilityCompiler {

    public List<ToolCallback> candidates(List<ToolCallback> callbacks, RequestState state) {
        if (callbacks == null || callbacks.isEmpty() || state == null) return List.of();
        return callbacks.stream()
                .filter(callback -> callback != null && callback.getToolDefinition() != null)
                .filter(callback -> AgentToolCatalog.find(callback.getToolDefinition().name())
                        .map(definition -> denialReason(definition, state) == null)
                        .orElse(false))
                .toList();
    }

    public Result compile(
            List<ToolCallback> callbacks,
            LlmToolRoutePlanner.Plan plan,
            RequestState state
    ) {
        if (plan == null || state == null) {
            return new Result(List.of(), Map.of(), Set.of());
        }

        Map<String, ToolCallback> byName = new LinkedHashMap<>();
        for (ToolCallback callback : callbacks == null ? List.<ToolCallback>of() : callbacks) {
            if (callback != null && callback.getToolDefinition() != null) {
                byName.put(callback.getToolDefinition().name(), callback);
            }
        }
        List<ToolCallback> authorized = new ArrayList<>();
        Map<String, String> rejected = new LinkedHashMap<>();
        Set<String> selected = new LinkedHashSet<>();
        for (String name : plan.selectedTools()) {
            ToolCallback callback = byName.get(name);
            AgentToolCatalog.Definition definition = AgentToolCatalog.find(name).orElse(null);
            if (callback == null || definition == null) {
                rejected.put(name, "UNKNOWN_OR_UNAVAILABLE_TOOL");
                continue;
            }
            String denial = denialReason(definition, state);
            if (denial == null) denial = planAuthorizationReason(definition, plan, state);
            if (denial != null) {
                rejected.put(name, denial);
                continue;
            }
            authorized.add(callback);
            selected.add(name);
        }
        if(rejected.isEmpty()){
            var eligible=new LinkedHashSet<String>();
            byName.forEach((name,callback)->AgentToolCatalog.find(name).filter(d->denialReason(d,state)==null&&planAuthorizationReason(d,plan,state)==null).ifPresent(d->eligible.add(name)));
            AgentPlanCapabilityCoverage.check(plan,selected,eligible).ifPresent(gap->rejected.put("$plan",gap.feedback()));
        }
        return new Result(List.copyOf(authorized), Map.copyOf(rejected), Set.copyOf(selected));
    }

    private static String candidateRiskAuthorizationReason(
            AgentToolCatalog.Definition definition,
            RequestState state
    ) {
        if (definition.risk() == Risk.READ_ONLY) return null;
        if (state.authorizedRiskyTools().contains(definition.name())) return null;
        return definition.risk() == Risk.USER_DATA_WRITE
                ? "WRITE_NOT_AUTHORIZED_BY_BACKEND_STATE"
                : "EXTERNAL_EFFECT_NOT_AUTHORIZED_BY_BACKEND_STATE";
    }

    private static String planAuthorizationReason(
            AgentToolCatalog.Definition definition,
            LlmToolRoutePlanner.Plan plan,
            RequestState state
    ) {
        String intentMismatch = semanticIntentMismatch(definition.name(), plan);
        if (intentMismatch != null) return intentMismatch;
        String riskDenial = candidateRiskAuthorizationReason(definition, state);
        if (riskDenial != null) return riskDenial;
        if (definition.risk() == Risk.EXTERNAL_SIDE_EFFECT
                && requiresExplicitImageGenerationIntent(definition.name())
                && !plan.generateImage()) {
            return "IMAGE_GENERATION_NOT_IN_ROUTE_PLAN";
        }
        return null;
    }

    /**
     * The planner owns natural-language intent. The compiler only checks that
     * the selected terminal tool agrees with the planner's structured intent;
     * it never inspects the user's wording or performs keyword routing.
     */
    private static String semanticIntentMismatch(String toolName, LlmToolRoutePlanner.Plan plan) {
        if (plan == null) return null;
        String intent = normalized(plan.intent());
        String action = normalized(plan.action());
        boolean tryOnIntent = semanticLabel(intent, "TRY_ON", "TRY_ON_TEMPORARY_OUTFIT",
                "TRY_ON_SELECTED_OUTFIT", "VIRTUAL_TRY_ON")
                || semanticLabel(action, "TRY_ON", "TRY_ON_TEMPORARY_OUTFIT",
                "TRY_ON_SELECTED_OUTFIT", "VIRTUAL_TRY_ON");
        boolean boardIntent = semanticLabel(intent, "OUTFIT_BOARD", "COMPOSE_OUTFIT_BOARD")
                || semanticLabel(action, "OUTFIT_BOARD", "COMPOSE_OUTFIT_BOARD");
        if (toolName.equals("compose_temporary_garment_outfit_board") && tryOnIntent && !boardIntent) {
            return "TOOL_INTENT_MISMATCH_TRY_ON_REQUIRES_VIRTUAL_TRY_ON";
        }
        if ((toolName.equals("virtual_try_on_temporary_outfit")
                || toolName.equals("virtual_try_on_selected_outfit")) && boardIntent && !tryOnIntent) {
            return "TOOL_INTENT_MISMATCH_BOARD_REQUIRES_OUTFIT_BOARD";
        }
        return null;
    }

    private static String normalized(String value) {
        return value == null ? "" : value.strip().toUpperCase(java.util.Locale.ROOT);
    }

    private static boolean semanticLabel(String value, String... allowed) {
        if (value.isBlank() || allowed == null) return false;
        for (String candidate : allowed) {
            if (value.equals(candidate)) return true;
        }
        return false;
    }

    private static boolean requiresExplicitImageGenerationIntent(String toolName) {
        return switch (toolName) {
            case "generate_image", "create_image_revision", "create_multi_image_revision",
                    "try_on_quoted_outfit",
                    "virtual_try_on_selected_outfit", "replace_selected_outfit_garment",
                    "virtual_try_on_wardrobe_item", "virtual_try_on_temporary_outfit",
                    "retry_temporary_outfit_tryon" -> true;
            default -> false;
        };
    }

    private static String denialReason(AgentToolCatalog.Definition definition, RequestState state) {
        String name = definition.name();
        if(name.equals("search_quoted_companions")&&!QuotedImageContext.scoped()&&GarmentTaskContext.available()==null&&!ConfirmedPhotoMatchContext.hasVerifiedOutfitPlan())return "MISSING_OWNED_GARMENT_TASK";
        if(Set.of("list_retained_garments","compose_retained_outfit").contains(name)
                &&!RetainedGarmentContext.available())return "MISSING_OWNED_RETAINED_GARMENTS";
        if(Set.of("resolve_quoted_garments","compose_quoted_outfit","try_on_quoted_outfit").contains(name)
                &&(!QuotedImageContext.scoped()||!QuotedImageContext.permits(name)))return "MISSING_OWNED_QUOTED_GARMENTS";
        if (definition.requiredEvidence().contains(Evidence.USER_SCOPE) && !state.userScoped()) {
            return "MISSING_USER_SCOPE";
        }
        if (definition.requiredEvidence().contains(Evidence.CURRENT_IMAGE) && !state.currentImage()) {
            return "MISSING_CURRENT_IMAGE";
        }
        if (definition.requiredEvidence().contains(Evidence.REFERENCE_IMAGES) && !state.referenceImages()) {
            return "MISSING_REFERENCE_IMAGES";
        }
        if (definition.requiredEvidence().contains(Evidence.SELECTED_OUTFIT) && !state.selectedOutfit()) {
            return "MISSING_SELECTED_OUTFIT";
        }
        if (definition.requiredEvidence().contains(Evidence.EXTERNAL_CANDIDATE)
                && !state.temporaryCandidateAvailable()
                && !(name.equals("recommend_external_companion_garments")&&RetainedGarmentContext.available())) {
            return "MISSING_EXTERNAL_CANDIDATE_STATE";
        }
        boolean canSaveCurrentPersonForTemporaryTryOn =
                name.equals("virtual_try_on_temporary_outfit")
                        && CurrentVisualTurn.current().userUpload()
                        && CurrentVisualTurn.current().uploadedImages().size() == 1;
        boolean trustedStorefrontTryOnPhoto = name.equals("virtual_try_on_selected_outfit")
                && CurrentAgentWorkflowIntent.isTryOnSelectedOutfit()
                && CurrentVisualTurn.current().userUpload()
                && CurrentVisualTurn.current().uploadedImages().size() == 1;
        if (definition.requiredEvidence().contains(Evidence.PERSON_TEMPLATE)
                && !trustedStorefrontTryOnPhoto
                && !state.personTemplate() && !canSaveCurrentPersonForTemporaryTryOn) {
            return "MISSING_PERSON_TEMPLATE";
        }
        if (definition.requiredEvidence().contains(Evidence.WARDROBE_CANDIDATE)
                && !state.wardrobeCandidate()) {
            return "MISSING_WARDROBE_CANDIDATE";
        }
        if (definition.requiredEvidence().contains(Evidence.WARDROBE_ITEM) && !state.wardrobeItem()) {
            return "MISSING_WARDROBE_ITEM";
        }

        if (name.equals("select_temporary_garment_candidate") && !state.pendingTemporarySelection()) {
            return "NO_PENDING_TEMPORARY_SELECTION";
        }
        if (name.equals("compose_temporary_garment_outfit_board")
                && !state.temporaryBoardAvailable()) {
            return "TEMPORARY_BOARD_STATE_NOT_READY";
        }
        if (name.equals("recommend_external_companion_garments")
                && !state.externalAnchorAvailable()) {
            return "MISSING_VERIFIED_EXTERNAL_ANCHOR";
        }
        if (definition.risk() == Risk.EXTERNAL_SIDE_EFFECT
                && (name.equals("create_image_revision") || name.equals("create_multi_image_revision"))
                && !state.currentImage() && !state.referenceImages()) {
            return "MISSING_IMAGE_FOR_EXTERNAL_EFFECT";
        }
        return null;
    }

    public record RequestState(
            boolean userScoped,
            boolean currentImage,
            boolean referenceImages,
            boolean selectedOutfit,
            boolean temporaryCandidateAvailable,
            boolean pendingTemporarySelection,
            boolean temporaryBoardAvailable,
            boolean personTemplate,
            boolean wardrobeCandidate,
            boolean wardrobeItem,
            boolean externalAnchorAvailable,
            Set<String> authorizedRiskyTools
    ) {
        public RequestState(boolean userScoped, boolean currentImage, boolean referenceImages,
                            boolean selectedOutfit, boolean temporaryCandidateAvailable,
                            boolean pendingTemporarySelection, boolean temporaryBoardAvailable,
                            boolean personTemplate, boolean wardrobeCandidate, boolean wardrobeItem,
                            Set<String> authorizedRiskyTools) {
            this(userScoped, currentImage, referenceImages, selectedOutfit,
                    temporaryCandidateAvailable, pendingTemporarySelection,
                    temporaryBoardAvailable, personTemplate, wardrobeCandidate,
                    wardrobeItem, false, authorizedRiskyTools);
        }

        public RequestState {
            authorizedRiskyTools = authorizedRiskyTools == null
                    ? Set.of() : Set.copyOf(authorizedRiskyTools);
        }
    }

    public record Result(
            List<ToolCallback> callbacks,
            Map<String, String> rejectedTools,
            Set<String> authorizedTools
    ) {
        public Result {
            callbacks = callbacks == null ? List.of() : List.copyOf(callbacks);
            rejectedTools = rejectedTools == null ? Map.of() : Map.copyOf(rejectedTools);
            authorizedTools = authorizedTools == null ? Set.of() : Set.copyOf(authorizedTools);
        }
    }
}
