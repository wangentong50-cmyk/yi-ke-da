package com.example.ykdsummer.ai.evaluation;

import com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Small offline execution seam for the golden set. The real application can
 * plug in its route/orchestrator adapter later; this class owns case identity,
 * shadow-mode write denial and report generation so evaluation is not a second
 * hand-maintained checklist.
 */
public final class AgentReplayRunner {
    private AgentReplayRunner() { }

    @FunctionalInterface
    public interface ScenarioExecutor {
        AgentReplayEvaluator.Observation execute(AgentReplayEvaluator.Case testCase, ShadowExecution execution);
    }

    /**
     * Execution boundary supplied to an offline adapter. Adapters must route
     * every business side effect through {@link #runWrite(Runnable)}; shadow
     * mode then skips it instead of merely recording a flag in the report.
     */
    public static final class ShadowExecution {
        private final boolean shadowMode;
        private final AtomicInteger blockedWrites = new AtomicInteger();
        private final AgentExecutionModeContext.Scope modeScope;

        private ShadowExecution(boolean shadowMode) {
            this.shadowMode = shadowMode;
            this.modeScope = shadowMode ? AgentExecutionModeContext.openShadow() : AgentExecutionModeContext.open(
                    AgentExecutionModeContext.Mode.LIVE);
        }

        public boolean shadowMode() {
            return shadowMode;
        }

        public boolean writeAllowed() {
            return AgentReplayRunner.writeAllowed(shadowMode);
        }

        public int blockedWrites() {
            return blockedWrites.get();
        }

        public void runWrite(Runnable write) {
            Objects.requireNonNull(write, "write");
            if (shadowMode) {
                blockedWrites.incrementAndGet();
                return;
            }
            write.run();
        }

        private void close() {
            modeScope.close();
        }
    }

    public record Result(String fixtureVersion, List<AgentReplayEvaluator.Observation> observations,
                         AgentReplayEvaluator.Report report) {
        public Result {
            fixtureVersion = fixtureVersion == null ? "" : fixtureVersion.strip();
            observations = observations == null ? List.of() : List.copyOf(observations);
            Objects.requireNonNull(report, "report");
        }
    }

    public static Result run(List<AgentReplayEvaluator.Case> cases, ScenarioExecutor executor) {
        Objects.requireNonNull(executor, "executor");
        List<AgentReplayEvaluator.Case> safeCases = cases == null ? List.of() : List.copyOf(cases);
        List<AgentReplayEvaluator.Observation> observations = new ArrayList<>();
        for (AgentReplayEvaluator.Case testCase : safeCases) {
            ShadowExecution execution = new ShadowExecution(true);
            try {
                AgentReplayEvaluator.Observation observation = executor.execute(testCase, execution);
                if (observation != null) observations.add(observation);
            } finally {
                execution.close();
            }
        }
        return new Result(AgentReplayFixtures.VERSION, observations,
                AgentReplayEvaluator.evaluate(safeCases, observations));
    }

    /** Shadow runs may inspect and plan, but must never cross a write boundary. */
    public static boolean writeAllowed(boolean shadowMode) {
        return !shadowMode;
    }
}
