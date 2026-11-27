package com.example.ykdsummer.fashion.domain;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/** Central transition policy for durable wardrobe candidates and cutout tasks. */
public final class FashionWardrobeStateMachine {
    private static final Map<ClothingCandidateStatus, Set<ClothingCandidateStatus>> CANDIDATE = candidateTransitions();
    private static final Map<GarmentCutoutTaskStatus, Set<GarmentCutoutTaskStatus>> TASK = taskTransitions();

    private FashionWardrobeStateMachine() { }

    public static void requireCandidateTransition(ClothingCandidateStatus from, ClothingCandidateStatus to) {
        if (!canTransition(CANDIDATE, from, to)) {
            throw new IllegalStateException("Illegal wardrobe candidate transition: " + from + " -> " + to);
        }
    }

    public static void requireTaskTransition(GarmentCutoutTaskStatus from, GarmentCutoutTaskStatus to) {
        if (!canTransition(TASK, from, to)) {
            throw new IllegalStateException("Illegal garment task transition: " + from + " -> " + to);
        }
    }

    public static boolean canCandidateTransition(ClothingCandidateStatus from, ClothingCandidateStatus to) {
        return canTransition(CANDIDATE, from, to);
    }

    public static boolean canTaskTransition(GarmentCutoutTaskStatus from, GarmentCutoutTaskStatus to) {
        return canTransition(TASK, from, to);
    }

    private static <T extends Enum<T>> boolean canTransition(Map<T, Set<T>> transitions, T from, T to) {
        return from != null && to != null && transitions.getOrDefault(from, Set.of()).contains(to);
    }

    private static Map<ClothingCandidateStatus, Set<ClothingCandidateStatus>> candidateTransitions() {
        Map<ClothingCandidateStatus, Set<ClothingCandidateStatus>> map = new EnumMap<>(ClothingCandidateStatus.class);
        map.put(ClothingCandidateStatus.PENDING_SELECTION, EnumSet.of(
                ClothingCandidateStatus.CUTOUT_SUBMITTED, ClothingCandidateStatus.REJECTED,
                ClothingCandidateStatus.EXPIRED));
        map.put(ClothingCandidateStatus.CUTOUT_SUBMITTED, EnumSet.of(
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, ClothingCandidateStatus.FAILED,
                ClothingCandidateStatus.REJECTED, ClothingCandidateStatus.EXPIRED));
        map.put(ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, EnumSet.of(
                ClothingCandidateStatus.AWAITING_FINAL_CONFIRMATION, ClothingCandidateStatus.CUTOUT_SUBMITTED,
                ClothingCandidateStatus.FINAL_CONFIRMED, ClothingCandidateStatus.REJECTED,
                ClothingCandidateStatus.EXPIRED));
        map.put(ClothingCandidateStatus.FAILED, EnumSet.of(
                ClothingCandidateStatus.CUTOUT_SUBMITTED, ClothingCandidateStatus.REJECTED,
                ClothingCandidateStatus.EXPIRED));
        map.put(ClothingCandidateStatus.RETAKE_REQUIRED, EnumSet.of(
                ClothingCandidateStatus.REJECTED, ClothingCandidateStatus.EXPIRED));
        map.put(ClothingCandidateStatus.EXPIRED, EnumSet.of(ClothingCandidateStatus.PENDING_SELECTION));
        map.put(ClothingCandidateStatus.FINAL_CONFIRMED, EnumSet.noneOf(ClothingCandidateStatus.class));
        map.put(ClothingCandidateStatus.REJECTED, EnumSet.noneOf(ClothingCandidateStatus.class));
        return Map.copyOf(map);
    }

    private static Map<GarmentCutoutTaskStatus, Set<GarmentCutoutTaskStatus>> taskTransitions() {
        Map<GarmentCutoutTaskStatus, Set<GarmentCutoutTaskStatus>> map = new EnumMap<>(GarmentCutoutTaskStatus.class);
        map.put(GarmentCutoutTaskStatus.PENDING, EnumSet.of(
                GarmentCutoutTaskStatus.PROCESSING, GarmentCutoutTaskStatus.CANCELLED,
                GarmentCutoutTaskStatus.EXPIRED));
        map.put(GarmentCutoutTaskStatus.PROCESSING, EnumSet.of(
                GarmentCutoutTaskStatus.SUCCEEDED, GarmentCutoutTaskStatus.FAILED,
                GarmentCutoutTaskStatus.CANCELLED, GarmentCutoutTaskStatus.EXPIRED));
        map.put(GarmentCutoutTaskStatus.SUCCEEDED, EnumSet.noneOf(GarmentCutoutTaskStatus.class));
        map.put(GarmentCutoutTaskStatus.FAILED, EnumSet.noneOf(GarmentCutoutTaskStatus.class));
        map.put(GarmentCutoutTaskStatus.CANCELLED, EnumSet.noneOf(GarmentCutoutTaskStatus.class));
        map.put(GarmentCutoutTaskStatus.EXPIRED, EnumSet.noneOf(GarmentCutoutTaskStatus.class));
        return Map.copyOf(map);
    }
}
