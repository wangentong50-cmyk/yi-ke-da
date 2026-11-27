package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository;
import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor;
import com.example.ykdsummer.fashion.persistence.FashionSentArtifactBindingRepository.FashionSentArtifactBinding;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Short-lived server-side state for a quoted external candidate.
 * The state identifies an external image only; it never creates a personal wardrobe item.
 */
@Component
public class FashionExternalSelectionStore {
    private final Cache<String, Anchor> anchors = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Recommendation> recommendations = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private volatile FashionExternalSelectionRepository durable;

    @Autowired(required = false)
    void setDurable(FashionExternalSelectionRepository durable) {
        this.durable = durable;
    }

    public void selectAnchor(String userId, FashionSentArtifactBinding binding) {
        storeAnchor(userId, binding, true);
    }

    /** Promotes only the exact, currently selected catalog option to the next semantic anchor. */
    public boolean anchorSelectedOption(String userId, String recommendationId, String candidateCode,
            FashionSentArtifactBinding binding) {
        if (!validUser(userId) || blank(recommendationId) || blank(candidateCode) || binding == null) return false;
        Recommendation current = currentRecommendation(userId).orElse(null);
        if (current == null || !current.recommendationId().equals(safe(recommendationId))
                || current.selectedRank() == null) return false;
        boolean isSelected = current.options().stream().anyMatch(option ->
                option.rank() == current.selectedRank() && option.candidateCode().equals(safe(candidateCode)));
        if (!isSelected || !binding.candidateCode().equals(safe(candidateCode))) return false;
        storeAnchor(userId, binding, false);
        return true;
    }

    private void storeAnchor(String userId, FashionSentArtifactBinding binding, boolean clearRecommendation) {
        if (!validUser(userId) || binding == null || binding.candidateCode().isBlank()) return;
        if (clearRecommendation) recommendations.invalidate(userId);
        Anchor anchor = new Anchor(
                binding.candidateCode(), binding.lookReferenceCode(), binding.lookId(), binding.sourceItemIndex(),
                binding.imageSha256(), binding.imageAssetId(), binding.imageAssetVersion(),
                Instant.now(), binding.expiresAt() == null ? Instant.now().plusSeconds(1800) : binding.expiresAt());
        anchors.put(userId, anchor);
        FashionExternalSelectionRepository repository = durable;
        if (repository != null) {
            try {
                repository.saveAnchor(userId, anchor);
            } catch (RuntimeException ignored) {
                // The in-memory state remains usable during a temporary DB outage.
            }
        }
    }

    public Optional<Anchor> currentAnchor(String userId) {
        if (!validUser(userId)) return Optional.empty();
        Anchor value = anchors.getIfPresent(userId);
        if (value != null && value.expiresAt().isAfter(Instant.now())) return Optional.of(value);
        FashionExternalSelectionRepository repository = durable;
        if (repository == null) return Optional.empty();
        try {
            Optional<Anchor> restored = repository.latestAnchor(userId)
                    .filter(anchor -> anchor.expiresAt() != null && anchor.expiresAt().isAfter(Instant.now()));
            restored.ifPresent(anchor -> anchors.put(userId, anchor));
            return restored;
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public String contextFor(String userId) {
        String anchorContext = currentAnchor(userId).map(anchor -> """
                [内部外部候选锚点：仅用于执行检索，不得向用户展示内部编号]
                当前来源=EXTERNAL_CANDIDATE；当前锚点 candidateCode=%s；Look=%s；单品序号=%s。
                规则：用户说“这个/这件”时优先使用当前锚点；用户要求配另一半时不得替换锚点；
                只能从外部候选中检索真实图片，不能把它说成个人衣柜单品或实时商品。
                [/内部外部候选锚点]
                """.formatted(safe(anchor.candidateCode()), safe(anchor.lookReferenceCode()), anchor.sourceItemIndex()))
                .orElse("");
        String recommendationContext = currentRecommendation(userId).map(recommendation -> {
            String options = recommendation.options().stream()
                    .map(option -> option.rank() + "=" + safe(option.candidateCode()))
                    .reduce((left, right) -> left + "," + right).orElse("");
            String selected = recommendation.selectedRank() == null
                    ? "等待用户选择" : "已锁定第" + recommendation.selectedRank() + "套";
            return """
                    [内部外部候选搭配状态：仅用于执行，不得向用户展示内部编号]
                    recommendationId=%s；锚点=%s；候选方案=%s；状态=%s。
                    规则：用户说“第一套/第二套/第N套”只选择当前候选，不重新检索；用户说“这三个都要”表示逐套展示真实候选，不能拼成一套虚构衣服。
                    [/内部外部候选搭配状态]
                    """.formatted(safe(recommendation.recommendationId()),
                    safe(recommendation.anchorCandidateCode()), options, selected);
        }).orElse("");
        return anchorContext + recommendationContext;
    }

    /** Stores the latest server-ranked companion options for this user. */
    public void openRecommendation(String userId, String recommendationId, String anchorCandidateCode,
            List<RecommendationOption> options) {
        if (!validUser(userId) || safe(recommendationId).isBlank() || options == null || options.isEmpty()) return;
        recommendations.put(userId, new Recommendation(
                recommendationId, anchorCandidateCode, options, null,
                Instant.now(), Instant.now().plusSeconds(1800)));
    }

    public Optional<Recommendation> currentRecommendation(String userId) {
        if (!validUser(userId)) return Optional.empty();
        Recommendation value = recommendations.getIfPresent(userId);
        if (value != null && value.expiresAt().isAfter(Instant.now())) return Optional.of(value);
        if (value != null) recommendations.invalidate(userId);
        return Optional.empty();
    }

    /** Restores a server-owned action checkpoint without extending either original expiry. */
    public void restoreActionContext(String userId, Anchor anchor, Recommendation recommendation) {
        if (!validUser(userId)) throw new IllegalArgumentException("本次体验已失效");
        Instant now = Instant.now();
        if (anchor != null && !anchor.expiresAt().isAfter(now)
                || recommendation != null && !recommendation.expiresAt().isAfter(now))
            throw new IllegalArgumentException("之前的选款已过期，请重新选款");
        clear(userId);
        if (anchor != null) {
            anchors.put(userId, anchor);
            if (durable != null) durable.saveAnchor(userId, anchor);
        }
        if (recommendation != null) recommendations.put(userId, recommendation);
    }

    public Optional<Selection> selectOption(String userId, int rank) {
        if (rank < 1 || !validUser(userId)) return Optional.empty();
        Recommendation current = currentRecommendation(userId).orElse(null);
        if (current == null) return Optional.empty();
        RecommendationOption option = current.options().stream()
                .filter(value -> value.rank() == rank).findFirst().orElse(null);
        if (option == null) return Optional.empty();
        recommendations.put(userId, new Recommendation(current.recommendationId(), current.anchorCandidateCode(),
                current.options(), rank, current.createdAt(), current.expiresAt()));
        return Optional.of(new Selection(current.recommendationId(), rank, option.candidateCode()));
    }

    /** Selects an exact external candidate only within the still-active recommendation that rendered it. */
    public Optional<Selection> selectOption(String userId, String recommendationId, String candidateCode) {
        if (!validUser(userId) || safe(recommendationId).isBlank() || safe(candidateCode).isBlank()) {
            return Optional.empty();
        }
        Recommendation current = currentRecommendation(userId).orElse(null);
        if (current == null || !current.recommendationId().equals(safe(recommendationId))) return Optional.empty();
        return current.options().stream()
                .filter(option -> option.candidateCode().equals(safe(candidateCode)))
                .findFirst()
                .flatMap(option -> selectOption(userId, option.rank()));
    }

    public void clear(String userId) {
        if (!validUser(userId)) return;
        anchors.invalidate(userId);
        recommendations.invalidate(userId);
        FashionExternalSelectionRepository repository = durable;
        if (repository != null) {
            try {
                repository.clear(userId);
            } catch (RuntimeException ignored) {
                // Best effort during cleanup; the cache is already cleared.
            }
        }
    }

    /** Removes an exhausted candidate page while retaining a different, verified matching anchor. */
    public void clearRecommendation(String userId) {
        if(validUser(userId))recommendations.invalidate(userId);
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    public record RecommendationOption(int rank, String candidateCode,com.example.ykdsummer.fashion.domain.FashionColorMatch colorMatch) {
        public RecommendationOption(int rank,String candidateCode){this(rank,candidateCode,com.example.ykdsummer.fashion.domain.FashionColorMatch.unspecified());}
        public RecommendationOption {
            colorMatch=colorMatch==null?com.example.ykdsummer.fashion.domain.FashionColorMatch.unspecified():colorMatch;
            rank = Math.max(1, rank);
            candidateCode = safe(candidateCode);
        }
    }

    public record Recommendation(
            String recommendationId,
            String anchorCandidateCode,
            List<RecommendationOption> options,
            Integer selectedRank,
            Instant createdAt,
            Instant expiresAt
    ) {
        public Recommendation {
            recommendationId = safe(recommendationId);
            anchorCandidateCode = safe(anchorCandidateCode);
            options = options == null ? List.of() : List.copyOf(options);
        }
    }

    public record Selection(String recommendationId, int rank, String candidateCode) { }
}
