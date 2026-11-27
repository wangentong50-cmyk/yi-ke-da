package com.example.ykdsummer.ai.orchestration;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.application.VisualRecommendationContext;

/**
 * Small execution boundary for explicitly delegated child tasks.
 *
 * <p>The executor propagates the parent turn, user scope and shared atomic
 * request budget to the worker thread. A child may only use the tools and
 * evidence already authorized by {@link AgentTaskContract}; this class does
 * not grant capabilities. The deadline prevents a late child result from
 * being published, while the child itself must remain read-only so that a
 * cancelled future cannot silently undo or duplicate a business write.</p>
 */
public final class BoundedAgentTaskExecutor {
    private final Executor executor;
    private final Clock clock;

    public BoundedAgentTaskExecutor(Executor executor) {
        this(executor, Clock.systemUTC());
    }

    BoundedAgentTaskExecutor(Executor executor, Clock clock) {
        this.executor = Objects.requireNonNull(executor, "executor");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public <T> CompletableFuture<T> submit(AgentTaskContract task, Supplier<T> work) {
        Objects.requireNonNull(task, "task");
        Objects.requireNonNull(work, "work");
        CapturedContext captured = new CapturedContext(
                AgentTurnContextHolder.current().orElse(null),
                AgentSessionContext.snapshot(),
                AgentExecutionBudgetHolder.current().orElseGet(() ->
                        new AgentExecutionBudget(task.maxModelRequests(), task.maxToolRounds())),
                AgentExecutionModeContext.current(),
                RecommendationPreferenceContext.current(), VisualRecommendationContext.snapshot(),AgentExpertContext.current());
        long timeoutMillis = Math.min(remainingMillis(task.deadline()),captured.budget().remainingTimeMillis());
        if (timeoutMillis <= 0) {
            return CompletableFuture.failedFuture(new AgentTaskDeadlineExceededException(task.taskId()));
        }
        CompletableFuture<T> future = CompletableFuture.supplyAsync(
                PipelineDiagnostics.captureSupplier(() -> run(task, work, captured)), executor);
        return future.orTimeout(timeoutMillis, TimeUnit.MILLISECONDS);
    }

    private <T> T run(AgentTaskContract task, Supplier<T> work, CapturedContext captured) {
        long started=System.nanoTime();
        checkDeadline(task);
        if(captured.budget().remainingTimeMillis()<=0)throw new AgentTaskDeadlineExceededException(task.taskId());
        AgentTurnContext turn = captured.turn() == null
                ? AgentTurnContext.create(captured.session().userId(),
                        AgentTurnContext.newBatchId(), 1, "agent-child", null)
                : captured.turn();
        AgentExpertContract.Intent priorExpert=AgentExpertContext.current();
        AgentExpertContext.set(captured.expertIntent());
        try (AgentExecutionBudgetHolder.Scope budgetScope = AgentExecutionBudgetHolder.open(captured.budget());
             AgentExecutionBudgetHolder.TaskScope taskBudgetScope = AgentExecutionBudgetHolder.openTaskBudget(
                     task.maxModelRequests(), task.maxToolRounds());
             AgentTurnContextHolder.Scope turnScope = AgentTurnContextHolder.open(turn);
             AgentSessionContext.Scope sessionScope = AgentSessionContext.open(captured.session());
             AgentExecutionModeContext.Scope modeScope = AgentExecutionModeContext.open(captured.mode());
             RecommendationPreferenceContext preferences = RecommendationPreferenceContext.restore(captured.preferences());
             VisualRecommendationContext visual = VisualRecommendationContext.open(captured.visual())) {
            AgentTurnContextHolder.transition(AgentTurnContext.Phase.WAITING_ASYNC_TASK);
            PipelineDiagnostics.record("CHILD_TASK_START",java.util.Map.of("taskId",task.taskId(),"parentTaskId",task.parentTaskId()==null?"":task.parentTaskId(),"role",task.role(),"deadline",task.deadline(),"modelBudget",task.maxModelRequests(),"toolBudget",task.maxToolRounds()));
            T result = work.get();
            checkDeadline(task);
            if(captured.budget().remainingTimeMillis()<=0)throw new AgentTaskDeadlineExceededException(task.taskId());
            PipelineDiagnostics.record("CHILD_TASK_END",java.util.Map.of("taskId",task.taskId(),"state","SUCCEEDED","elapsedMs",(System.nanoTime()-started)/1_000_000));
            return result;
        } catch(RuntimeException failed){
            PipelineDiagnostics.record("CHILD_TASK_FAILURE",java.util.Map.of("taskId",task.taskId(),"failure",PipelineDiagnostics.failure(failed),"elapsedMs",(System.nanoTime()-started)/1_000_000));throw failed;
        } finally {
            AgentExpertContext.set(priorExpert);
        }
    }

    private void checkDeadline(AgentTaskContract task) {
        if (!clock.instant().isBefore(task.deadline())) {
            throw new AgentTaskDeadlineExceededException(task.taskId());
        }
    }

    private long remainingMillis(Instant deadline) {
        Duration remaining = Duration.between(clock.instant(), deadline);
        if (remaining.isNegative() || remaining.isZero()) return 0L;
        try {
            return Math.max(1L, remaining.toMillis());
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private record CapturedContext(
            AgentTurnContext turn,
            AgentSessionContext.Snapshot session,
            AgentExecutionBudget budget,
            AgentExecutionModeContext.Mode mode,
            RecommendationPreferenceContext.Scope preferences,
            VisualRecommendationContext.State visual,
            AgentExpertContract.Intent expertIntent
    ) { }
}
