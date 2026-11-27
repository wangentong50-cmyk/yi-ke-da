package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.persistence.FashionRecommendationActionRepository;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Short-lived server-side state for the current recommendation conversation.
 *
 * <p>The durable recommendation snapshot remains the source of truth. This store only holds the next user action
 * needed to interpret short replies safely; it expires after inactivity and is deliberately fail-closed after a
 * process restart.</p>
 */
@Component
public class FashionRecommendationActionStore {
    private final Cache<String, Pending> pending = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Boolean> directTryOnRequests = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(5))
            .build();
    private final boolean enabled;
    private volatile FashionRecommendationActionRepository durableActions;
    private volatile OutfitRecommendationRepository durableRecommendations;

    public FashionRecommendationActionStore() {
        this(true);
    }

    private FashionRecommendationActionStore(boolean enabled) {
        this.enabled = enabled;
    }

    @Autowired(required = false)
    void setDurableActions(FashionRecommendationActionRepository durableActions) {
        this.durableActions = durableActions;
    }

    @Autowired(required = false)
    void setDurableRecommendations(OutfitRecommendationRepository durableRecommendations) {
        this.durableRecommendations = durableRecommendations;
    }

    /** Compatibility instance for focused tests and non-Agent callers. */
    public static FashionRecommendationActionStore disabled() {
        return new FashionRecommendationActionStore(false);
    }

    public void open(String userId, OutfitRecommendationResult recommendation) {
        if (!enabled || !validUser(userId) || recommendation == null) return;
        Status status = recommendation.options().isEmpty()
                ? Status.AWAITING_EXTERNAL_PERMISSION
                : Status.AWAITING_OPTION_SELECTION;
        pending.put(userId, new Pending(recommendation, status, 0,
                Set.of(), Instant.now()));
        FashionRecommendationActionRepository durable = durableActions;
        if (durable != null) {
            Instant expiresAt = Instant.now().plus(Duration.ofMinutes(30));
            if (status == Status.AWAITING_EXTERNAL_PERMISSION) {
                durable.awaitExternalPermission(userId, recommendation.recommendationId(), expiresAt);
            } else {
                durable.open(userId, recommendation.recommendationId(), expiresAt);
            }
        }
    }

    public Optional<Selection> select(String userId, int rank) {
        if (!enabled || !validUser(userId)) return Optional.empty();
        Pending current = current(userId);
        if (current == null || current.status() != Status.AWAITING_OPTION_SELECTION) return Optional.empty();
        Optional<OutfitRecommendationResult.Option> option = current.recommendation().options().stream()
                .filter(value -> value.rank() == rank).findFirst();
        if (option.isEmpty()) return Optional.empty();
        OutfitRecommendationResult.Option selected = option.orElseThrow();
        Set<Long> itemIds = selected.items().stream()
                .map(OutfitRecommendationResult.Item::wardrobeItemId)
                .filter(value -> value > 0)
                .collect(Collectors.toUnmodifiableSet());
        pending.put(userId, new Pending(current.recommendation(), Status.AWAITING_TRY_ON_CONFIRMATION,
                selected.rank(), itemIds, Instant.now()));
        FashionRecommendationActionRepository durable = durableActions;
        if (durable != null) durable.select(userId, current.recommendation().recommendationId(), selected.optionId(),
                selected.rank(), itemIds, Instant.now().plus(Duration.ofMinutes(30)));
        return Optional.of(new Selection(selected.rank(), selected.displaySummary(), itemIds));
    }

    /** Selects an exact option emitted to the web UI; a stale page cannot select a newer recommendation. */
    public Optional<Selection> selectOption(String userId, String recommendationId, String optionId) {
        if (!enabled || !validUser(userId) || blank(recommendationId) || blank(optionId)) return Optional.empty();
        Pending current = current(userId);
        if (current == null || !current.recommendation().recommendationId().equals(recommendationId)) {
            return Optional.empty();
        }
        OutfitRecommendationResult.Option option = current.recommendation().options().stream()
                .filter(value -> optionId.equals(value.optionId())).findFirst().orElse(null);
        if (option == null) return Optional.empty();
        if (current.status() == Status.AWAITING_OPTION_SELECTION) return select(userId, option.rank());
        if (current.selectedRank() != option.rank() || current.selectedItemIds().isEmpty()) return Optional.empty();
        Set<Long> itemIds = option.items().stream().map(OutfitRecommendationResult.Item::wardrobeItemId)
                .filter(value -> value > 0).collect(Collectors.toUnmodifiableSet());
        if (!itemIds.equals(current.selectedItemIds())) return Optional.empty();
        return Optional.of(new Selection(option.rank(), option.displaySummary(), itemIds));
    }

    /** Apply structured consent/state transitions from a backend-compiled route plan. */
    public void observeRoutePlan(String userId, LlmToolRoutePlanner.Plan plan) {
        if (!enabled || !validUser(userId)) return;
        directTryOnRequests.invalidate(userId);
        if (semanticLabel(plan, "REPLACE_GARMENT")
                && plan.decision() == LlmToolRoutePlanner.Decision.ROUTE
                && plan.generateImage() && plan.selectedTools().contains("virtual_try_on_wardrobe_item")) {
            clear(userId);
            directTryOnRequests.put(userId, Boolean.TRUE);
            return;
        }
        Pending current = current(userId);
        if (current != null && current.status() == Status.AWAITING_EXTERNAL_PERMISSION
                && semanticLabel(plan, "DECLINE_EXTERNAL_SEARCH")) {
            clear(userId);
            return;
        }
        if (!isTryOnPlan(plan)) return;
        if (current == null) {
            directTryOnRequests.put(userId, Boolean.TRUE);
            return;
        }
        if (current.status() != Status.AWAITING_TRY_ON_CONFIRMATION) return;
        pending.put(userId, current.withStatus(Status.TRY_ON_CONFIRMED));
        FashionRecommendationActionRepository durable = durableActions;
        if (durable != null) durable.confirmTryOn(userId, current.recommendation().recommendationId(), Instant.now());
    }

    /**
     * External retrieval requires an LLM semantic decision and a matching
     * structured source. When the workflow is waiting for permission, the
     * planner must additionally identify this turn as explicit consent.
     */
    public boolean authorizeExternalSearch(String userId, LlmToolRoutePlanner.Plan plan) {
        if (!enabled || !validUser(userId)) return false;
        if (!FashionRoutePlanSemantics.externalSearch(plan)) return false;
        Pending current = current(userId);
        if (current != null && current.status() == Status.AWAITING_EXTERNAL_PERMISSION) {
            return "CONFIRM_EXTERNAL_SEARCH".equalsIgnoreCase(plan.action());
        }
        return true;
    }

    public Guard checkTryOn(String userId, long wardrobeItemId) {
        if (!enabled || !validUser(userId)) return Guard.permit();
        Pending current = current(userId);
        if (current == null) {
            if (directTryOnRequests.asMap().remove(userId, Boolean.TRUE)) return Guard.permit();
            return Guard.denied("还没有收到明确的试穿请求。请先确认真实衣橱单品，再明确说“把这件穿到我身上看看”。");
        }
        if (current.selectedItemIds().isEmpty()) {
            return Guard.denied("还没有锁定推荐方案，请先选择第几套，再决定是否试穿。");
        }
        if (!current.selectedItemIds().contains(wardrobeItemId)) {
            return Guard.denied("这件衣服不属于当前已选搭配，请先选择对应的推荐方案。");
        }
        if (current.status() == Status.TRY_ON_RUNNING) {
            return Guard.denied("当前试穿已经提交，完成后会自动发回，不能重复提交。");
        }
        if (current.status() != Status.TRY_ON_CONFIRMED) {
            return Guard.denied("已锁定这套真实衣服；如果要试穿，请明确说“穿上看看”或“试穿”。");
        }
        return Guard.permit();
    }

    public void markTryOnSubmitted(String userId) {
        if (!enabled || !validUser(userId)) return;
        Pending current = pending.getIfPresent(userId);
        if (current != null && current.status() == Status.TRY_ON_CONFIRMED) {
            pending.put(userId, current.withStatus(Status.TRY_ON_RUNNING));
            FashionRecommendationActionRepository durable = durableActions;
            if (durable != null) durable.markTryOnRunning(userId, current.recommendation().recommendationId(), Instant.now());
        }
    }

    public Optional<Snapshot> snapshot(String userId) {
        if (!enabled || !validUser(userId)) return Optional.empty();
        Pending value = current(userId);
        if (value == null) return Optional.empty();
        return Optional.of(new Snapshot(value.recommendation().recommendationId(), value.status().name(),
                value.selectedRank(), value.selectedItemIds()));
    }

    public String contextFor(String userId) {
        return snapshot(userId).map(value -> """
                [内部推荐待确认状态：仅用于执行工具，不得展示内部编号]
                当前推荐会话状态=%s；已选套数=%s；已锁定单品数=%s。
                规则：AWAITING_EXTERNAL_PERMISSION 表示个人衣柜没有完整方案，只有用户本轮明确同意后才能调用 find_external_outfits；
                未锁定方案不得试穿；普通“可以”只按当前明确等待状态解释；试穿只能使用已选方案内的真实衣橱单品。
                [/内部推荐待确认状态]
                """.formatted(value.status(), value.selectedRank() == 0 ? "未选择" : value.selectedRank(),
                value.selectedItemCount())).orElse("");
    }

    public void clear(String userId) {
        if (validUser(userId)) {
            pending.invalidate(userId);
            directTryOnRequests.invalidate(userId);
            FashionRecommendationActionRepository durable = durableActions;
            if (durable != null) durable.clear(userId);
        }
    }

    private Pending current(String userId) {
        if (!enabled || !validUser(userId)) return null;
        Pending value = pending.getIfPresent(userId);
        if (value != null) return value;
        FashionRecommendationActionRepository durable = durableActions;
        OutfitRecommendationRepository recommendations = durableRecommendations;
        if (durable == null || recommendations == null) return null;
        try {
            return durable.latest(userId).flatMap(saved -> recommendations.latest(userId)
                    .filter(result -> result.recommendationId().equals(saved.recommendationId()))
                    .map(result -> restore(userId, result, saved))).orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private Pending restore(
            String userId,
            OutfitRecommendationResult recommendation,
            FashionRecommendationActionRepository.PersistedAction saved
    ) {
        Status status;
        try {
            status = Status.valueOf(saved.status());
        } catch (IllegalArgumentException ignored) {
            return null;
        }
        Pending value = new Pending(recommendation, status, saved.selectedOptionRank(),
                saved.selectedItemIds(), Instant.now());
        pending.put(userId, value);
        return value;
    }

    private static boolean isTryOnPlan(LlmToolRoutePlanner.Plan plan) {
        return plan != null && plan.decision() == LlmToolRoutePlanner.Decision.ROUTE
                && plan.generateImage()
                && (Set.of("TRY_ON", "TRY_ON_TEMPORARY_OUTFIT", "TRY_ON_SELECTED_OUTFIT", "VIRTUAL_TRY_ON")
                .contains(plan.action().toUpperCase(java.util.Locale.ROOT))
                || Set.of("TRY_ON", "TRY_ON_TEMPORARY_OUTFIT", "TRY_ON_SELECTED_OUTFIT", "VIRTUAL_TRY_ON")
                .contains(plan.intent().toUpperCase(java.util.Locale.ROOT)))
                && (plan.selectedTools().contains("virtual_try_on_wardrobe_item")
                || plan.selectedTools().contains("virtual_try_on_selected_outfit")
                || plan.selectedTools().contains("virtual_try_on_temporary_outfit"));
    }

    private static boolean semanticLabel(LlmToolRoutePlanner.Plan plan, String expected) {
        return plan != null && (expected.equalsIgnoreCase(plan.action())
                || expected.equalsIgnoreCase(plan.intent()));
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }

    private static boolean blank(String value) { return value == null || value.isBlank(); }

    public record Selection(int rank, String summary, Set<Long> itemIds) {
        public Selection {
            rank = Math.max(1, Math.min(rank, FashionRequestedResultCount.MAX_LIMIT));
            summary = summary == null ? "" : summary;
            itemIds = itemIds == null ? Set.of() : Set.copyOf(itemIds);
        }
    }

    public record Guard(boolean allowed, String message) {
        private static Guard permit() { return new Guard(true, ""); }
        private static Guard denied(String message) { return new Guard(false, message); }
    }

    public record Snapshot(String recommendationId, String status, int selectedRank, Set<Long> selectedItemIds) {
        public int selectedItemCount() { return selectedItemIds == null ? 0 : selectedItemIds.size(); }
    }

    private enum Status {
        AWAITING_OPTION_SELECTION,
        AWAITING_EXTERNAL_PERMISSION,
        AWAITING_TRY_ON_CONFIRMATION,
        TRY_ON_CONFIRMED,
        TRY_ON_RUNNING
    }

    private record Pending(
            OutfitRecommendationResult recommendation,
            Status status,
            int selectedRank,
            Set<Long> selectedItemIds,
            Instant updatedAt
    ) {
        private Pending withStatus(Status next) {
            return new Pending(recommendation, next, selectedRank, selectedItemIds, Instant.now());
        }
    }
}
