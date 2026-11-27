package com.example.ykdsummer.ai.orchestration;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Durable, user-scoped lifecycle ledger for an Agent run.
 *
 * <p>This stores operational state only: stage, status, bounded references and
 * usage counters. It deliberately does not store prompts, hidden reasoning or
 * unrestricted model transcripts.</p>
 */
public interface AgentRunStore {

    void start(Run run);

    void step(Step step);

    void update(String runId, String userId, String status, String stage);

    /** Updates the bounded, versioned recovery state without storing model reasoning. */
    default void updateState(String runId, String userId, String status, String stage,
            String pendingAction, List<String> targetRefs, Instant confirmationExpiresAt) {
        update(runId, userId, status, stage);
    }

    Optional<Run> find(String userId, String runId);

    /** Atomically claims one failed/expired run for a read-only recovery check. */
    default boolean claimRecovery(String userId, String runId) {
        return false;
    }

    /** CAS form: expectedTaskVersion is read before the recovery claim. */
    default boolean claimRecovery(String userId, String runId, int expectedTaskVersion) {
        return claimRecovery(userId, runId);
    }

    /** Releases a short recovery claim so a read-only replan or a later receipt
     * lookup cannot strand the run in RECOVERING forever. */
    default void releaseRecovery(String userId, String runId, String status, String stage) {
        update(runId, userId, status, stage);
    }

    /** CAS form: prevents a stale recovery worker from releasing a newer claim. */
    default boolean releaseRecovery(String userId, String runId, String status, String stage,
            int expectedTaskVersion) {
        releaseRecovery(userId, runId, status, stage);
        return true;
    }

    /** Returns the newest run which has not reached a terminal status. */
    default Optional<Run> findLatestUnfinished(String userId) {
        return Optional.empty();
    }

    /** Returns bounded lifecycle steps for one user-owned run. */
    default List<Step> findSteps(String userId, String runId) {
        return List.of();
    }

    /** Adds provider-reported usage to the run aggregate without fabricating unknown values. */
    default void recordUsage(String runId, String userId, long promptTokens, long completionTokens,
            long totalTokens, boolean reported) { }

    /**
     * Closes active rows left by the previous process after a backend restart.
     * The rows become recoverable failures; this method must never replay a
     * business write or treat the lifecycle ledger as a business receipt.
     */
    default int reconcileAfterRestart(Instant startupAt) { return 0; }

    static AgentRunStore noop() {
        return NoOp.INSTANCE;
    }

    record Run(
            String runId,
            String userId,
            String intent,
            String sourceScope,
            String goalSummary,
            String status,
            String stage,
            int remainingModelRequests,
            int remainingToolRounds,
            Instant deadline,
            String configVersion,
            String requestId,
            int taskVersion,
            String pendingAction,
            List<String> targetRefs,
            Instant confirmationExpiresAt
    ) {
        public Run(
                String runId,
                String userId,
                String intent,
                String sourceScope,
                String goalSummary,
                String status,
                String stage,
                int remainingModelRequests,
                int remainingToolRounds,
                Instant deadline,
                String configVersion
        ) {
            this(runId, userId, intent, sourceScope, goalSummary, status, stage,
                    remainingModelRequests, remainingToolRounds, deadline, configVersion,
                    runId, 1, stage, List.of(), null);
        }

        public Run {
            runId = required(runId, "runId");
            userId = required(userId, "userId");
            intent = safe(intent);
            sourceScope = safe(sourceScope);
            goalSummary = bounded(goalSummary, 800);
            status = bounded(status, 32);
            stage = bounded(stage, 64);
            remainingModelRequests = Math.max(0, remainingModelRequests);
            remainingToolRounds = Math.max(0, remainingToolRounds);
            if (deadline == null) throw new IllegalArgumentException("deadline is required");
            configVersion = bounded(configVersion, 64);
            requestId = bounded(requestId, 128);
            taskVersion = Math.max(1, taskVersion);
            pendingAction = bounded(pendingAction, 64);
            targetRefs = boundedIds(targetRefs);
        }

        private static List<String> boundedIds(List<String> values) {
            if (values == null || values.isEmpty()) return List.of();
            return values.stream().filter(value -> value != null && !value.isBlank())
                    .map(value -> bounded(value, 160)).limit(32).toList();
        }
    }

    record Step(
            String runId,
            String userId,
            String stepId,
            String parentStepId,
            String role,
            String status,
            List<String> candidateRefs,
            List<String> evidenceIds,
            String errorCode,
            int modelRequests,
            int toolRounds,
            Instant startedAt,
            Instant completedAt,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            boolean usageReported
    ) {
        public Step(
                String runId,
                String userId,
                String stepId,
                String parentStepId,
                String role,
                String status,
                List<String> candidateRefs,
                List<String> evidenceIds,
                String errorCode,
                int modelRequests,
                int toolRounds,
                Instant startedAt,
                Instant completedAt
        ) {
            this(runId, userId, stepId, parentStepId, role, status, candidateRefs, evidenceIds, errorCode,
                    modelRequests, toolRounds, startedAt, completedAt, 0L, 0L, 0L, false);
        }

        public Step {
            runId = required(runId, "runId");
            userId = required(userId, "userId");
            stepId = required(stepId, "stepId");
            parentStepId = safe(parentStepId);
            role = bounded(role, 32);
            status = bounded(status, 32);
            candidateRefs = boundedIds(candidateRefs);
            evidenceIds = boundedIds(evidenceIds);
            errorCode = bounded(errorCode, 128);
            modelRequests = Math.max(0, modelRequests);
            toolRounds = Math.max(0, toolRounds);
            promptTokens = Math.max(0L, promptTokens);
            completionTokens = Math.max(0L, completionTokens);
            totalTokens = Math.max(totalTokens, promptTokens + completionTokens);
            usageReported = usageReported && totalTokens > 0;
            if (startedAt == null) throw new IllegalArgumentException("startedAt is required");
            completedAt = completedAt == null ? startedAt : completedAt;
        }

        private static List<String> boundedIds(List<String> values) {
            if (values == null || values.isEmpty()) return List.of();
            return values.stream().filter(value -> value != null && !value.isBlank())
                    .map(value -> bounded(value, 160)).limit(32).toList();
        }
    }

    final class NoOp implements AgentRunStore {
        private static final NoOp INSTANCE = new NoOp();
        private NoOp() { }
        @Override public void start(Run run) { }
        @Override public void step(Step step) { }
        @Override public void update(String runId, String userId, String status, String stage) { }
        @Override public Optional<Run> find(String userId, String runId) { return Optional.empty(); }
        @Override public boolean claimRecovery(String userId, String runId) { return false; }
        @Override public void releaseRecovery(String userId, String runId, String status, String stage) { }
        @Override public Optional<Run> findLatestUnfinished(String userId) { return Optional.empty(); }
        @Override public List<Step> findSteps(String userId, String runId) { return List.of(); }
        @Override public int reconcileAfterRestart(Instant startupAt) { return 0; }
    }

    private static String required(String value, String field) {
        String result = safe(value);
        if (result.isBlank()) throw new IllegalArgumentException(field + " is required");
        return result;
    }

    private static String bounded(String value, int max) {
        String result = safe(value);
        return result.length() <= max ? result : result.substring(0, Math.max(0, max - 1)) + "…";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
