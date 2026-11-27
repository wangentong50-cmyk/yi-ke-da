package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** Validates model-supplied references against owned, versioned backend facts. */
public final class AgentRoutePlanValidator {
    private AgentRoutePlanValidator() { }

    /**
     * Repairs only the identity binding of a model-planned current-photo search. When vision has
     * produced exactly one backend-owned garment for this upload, the planner does not need to
     * echo its opaque ID perfectly. The target and action remain entirely from the LLM RoutePlan;
     * ambiguous or multi-garment uploads are left untouched for clarification.
     */
    public static LlmToolRoutePlanner.Plan bindSoleCurrentUploadGarment(
            LlmToolRoutePlanner.Plan plan, CurrentVisualTurn.State visualTurn) {
        CurrentVisualTurn.State turn = visualTurn == null ? CurrentVisualTurn.current() : visualTurn;
        if (plan == null || !plan.selectedTools().contains("search_temporary_garment_candidates")
                || !"TEMPORARY_IMAGE".equals(plan.source()) || !turn.userUpload()
                || turn.garments().size() != 1) return plan;
        CurrentVisualTurn.Garment current = turn.garments().getFirst();
        LlmToolRoutePlanner.Reference exact = new LlmToolRoutePlanner.Reference(
                "TEMPORARY_GARMENT", current.referenceId(), current.assetId(), current.version());
        if (plan.references().size() == 1 && plan.references().getFirst().equals(exact)) return plan;
        return plan.withReferences(List.of(exact));
    }

    /** Checks that a garment search uses the exact model-selected, owned garment. */
    public static String garmentSearchProblem(LlmToolRoutePlanner.Plan plan,
            List<LlmToolRoutePlanner.Reference> owned, CurrentVisualTurn.State visualTurn) {
        if (plan == null || !plan.selectedTools().contains("search_temporary_garment_candidates")) {
            return "";
        }
        CurrentVisualTurn.State turn = visualTurn == null ? CurrentVisualTurn.current() : visualTurn;
        if (!"TEMPORARY_IMAGE".equals(plan.source())) return "GARMENT_SEARCH_SOURCE_MISMATCH";
        List<LlmToolRoutePlanner.Reference> garments = owned == null ? List.of() : owned.stream()
                .filter(reference -> "TEMPORARY_GARMENT".equals(reference.type())).toList();
        if (garments.size() != 1) return "GARMENT_SEARCH_REQUIRES_ONE_OWNED_REFERENCE";
        if (turn.userUpload() && turn.garments().stream().noneMatch(current ->
                current.referenceId().equals(garments.getFirst().id())
                        && current.assetId().equals(garments.getFirst().assetId())
                        && current.version() == garments.getFirst().version())) {
            return "GARMENT_SEARCH_REFERENCE_NOT_IN_CURRENT_UPLOAD";
        }
        return "";
    }

    public static boolean referencesValid(
            LlmToolRoutePlanner.Plan plan, String userId, LocalImageAssetStore images,
            TemporaryGarmentReferenceStore temporary,
            FashionCoreService wardrobe, FashionWardrobeIngestionService ingestion,
            ImageAssetMetadataStore metadata
    ) {
        if (plan == null || userId == null || userId.isBlank()) return false;
        return ownedReferences(plan, userId, images, temporary, wardrobe, ingestion, metadata).size()
                == plan.references().size();
    }

    /** References are hints to the planner; only backend-owned hints are forwarded to the main Agent. */
    public static List<LlmToolRoutePlanner.Reference> ownedReferences(
            LlmToolRoutePlanner.Plan plan, String userId, LocalImageAssetStore images,
            TemporaryGarmentReferenceStore temporary, FashionCoreService wardrobe,
            FashionWardrobeIngestionService ingestion, ImageAssetMetadataStore metadata
    ) {
        if (plan == null || userId == null || userId.isBlank()) return List.of();
        List<LlmToolRoutePlanner.Reference> owned = new ArrayList<>();
        for (LlmToolRoutePlanner.Reference reference : plan.references()) {
            if (valid(reference, userId, images, temporary, wardrobe, ingestion, metadata)) {
                owned.add(reference);
            }
        }
        return List.copyOf(owned);
    }

    private static boolean valid(
            LlmToolRoutePlanner.Reference reference, String userId, LocalImageAssetStore images,
            TemporaryGarmentReferenceStore temporary,
            FashionCoreService wardrobe, FashionWardrobeIngestionService ingestion,
            ImageAssetMetadataStore metadata
    ) {
        if (reference == null) return false;
        try {
            return switch (reference.type()) {
                case "IMAGE_ASSET" -> QuotedImageContext.current()!=null&&images!=null
                    &&QuotedImageContext.matches(reference.assetId(),reference.version())
                    &&images.find(userId,reference.assetId(),reference.version()).isPresent();
                case "TEMPORARY_IMAGE" -> temporaryImage(reference, userId, images, metadata);
                case "TEMPORARY_GARMENT" -> temporaryGarment(reference, userId, images, temporary);
                case "CANDIDATE" -> candidate(reference, userId, ingestion)
                        || externalCandidate(reference, userId, images, temporary);
                case "EXTERNAL_CANDIDATE" -> externalCandidate(reference, userId, images, temporary);
                case "WARDROBE_ITEM" -> wardrobeItem(reference, userId, wardrobe);
                default -> false;
            };
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean temporaryImage(LlmToolRoutePlanner.Reference reference, String userId,
                                          LocalImageAssetStore images, ImageAssetMetadataStore metadata) {
        String assetId = reference.assetId().isBlank() ? reference.id() : reference.assetId();
        if (images == null || metadata == null || assetId.isBlank() || reference.version() < 1) return false;
        if (images.find(userId, assetId, reference.version()).isEmpty()) return false;
        return metadata.recentTemporary(userId, Instant.now(), 500).stream()
                .anyMatch(image -> assetId.equals(image.assetId()) && reference.version() == image.version());
    }

    private static boolean temporaryGarment(LlmToolRoutePlanner.Reference reference, String userId,
                                            LocalImageAssetStore images, TemporaryGarmentReferenceStore temporary) {
        if (reference.id().isBlank() || images == null || temporary == null) return false;
        return temporary.find(userId, reference.id(), images)
                .filter(found -> reference.assetId().isBlank() || reference.assetId().equals(found.assetId()))
                .filter(found -> reference.version() == 0 || reference.version() == found.version())
                .isPresent();
    }

    private static boolean candidate(LlmToolRoutePlanner.Reference reference, String userId,
                                     FashionWardrobeIngestionService ingestion) {
        if (reference.id().isBlank() || ingestion == null) return false;
        boolean active = ingestion.activeWorkflowCandidates(userId).stream()
                .anyMatch(value -> value.id().equals(reference.id())
                        && value.expiresAt() != null && value.expiresAt().isAfter(Instant.now()));
        if (!active) return false;
        if (reference.assetId().isBlank()) return reference.version() == 0;
        if (reference.version() < 1) return false;
        return ingestion.candidatesForPhoto(userId, reference.assetId(), reference.version()).stream()
                .anyMatch(value -> value.id().equals(reference.id()));
    }

    private static boolean externalCandidate(
            LlmToolRoutePlanner.Reference reference, String userId,
            LocalImageAssetStore images, TemporaryGarmentReferenceStore temporary
    ) {
        if(RetainedGarmentContext.matches(userId,reference))return true;
        if (images == null || temporary == null) return false;
        List<TemporaryGarmentReferenceStore.ExternalCandidate> candidates =
                temporary.pendingExternalCandidates(userId, images);
        if (candidates == null) candidates = List.of();
        for (int index = 0; index < candidates.size(); index++) {
            if (matchesExternal(reference, candidates.get(index), index + 1)) return true;
        }
        var selected = temporary.selectedExternalCandidate(userId);
        if (selected == null) return false;
        return selected.isPresent() && matchesExternal(reference, selected.get(),
                temporary.selectedExternalCandidateOrdinal(userId).orElse(0));
    }

    private static boolean matchesExternal(
            LlmToolRoutePlanner.Reference reference,
            TemporaryGarmentReferenceStore.ExternalCandidate candidate, int ordinal
    ) {
        if (candidate == null) return false;
        String id = reference.id();
        boolean idMatches = id.isBlank() || id.equals(candidate.candidateCode())
                || id.equals(candidate.imageAssetId())
                || (ordinal > 0 && (id.equals(Integer.toString(ordinal))
                || id.equals("候选" + ordinal)));
        return idMatches
                && (reference.assetId().isBlank() || reference.assetId().equals(candidate.imageAssetId()))
                && (reference.version() == 0 || reference.version() == candidate.imageAssetVersion());
    }

    private static boolean wardrobeItem(LlmToolRoutePlanner.Reference reference, String userId,
                                        FashionCoreService wardrobe) {
        if (reference.id().isBlank() || wardrobe == null) return false;
        long itemId = Long.parseLong(reference.id());
        if (itemId < 1 || wardrobe.ownedWardrobeItem(userId, itemId).isEmpty()) return false;
        if (reference.assetId().isBlank()) return reference.version() == 0;
        if (reference.version() < 1) return false;
        return wardrobe.primaryWardrobeImage(userId, itemId)
                .filter(image -> reference.assetId().equals(image.assetId())
                        && reference.version() == image.version()).isPresent();
    }
}
