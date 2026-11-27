package com.example.ykdsummer.bot.message;

import java.time.Instant;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Generation-aware conversation orchestration; stale turns cannot overwrite the active turn. */
public final class ConversationTurnStateMachine {
    private static final Map<State, Set<State>> TRANSITIONS = transitions();
    private final Map<String, Snapshot> states = new ConcurrentHashMap<>();

    public Transition receive(String userId, long generation) {
        if (userId == null || userId.isBlank() || generation < 1) {
            throw new IllegalArgumentException("userId and positive generation are required");
        }
        final Snapshot[] previous = new Snapshot[1];
        Snapshot current = states.compute(userId, (ignored, existing) -> {
            previous[0] = existing;
            if (existing != null && generation < existing.generation()) return existing;
            if (existing != null && generation == existing.generation()) {
                return move(existing, State.RECEIVING_BATCH);
            }
            return new Snapshot(generation, State.RECEIVING_BATCH, Instant.now());
        });
        boolean interrupted = previous[0] != null && previous[0].generation() < generation
                && previous[0].state().active();
        return new Transition(previous[0], current, interrupted);
    }

    public Optional<Snapshot> move(String userId, long generation, State target) {
        if (userId == null || target == null) return Optional.empty();
        final Snapshot[] result = new Snapshot[1];
        states.computeIfPresent(userId, (ignored, current) -> {
            if (current.generation() != generation) return current;
            result[0] = move(current, target);
            return result[0].state().active() ? result[0] : null;
        });
        return Optional.ofNullable(result[0]);
    }

    public Optional<Snapshot> current(String userId) {
        return Optional.ofNullable(states.get(userId));
    }

    public void clearPrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) return;
        states.keySet().removeIf(value -> value.startsWith(prefix));
    }

    private static Snapshot move(Snapshot current, State target) {
        if (current.state() == target) return current;
        if (!TRANSITIONS.getOrDefault(current.state(), Set.of()).contains(target)) {
            throw new IllegalStateException("Illegal conversation transition: " + current.state() + " -> " + target);
        }
        return new Snapshot(current.generation(), target, Instant.now());
    }

    private static Map<State, Set<State>> transitions() {
        Map<State, Set<State>> map = new EnumMap<>(State.class);
        map.put(State.RECEIVING_BATCH, EnumSet.of(State.QUEUED, State.INTERRUPTED, State.FAILED));
        map.put(State.QUEUED, EnumSet.of(State.PLANNING, State.INTERRUPTED, State.FAILED));
        map.put(State.PLANNING, EnumSet.of(State.TOOL_EXECUTING, State.RESPONDING,
                State.WAITING_ASYNC_TASK, State.INTERRUPTED, State.FAILED));
        map.put(State.TOOL_EXECUTING, EnumSet.of(State.TOOL_EXECUTING, State.WAITING_ASYNC_TASK,
                State.RESPONDING, State.INTERRUPTED, State.FAILED));
        map.put(State.WAITING_ASYNC_TASK, EnumSet.of(State.TOOL_EXECUTING, State.RESPONDING, State.COMPLETED,
                State.INTERRUPTED, State.FAILED));
        map.put(State.RESPONDING, EnumSet.of(State.COMPLETED, State.INTERRUPTED, State.FAILED));
        map.put(State.INTERRUPTED, EnumSet.noneOf(State.class));
        map.put(State.COMPLETED, EnumSet.noneOf(State.class));
        map.put(State.FAILED, EnumSet.noneOf(State.class));
        return Map.copyOf(map);
    }

    public enum State {
        RECEIVING_BATCH, QUEUED, PLANNING, TOOL_EXECUTING, WAITING_ASYNC_TASK,
        RESPONDING, INTERRUPTED, COMPLETED, FAILED;

        public boolean active() {
            return this != INTERRUPTED && this != COMPLETED && this != FAILED;
        }
    }

    public record Snapshot(long generation, State state, Instant changedAt) { }
    public record Transition(Snapshot previous, Snapshot current, boolean interruptedPrevious) { }
}
