package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator;
import com.example.ykdsummer.ai.orchestration.AgentTaskContract;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionCoreService;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.persistence.FashionWardrobeIngestionRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Validates personal-wardrobe candidate identity and draft versions against
 * the authoritative user-scoped repository. Public catalog candidates use a
 * different identity space and are intentionally not checked here.
 */
@Service
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public final class FashionWardrobeAgentEvidenceValidator implements AgentEvidenceValidator {
    private final FashionWardrobeIngestionRepository wardrobe;
    private final FashionDatasetCandidateService references;
    private final FashionCoreService wardrobeItems;

    @Autowired
    public FashionWardrobeAgentEvidenceValidator(
            FashionWardrobeIngestionRepository wardrobe,
            ObjectProvider<FashionDatasetCandidateService> references,
            ObjectProvider<FashionCoreService> wardrobeItems
    ) {
        this(wardrobe, references == null ? null : references.getIfAvailable(),
                wardrobeItems == null ? null : wardrobeItems.getIfAvailable());
    }

    public FashionWardrobeAgentEvidenceValidator(FashionWardrobeIngestionRepository wardrobe) {
        this(wardrobe, (FashionDatasetCandidateService) null, (FashionCoreService) null);
    }

    FashionWardrobeAgentEvidenceValidator(FashionWardrobeIngestionRepository wardrobe,
                                           FashionDatasetCandidateService references) {
        this(wardrobe, references, null);
    }

    FashionWardrobeAgentEvidenceValidator(FashionWardrobeIngestionRepository wardrobe,
                                           FashionDatasetCandidateService references,
                                           FashionCoreService wardrobeItems) {
        this.wardrobe = wardrobe;
        this.references = references;
        this.wardrobeItems = wardrobeItems;
    }

    @Override
    public Validation validate(String userId, AgentTaskContract.Role role, List<String> candidateRefs,
                               List<String> evidenceIds) {
        return validate(userId, role, candidateRefs, evidenceIds, "PERSONAL_WARDROBE");
    }

    @Override
    public Validation validate(String userId, AgentTaskContract.Role role, List<String> candidateRefs,
                               List<String> evidenceIds, String sourceNamespace) {
        if (role != AgentTaskContract.Role.RETRIEVER || candidateRefs == null || candidateRefs.isEmpty()) {
            return new Validation(candidateRefs, evidenceIds, List.of(), false);
        }
        if ("PUBLIC_REFERENCE".equals(sourceNamespace)) return validatePublic(candidateRefs, evidenceIds);
        if (!"PERSONAL_WARDROBE".equals(sourceNamespace)) {
            return new Validation(candidateRefs, evidenceIds, List.of(), false);
        }
        List<String> accepted = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (String reference : candidateRefs) {
            ParsedReference parsed = ParsedReference.parse(reference);
            if (parsed == null) {
                warnings.add("candidate_reference_invalid");
                continue;
            }
            // search_wardrobe returns durable numeric wardrobe-item ids, while
            // the photo intake workflow returns UUID-like draft candidate ids.
            // Do not send the former through the draft repository's UUID parser.
            var candidate = java.util.Optional.<com.example.ykdsummer.fashion.domain.ClothingCandidate>empty();
            if (!looksLikeWardrobeItemId(parsed.candidateId())) {
                try {
                    candidate = wardrobe.candidate(userId, parsed.candidateId());
                } catch (IllegalArgumentException ignored) {
                    // A malformed draft reference is simply not owned evidence.
                }
            }
            if (candidate.isPresent()) {
                if (parsed.version() != null) {
                    List<GarmentDraftVersion> versions = wardrobe.draftVersions(userId, parsed.candidateId());
                    boolean exists = versions.stream().anyMatch(value -> value.versionNumber() == parsed.version());
                    if (!exists) {
                        warnings.add("candidate_version_not_found");
                        continue;
                    }
                }
                accepted.add(parsed.normalized());
                continue;
            }
            if (acceptOwnedWardrobeItem(userId, parsed)) {
                accepted.add(parsed.normalized());
            } else if (ownedWardrobeItemExists(userId, parsed)) {
                warnings.add("candidate_version_not_found");
            } else {
                warnings.add("candidate_not_owned_or_missing");
            }
        }
        return new Validation(accepted, evidenceIds, List.copyOf(new java.util.LinkedHashSet<>(warnings)), true);
    }

    private Validation validatePublic(List<String> candidateRefs, List<String> evidenceIds) {
        if (references == null) return new Validation(candidateRefs, evidenceIds, List.of(), false);
        List<String> accepted = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (String reference : candidateRefs) {
            ParsedReference parsed = ParsedReference.parse(reference);
            if (parsed == null) {
                warnings.add("external_candidate_reference_invalid");
                continue;
            }
            var candidate = references.findByCandidateCode(parsed.candidateId());
            if (candidate.isEmpty()) {
                warnings.add("external_candidate_missing");
                continue;
            }
            FashionExternalCandidate value = candidate.get();
            if (parsed.version() != null && value.imageAssetVersion() != parsed.version()) {
                warnings.add("external_candidate_version_not_found");
                continue;
            }
            accepted.add(parsed.normalized());
        }
        return new Validation(accepted, evidenceIds,
                List.copyOf(new java.util.LinkedHashSet<>(warnings)), true);
    }

    private boolean acceptOwnedWardrobeItem(String userId, ParsedReference parsed) {
        if (!ownedWardrobeItemExists(userId, parsed)) return false;
        long itemId = Long.parseLong(parsed.candidateId());
        if (parsed.version() == null) return true;
        return wardrobeItems.primaryWardrobeImage(userId, itemId)
                .map(image -> image.version() == parsed.version())
                .orElse(false);
    }

    private boolean ownedWardrobeItemExists(String userId, ParsedReference parsed) {
        if (wardrobeItems == null || !looksLikeWardrobeItemId(parsed.candidateId())) return false;
        try {
            return wardrobeItems.ownedWardrobeItem(userId, Long.parseLong(parsed.candidateId())).isPresent();
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean looksLikeWardrobeItemId(String candidateId) {
        return candidateId != null && candidateId.matches("[0-9]{1,19}");
    }

    private record ParsedReference(String candidateId, Integer version) {
        private static ParsedReference parse(String value) {
            if (value == null || value.isBlank()) return null;
            String normalized = value.strip();
            int marker = normalized.toLowerCase(Locale.ROOT).lastIndexOf("@v");
            if (marker < 1 || marker == normalized.length() - 2) {
                return marker < 0 ? new ParsedReference(normalized, null) : null;
            }
            try {
                int version = Integer.parseInt(normalized.substring(marker + 2));
                return version < 1 ? null : new ParsedReference(normalized.substring(0, marker), version);
            } catch (NumberFormatException ignored) {
                return null;
            }
        }

        private String normalized() {
            return version == null ? candidateId : candidateId + "@v" + version;
        }
    }
}
