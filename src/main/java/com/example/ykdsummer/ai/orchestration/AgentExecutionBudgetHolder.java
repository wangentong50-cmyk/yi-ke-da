package com.example.ykdsummer.ai.orchestration;

import java.util.Optional;

/** Thread-scoped bridge for the synchronous parent request and nested Agent calls. */
public final class AgentExecutionBudgetHolder {
    private static final ThreadLocal<AgentExecutionBudget> CURRENT = new ThreadLocal<>();
    private static final ThreadLocal<TaskBudget> TASK = new ThreadLocal<>();

    private AgentExecutionBudgetHolder() { }

    public static Scope open(AgentExecutionBudget budget) {
        AgentExecutionBudget previous = CURRENT.get();
        CURRENT.set(budget);
        return new Scope(previous);
    }

    public static Optional<AgentExecutionBudget> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static boolean tryReserveModelRequest() {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null || budget.tryReserveModelRequest();
    }

    public static int remainingModelRequests() {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null ? Integer.MAX_VALUE : budget.remainingModelRequests();
    }

    public static boolean ensureModelRequestCapacity(int requiredTotal) {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null || budget.ensureModelRequestCapacity(requiredTotal);
    }

    public static int remainingToolRounds() {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null ? Integer.MAX_VALUE : budget.remainingToolRounds();
    }

    public static boolean ensureWorkflowCapacity(int modelTotal, int toolTotal) {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null || budget.ensureWorkflowCapacity(modelTotal, toolTotal);
    }

    public static boolean tryReserveToolRound() {
        AgentExecutionBudget budget = CURRENT.get();
        return budget == null || budget.tryReserveToolRound();
    }

    /**
     * Reserves a model call against the current child task as well as the parent
     * request. A child cannot refresh the parent's budget by running on another
     * executor thread.
     */
    public static boolean tryReserveTaskModelRequest() {
        TaskBudget task = TASK.get();
        return task == null || task.tryReserveModelRequest();
    }

    /** Returns the active child limit for diagnostics and bounded error messages. */
    public static int taskModelRequestLimit() {
        TaskBudget task = TASK.get();
        return task == null ? Integer.MAX_VALUE : task.maxModelRequests;
    }

    /** Same local child limit for a Spring AI tool-call round. */
    public static boolean tryReserveTaskToolRound() {
        TaskBudget task = TASK.get();
        return task == null || task.tryReserveToolRound();
    }

    /** Installs the per-task limits while preserving the shared parent budget. */
    public static TaskScope openTaskBudget(int maxModelRequests, int maxToolRounds) {
        TaskBudget previous = TASK.get();
        TASK.set(new TaskBudget(maxModelRequests, maxToolRounds,previous));
        return new TaskScope(previous);
    }

    public static final class Scope implements AutoCloseable {
        private final AgentExecutionBudget previous;
        private boolean closed;

        private Scope(AgentExecutionBudget previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
        }
    }

    public static final class TaskScope implements AutoCloseable {
        private final TaskBudget previous;
        private boolean closed;

        private TaskScope(TaskBudget previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous == null) TASK.remove(); else TASK.set(previous);
        }
    }

    private static final class TaskBudget {
        private final int maxModelRequests;
        private final int maxToolRounds;
        private int modelRequests;
        private int toolRounds;
        private final TaskBudget parent;

        private TaskBudget(int maxModelRequests, int maxToolRounds,TaskBudget parent) {
            if (maxModelRequests < 1) throw new IllegalArgumentException("maxModelRequests must be positive");
            if (maxToolRounds < 0) throw new IllegalArgumentException("maxToolRounds must not be negative");
            this.maxModelRequests = maxModelRequests;
            this.maxToolRounds = maxToolRounds;
            this.parent=parent;
        }

        private synchronized boolean tryReserveModelRequest() {
            if (modelRequests >= maxModelRequests) return false;
            if(parent!=null&&!parent.tryReserveModelRequest())return false;
            modelRequests++;
            return true;
        }

        private synchronized boolean tryReserveToolRound() {
            if (toolRounds >= maxToolRounds) return false;
            if(parent!=null&&!parent.tryReserveToolRound())return false;
            toolRounds++;
            return true;
        }
    }
}
