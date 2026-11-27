package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * One short-lived, source-aware outfit selection shared by personal, external,
 * and mixed-source recommendation tools.
 *
 * <p>It never changes source ownership. A public candidate remains public and a
 * wardrobe garment remains user-owned; the store only pins the exact image
 * versions used by a board or try-on task.</p>
 */
@Component
public class FashionSelectedOutfitStore {
    private static final int MAX_OPTIONS = FashionRequestedResultCount.MAX_LIMIT;
    private static final int MAX_REMEMBERED_IDENTITIES = 100;
    private final Cache<String, Recommendation> recommendations = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Boolean> knownTryOnTasks = Caffeine.newBuilder()
            .maximumSize(30_000)
            .expireAfterWrite(Duration.ofHours(2))
            .build();
    private final Cache<String, Set<String>> recentOptionIdentities = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Set<String>> recentPersonalOutfitIdentities = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Long> generations = Caffeine.newBuilder()
            .maximumSize(10_000)
            .build();
    private final Cache<String, Set<String>> composedBoardIdentities = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Object> userLocks = Caffeine.newBuilder()
            .maximumSize(10_000)
            .build();
    private volatile OutfitRecommendationRepository durableRecommendations;
    private volatile FashionRecommendationActionStore recommendationActions;

    @Autowired(required = false)
    void setDurableRecommendations(OutfitRecommendationRepository durableRecommendations) {
        this.durableRecommendations = durableRecommendations;
    }

    @Autowired(required = false)
    void setRecommendationActions(FashionRecommendationActionStore recommendationActions) {
        this.recommendationActions = recommendationActions;
    }

    public void open(String userId, String recommendationId, String mode, List<Option> options) {
        if (!validUser(userId) || safe(recommendationId).isBlank() || options == null || options.isEmpty()) return;
        composedBoardIdentities.invalidate(userId);
        List<Option> valid = options.stream()
                .filter(option -> option != null && option.garments().size() >= 2)
                .limit(MAX_OPTIONS)
                .toList();
        if (valid.isEmpty()) return;
        remember(recentOptionIdentities, userId,
                valid.stream().map(FashionSelectedOutfitStore::identityKey).toList());
        remember(recentPersonalOutfitIdentities, userId,
                valid.stream().map(FashionSelectedOutfitStore::personalIdentityKey)
                        .filter(value -> !value.isBlank()).toList());
        synchronized (userLock(userId)) {
            long generation = generations.asMap().merge(userId, 1L, Long::sum);
            Integer selected = valid.size() == 1 ? valid.getFirst().rank() : null;
            recommendations.put(userId, new Recommendation(
                    recommendationId, mode, valid, selected, "", generation, Instant.now()));
        }
    }

    public Optional<Selection> select(String userId, int rank) {
        return select(userId, "", rank);
    }

    /** Selects by rank only while the caller proves it is acting on the displayed recommendation. */
    public Optional<Selection> select(String userId, String expectedRecommendationId, int rank) {
        synchronized (userLock(userId)) {
            Recommendation current = current(userId).orElse(null);
            if (current == null || rank < 1 || (!safe(expectedRecommendationId).isBlank()
                    && !current.recommendationId().equals(safe(expectedRecommendationId)))) return Optional.empty();
            Option option = current.options().stream().filter(value -> value.rank() == rank).findFirst().orElse(null);
            if (option == null) return Optional.empty();
            String tryOnTaskId = current.selectedRank() != null && current.selectedRank() == rank
                    ? current.tryOnTaskId() : "";
            recommendations.put(userId, new Recommendation(
                    current.recommendationId(), current.mode(), current.options(), rank,
                    tryOnTaskId, current.generation(), Instant.now()));
            FashionRecommendationActionStore actions = recommendationActions;
            if (actions != null && !java.util.Set.of("EXTERNAL_SCENARIO","QUOTED_COMPANION").contains(current.mode())) actions.select(userId, rank);
            return Optional.of(new Selection(current.recommendationId(), option));
        }
    }

    public Optional<Recommendation> current(String userId) {
        if (!validUser(userId)) return Optional.empty();
        Recommendation current = recommendations.getIfPresent(userId);
        if (current != null) return Optional.of(current);
        OutfitRecommendationRepository durable = durableRecommendations;
        if (durable == null) return Optional.empty();
        try {
            return durable.latest(userId).map(result -> restoreDurableRecommendation(userId, result)).map(restored -> {
                recommendations.put(userId, restored);
                remember(recentOptionIdentities, userId,
                        restored.options().stream().map(FashionSelectedOutfitStore::identityKey).toList());
                remember(recentPersonalOutfitIdentities, userId,
                        restored.options().stream().map(FashionSelectedOutfitStore::personalIdentityKey)
                                .filter(value -> !value.isBlank()).toList());
                return restored;
            });
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /** Rehydrates the personal recommendation snapshot after a process restart. */
    private Recommendation restoreDurableRecommendation(String userId, OutfitRecommendationResult result) {
        List<Option> options = result.options().stream().map(option -> new Option(
                option.rank(),
                option.items().stream().map(item -> new Garment(
                        "PERSONAL_WARDROBE", item.wardrobeItemId(), "", item.displayName(), item.role(),
                        item.categoryCode(), item.colorPrimary(), userId, item.sourceAssetId(),
                        item.sourceAssetVersion())).toList(),
                option.displaySummary(), "DURABLE_PERSONAL_RECOMMENDATION", List.of()))
                .toList();
        Integer selectedRank = options.size() == 1 ? options.getFirst().rank() : null;
        FashionRecommendationActionStore actions = recommendationActions;
        if (actions != null) {
            selectedRank = actions.snapshot(userId)
                    .filter(snapshot -> result.recommendationId().equals(snapshot.recommendationId()))
                    .map(FashionRecommendationActionStore.Snapshot::selectedRank)
                    .filter(rank -> rank > 0 && options.stream().anyMatch(option -> option.rank() == rank))
                    .orElse(selectedRank);
        }
        return new Recommendation(result.recommendationId(), "PERSONAL_WARDROBE", options,
                selectedRank, "", 0L, result.createdAt());
    }

    public Optional<Option> selected(String userId) {
        Recommendation current = current(userId).orElse(null);
        if (current == null || current.selectedRank() == null) return Optional.empty();
        return current.options().stream().filter(option -> option.rank() == current.selectedRank()).findFirst();
    }

    /** Records only exact outfit identities whose real-pixel board was attached to a reply. */
    public void markBoardsComposed(String userId, List<Option> renderedOptions) {
        if (!validUser(userId) || renderedOptions == null || renderedOptions.isEmpty()) return;
        Recommendation current = current(userId).orElse(null);
        if (current == null) return;
        Set<String> currentIdentities = current.options().stream()
                .map(FashionSelectedOutfitStore::identityKey)
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toSet());
        Set<String> rendered = renderedOptions.stream()
                .map(FashionSelectedOutfitStore::identityKey)
                .filter(currentIdentities::contains)
                .collect(java.util.stream.Collectors.toSet());
        if (rendered.isEmpty()) return;
        synchronized (userLock(userId)) {
            Set<String> saved = new LinkedHashSet<>(composedBoardIdentities.getIfPresent(userId) == null
                    ? Set.of() : composedBoardIdentities.getIfPresent(userId));
            saved.addAll(rendered);
            composedBoardIdentities.put(userId, Set.copyOf(saved));
        }
    }

    /** True only when the currently selected exact garment versions have an attached board. */
    public boolean boardReadyForCurrentSelection(String userId) {
        if (!validUser(userId)) return false;
        String selectedIdentity = selected(userId).map(FashionSelectedOutfitStore::identityKey).orElse("");
        Set<String> rendered = composedBoardIdentities.getIfPresent(userId);
        return !selectedIdentity.isBlank() && rendered != null && rendered.contains(selectedIdentity);
    }

    /** Replace one selected-outfit slot and invalidate the previous render task. */
    public Optional<Replacement> replaceSelectedGarment(
            String userId, String requestedRole, Garment replacement
    ) {
        if (!validUser(userId) || replacement == null) return Optional.empty();
        String requested = safe(requestedRole);
        String role = normalizedRole(requested.isBlank() ? replacement.role() : requested);
        if (role.isBlank()) return Optional.empty();
        synchronized (userLock(userId)) {
            Recommendation current = current(userId).orElse(null);
            if (current == null || current.selectedRank() == null) return Optional.empty();
            Option selected = current.options().stream()
                    .filter(option -> option.rank() == current.selectedRank()).findFirst().orElse(null);
            if (selected == null) return Optional.empty();
            int index = -1;
            for (int i = 0; i < selected.garments().size(); i++) {
                if (role.equals(normalizedRole(selected.garments().get(i).role()))) {
                    index = i;
                    break;
                }
            }
            if (index < 0) return Optional.empty();
            Garment normalized = withRole(replacement, role);
            java.util.ArrayList<Garment> garments = new java.util.ArrayList<>(selected.garments());
            Garment previous = garments.set(index, normalized);
            Option updated = new Option(selected.rank(), garments, summaryOf(garments),
                    selected.retrievalChannel() + ":SLOT_REPLACED", selected.evidence(), selected.requirements());
            List<Option> options = current.options().stream()
                    .map(option -> option.rank() == selected.rank() ? updated : option).toList();
            recommendations.put(userId, new Recommendation(
                    current.recommendationId(), current.mode(), options, current.selectedRank(), "",
                    current.generation() + 1, Instant.now()));
            return Optional.of(new Replacement(previous, normalized, updated));
        }
    }

    /**
     * Copies one garment slot from another already-returned option into the
     * target option. This is a board-only edit: it updates the current
     * in-session recommendation but does not submit a person try-on task.
     */
    public Optional<Replacement> replaceOptionGarmentFromOption(
            String userId, int targetRank, int sourceRank, String requestedRole
    ) {
        if (!validUser(userId) || targetRank < 1 || sourceRank < 1 || targetRank == sourceRank) {
            return Optional.empty();
        }
        String role = normalizedRole(requestedRole);
        if (role.isBlank()) return Optional.empty();
        synchronized (userLock(userId)) {
            Recommendation current = current(userId).orElse(null);
            if (current == null) return Optional.empty();
            Option target = current.options().stream()
                    .filter(option -> option.rank() == targetRank).findFirst().orElse(null);
            Option source = current.options().stream()
                    .filter(option -> option.rank() == sourceRank).findFirst().orElse(null);
            if (target == null || source == null) return Optional.empty();
            Garment sourceGarment = source.garments().stream()
                    .filter(garment -> role.equals(normalizedRole(garment.role())))
                    .findFirst().orElse(null);
            if (sourceGarment == null) return Optional.empty();
            int index = -1;
            for (int i = 0; i < target.garments().size(); i++) {
                if (role.equals(normalizedRole(target.garments().get(i).role()))) {
                    index = i;
                    break;
                }
            }
            if (index < 0) return Optional.empty();
            java.util.ArrayList<Garment> garments = new java.util.ArrayList<>(target.garments());
            Garment previous = garments.set(index, withRole(sourceGarment, role));
            Option updated = new Option(target.rank(), garments, summaryOf(garments),
                    target.retrievalChannel() + ":SLOT_COPIED_FROM_" + sourceRank, target.evidence(), target.requirements());
            List<Option> options = current.options().stream()
                    .map(option -> option.rank() == targetRank ? updated : option).toList();
            recommendations.put(userId, new Recommendation(
                    current.recommendationId(), current.mode(), options, targetRank, "",
                    current.generation() + 1, Instant.now()));
            FashionRecommendationActionStore actions = recommendationActions;
            if (actions != null) actions.select(userId, targetRank);
            return Optional.of(new Replacement(previous, withRole(sourceGarment, role), updated));
        }
    }

    /** Stable identities for every option shown in the current recommendation. */
    public Set<String> currentOptionIdentityKeys(String userId) {
        if (!validUser(userId)) return Set.of();
        Set<String> recent = recentOptionIdentities.getIfPresent(userId);
        return recent == null ? Set.of() : recent;
    }

    /** Candidate keys compatible with the deterministic personal recommendation service. */
    public Set<String> currentPersonalOutfitKeys(String userId) {
        if (!validUser(userId)) return Set.of();
        Set<String> recent = recentPersonalOutfitIdentities.getIfPresent(userId);
        return recent == null ? Set.of() : recent;
    }

    public int currentOptionCount(String userId) {
        return current(userId).map(value -> value.options().size()).orElse(0);
    }

    public static String identityKey(Option option) {
        if (option == null) return "";
        return option.garments().stream()
                .map(FashionSelectedOutfitStore::garmentIdentity)
                .filter(value -> !value.isBlank())
                .sorted()
                .collect(java.util.stream.Collectors.joining("|"));
    }

    public void markTryOnTask(String userId, String taskId) {
        Recommendation current = current(userId).orElse(null);
        if (current == null) return;
        markTryOnTask(userId, current.recommendationId(), taskId);
    }

    public boolean markTryOnTask(String userId, String expectedRecommendationId, String taskId) {
        synchronized (userLock(userId)) {
            Recommendation current = current(userId).orElse(null);
            if (current == null || safe(taskId).isBlank()
                    || !current.recommendationId().equals(safe(expectedRecommendationId))) return false;
            recommendations.put(userId, new Recommendation(
                    current.recommendationId(), current.mode(), current.options(), current.selectedRank(),
                    taskId, current.generation(), Instant.now()));
            knownTryOnTasks.put(taskKey(userId, taskId), Boolean.TRUE);
            return true;
        }
    }

    public boolean isKnownTryOnTask(String userId, String taskId) {
        return validUser(userId) && !safe(taskId).isBlank()
                && knownTryOnTasks.getIfPresent(taskKey(userId, taskId)) != null;
    }

    public boolean isCurrentTryOnTask(String userId, String taskId) {
        return current(userId)
                .map(value -> !safe(taskId).isBlank() && safe(taskId).equals(value.tryOnTaskId()))
                .orElse(false);
    }

    /**
     * Runs a current-task completion callback while selection changes for the
     * same user are excluded. This is the write boundary for stale try-on
     * results: the callback must save/publish only after the generation check.
     */
    public <T> Optional<T> withCurrentTryOnTask(
            String userId, String taskId, String expectedRecommendationId,
            long expectedGeneration, Supplier<T> action
    ) {
        if (action == null) return Optional.empty();
        synchronized (userLock(userId)) {
            Recommendation current = current(userId).orElse(null);
            if (current == null || !safe(taskId).equals(current.tryOnTaskId())
                    || !safe(expectedRecommendationId).equals(current.recommendationId())
                    || (expectedGeneration > 0 && current.generation() != expectedGeneration)) {
                return Optional.empty();
            }
            return Optional.ofNullable(action.get());
        }
    }

    public String contextFor(String userId) {
        return current(userId).map(current -> {
            String options = current.options().stream()
                    .map(option -> option.rank() + "=" + option.summary() + "(" + sourceSummary(option) + ")")
                    .reduce((left, right) -> left + "；" + right).orElse("");
            String selected = current.selectedRank() == null ? "未选择" : "第" + current.selectedRank() + "套";
            return """
                    [内部统一穿搭状态：只用于工具执行，不得向用户展示内部编号]
                    模式=%s；方案=%s；当前选择=%s；试衣任务=%s。
                    规则：方案中的每件衣服都绑定来源和图片版本；用户说第N套时调用 select_current_outfit；
                    用户要求放一起看时调用 show_selected_outfit_board；只有明确说穿到身上时才调用 virtual_try_on_selected_outfit。
                    [/内部统一穿搭状态]
                    """.formatted(safe(current.mode()), options, selected,
                    current.tryOnTaskId().isBlank() ? "无" : "已创建");
        }).orElse("");
    }

    public void clear(String userId) {
        if (!validUser(userId)) return;
        synchronized (userLock(userId)) {
            recommendations.invalidate(userId);
            composedBoardIdentities.invalidate(userId);
            recentOptionIdentities.invalidate(userId);
            recentPersonalOutfitIdentities.invalidate(userId);
        }
    }

    /** Closes stale selection state while preserving recent identities for a source fallback. */
    public void closeCurrent(String userId) {
        if (validUser(userId)) {
            synchronized (userLock(userId)) {
                recommendations.invalidate(userId);
            }
        }
    }

    private static String sourceSummary(Option option) {
        return option.garments().stream().map(Garment::scope).distinct()
                .reduce((left, right) -> left + "+" + right).orElse("");
    }

    private static String garmentIdentity(Garment garment) {
        if (garment == null) return "";
        String stable = garment.wardrobeItemId() > 0
                ? Long.toString(garment.wardrobeItemId()) : safe(garment.candidateCode());
        if (stable.isBlank()) stable = safe(garment.assetOwner()) + ":" + safe(garment.assetId())
                + ":" + garment.assetVersion();
        return safe(garment.scope()).toUpperCase(java.util.Locale.ROOT) + ":"
                + safe(garment.role()).toUpperCase(java.util.Locale.ROOT) + ":" + stable;
    }

    private static String personalIdentityKey(Option option) {
        if (option == null) return "";
        String key = option.garments().stream()
                .filter(garment -> "PERSONAL_WARDROBE".equalsIgnoreCase(garment.scope()))
                .filter(garment -> garment.wardrobeItemId() > 0)
                .sorted(java.util.Comparator.comparing(Garment::role))
                .map(garment -> garment.role() + "=" + garment.wardrobeItemId())
                .collect(java.util.stream.Collectors.joining("|"));
        return key.contains("|") ? key : "";
    }

    private static String normalizedRole(String value) {
        String safe = safe(value).toUpperCase(java.util.Locale.ROOT);
        return switch (safe) {
            case "上衣", "TOP", "T_SHIRT", "SHIRT", "KNITWEAR" -> "TOP";
            case "下装", "裤子", "BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT" -> "BOTTOM";
            case "外套", "OUTERWEAR", "JACKET" -> "OUTERWEAR";
            default -> safe;
        };
    }

    private static Garment withRole(Garment garment, String role) {
        return new Garment(garment.scope(), garment.wardrobeItemId(), garment.candidateCode(),
                garment.displayName(), role, garment.categoryCode(), garment.colorPrimary(),
                garment.assetOwner(), garment.assetId(), garment.assetVersion());
    }

    private static String summaryOf(List<Garment> garments) {
        return garments.stream().map(Garment::displayName).filter(value -> !safe(value).isBlank())
                .collect(java.util.stream.Collectors.joining(" + "));
    }

    private static void remember(
            Cache<String, Set<String>> cache, String userId, List<String> values
    ) {
        LinkedHashSet<String> merged = new LinkedHashSet<>();
        Set<String> previous = cache.getIfPresent(userId);
        if (previous != null) merged.addAll(previous);
        values.stream().filter(value -> value != null && !value.isBlank()).forEach(merged::add);
        while (merged.size() > MAX_REMEMBERED_IDENTITIES) merged.remove(merged.iterator().next());
        cache.put(userId, Set.copyOf(merged));
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }

    private static String taskKey(String userId, String taskId) {
        return safe(userId) + "\u0001" + safe(taskId);
    }

    private Object userLock(String userId) {
        String key = safe(userId);
        return userLocks.get(key, ignored -> new Object());
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    public record Garment(
            String scope,
            long wardrobeItemId,
            String candidateCode,
            String displayName,
            String role,
            String categoryCode,
            String colorPrimary,
            String assetOwner,
            String assetId,
            int assetVersion,
            GarmentOrigin origin
    ) {
        public Garment(String scope,long wardrobeItemId,String candidateCode,String displayName,String role,String categoryCode,
                String colorPrimary,String assetOwner,String assetId,int assetVersion) {
            this(scope,wardrobeItemId,candidateCode,displayName,role,categoryCode,colorPrimary,assetOwner,assetId,assetVersion,null);
        }
        public Garment {
            scope = safe(scope);
            candidateCode = safe(candidateCode);
            displayName = safe(displayName);
            role = safe(role).toUpperCase(java.util.Locale.ROOT);
            categoryCode = safe(categoryCode);
            colorPrimary = safe(colorPrimary);
            assetOwner = safe(assetOwner);
            assetId = safe(assetId);
            assetVersion = Math.max(0, assetVersion);
        }
    }

    /** Server-written provenance of a rendered copy. Original identity is never replaced by its copy ID. */
    public record GarmentOrigin(String referenceId,String sessionId,String sourceOwner,String sourceAssetId,
                                int sourceVersion,String sourceHash,String renderedHash) { }

    public record Option(
            int rank,
            List<Garment> garments,
            String summary,
            String retrievalChannel,
            List<String> evidence,
            List<com.example.ykdsummer.fashion.domain.FashionGarmentRequirement> requirements
    ) {
        public Option(int rank,List<Garment> garments,String summary,String retrievalChannel,List<String> evidence){this(rank,garments,summary,retrievalChannel,evidence,List.of());}
        public Option {
            requirements=requirements==null?List.of():List.copyOf(requirements);
            rank = Math.max(1, Math.min(rank, MAX_OPTIONS));
            garments = garments == null ? List.of() : List.copyOf(garments);
            summary = safe(summary);
            retrievalChannel = safe(retrievalChannel);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
        }
    }

    public record Recommendation(
            String recommendationId,
            String mode,
            List<Option> options,
            Integer selectedRank,
            String tryOnTaskId,
            long generation,
            Instant updatedAt
    ) {
        public Recommendation(String recommendationId, String mode, List<Option> options,
                              Integer selectedRank, String tryOnTaskId, Instant updatedAt) {
            this(recommendationId, mode, options, selectedRank, tryOnTaskId, 0L, updatedAt);
        }

        public Recommendation {
            recommendationId = safe(recommendationId);
            mode = safe(mode);
            options = options == null ? List.of() : List.copyOf(options);
            tryOnTaskId = safe(tryOnTaskId);
            generation = Math.max(0L, generation);
            updatedAt = updatedAt == null ? Instant.now() : updatedAt;
        }
    }

    public record Selection(String recommendationId, Option option) { }

    public record Replacement(Garment previous, Garment replacement, Option option) { }
}
