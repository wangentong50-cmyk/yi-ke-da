package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.memory.ConversationMemoryStore;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext;
import com.example.ykdsummer.ai.orchestration.AgentEvidenceValidator;
import com.example.ykdsummer.ai.orchestration.AgentMemoryVersionContext;
import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import com.example.ykdsummer.ai.orchestration.AgentTaskContract;
import com.example.ykdsummer.ai.orchestration.AgentTaskMemorySnapshot;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.orchestration.AgentTurnTraceRecorder;
import com.example.ykdsummer.ai.orchestration.BoundedAgentTaskExecutor;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import com.example.ykdsummer.fashion.application.OutfitRecommendationReviewService;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import jakarta.annotation.PreDestroy;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * Bounded orchestrator for the learning/demo fashion workflow.
 *
 * <p>The normal chat gateway remains the root executor. This component prepares
 * a small, read-only delegation tree before the root model performs the actual
 * recommendation or write tool call:</p>
 *
 * <pre>
 * root planner -> wardrobe/reference retrievers (parallel)
 *             -> stylist -> critic
 *             -> structured context returned to the root model
 * </pre>
 *
 * <p>Child agents never receive write tools. Their output is advisory context;
 * the existing backend route, hard quality gate, user confirmation and
 * idempotent business services remain authoritative.</p>
 */
@Service
public final class FashionMultiAgentOrchestrator {
    private static final Duration ROOT_DEADLINE = Duration.ofSeconds(150);
    private static final int MAX_CONTEXT_CHARS = 11_000;
    private static final int MAX_TASK_OUTPUT_CHARS = 2_400;
    private static final String INTERNAL_CONTEXT_START = "\n[内部多Agent协作上下文，仅供主模型规划，不要原样展示给用户]\n";
    private static final String INTERNAL_CONTEXT_END = "\n[/内部多Agent协作上下文]";

    private static final Set<String> WARDROBE_READ_TOOLS = Set.of(
            "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items", "get_fashion_profile");
    private static final Set<String> REFERENCE_READ_TOOLS = Set.of(
            "search_fashion_products", "search_fashion_references", "find_external_outfits");
    private static final Set<String> CONVERSATION_READ_TOOLS = Set.of(
            "search_conversation_history", "search_conversation_history_precise",
            "read_conversation_excerpt");

    private final ChatClient chatClient;
    private final ToolRegistry toolRegistry;
    private final BoundedAgentTaskExecutor taskExecutor;
    private final AgentTurnTraceRecorder traces;
    private final ObjectMapper objectMapper;
    private final AgentRunStore runStore;
    private final AgentEvidenceValidator evidenceValidator;
    private final ConversationMemoryStore memoryStore;
    private final ExecutorService workers;
    private volatile OutfitRecommendationReviewService reviewService;
    /** The business service is the authoritative semantic critic when enabled. */
    @Value("${app.fashion.outfit-recommendation.llm-soft-critic-enabled:false}")
    private boolean authoritativeSoftCriticEnabled;
    /** Keep the role/evidence ledger in the production path without paying for serial child-model turns. */
    @Value("${app.ai.multi-agent-deterministic-children-enabled:true}")
    private boolean deterministicChildMode;

    @Autowired
    public FashionMultiAgentOrchestrator(
            ChatModel chatModel,
            ToolRegistry toolRegistry,
            AgentTurnTraceRecorder traces,
            ObjectMapper objectMapper,
            ObjectProvider<AgentRunStore> runStores,
            ObjectProvider<AgentEvidenceValidator> evidenceValidators,
            ObjectProvider<ConversationMemoryStore> memoryStores
    ) {
        this(chatModel, toolRegistry, traces, objectMapper, newWorkerPool(),
                runStores.getIfAvailable(AgentRunStore::noop),
                evidenceValidators.getIfAvailable(AgentEvidenceValidator::noop),
                memoryStores == null ? null : memoryStores.getIfAvailable(() -> null));
    }

    FashionMultiAgentOrchestrator(
            ChatModel chatModel,
            ToolRegistry toolRegistry,
            AgentTurnTraceRecorder traces,
            ObjectMapper objectMapper,
            ExecutorService workers
    ) {
        this(chatModel, toolRegistry, traces, objectMapper, workers,
                AgentRunStore.noop(), AgentEvidenceValidator.noop(), null);
    }

    FashionMultiAgentOrchestrator(
            ChatModel chatModel,
            ToolRegistry toolRegistry,
            AgentTurnTraceRecorder traces,
            ObjectMapper objectMapper,
            ExecutorService workers,
            AgentRunStore runStore
    ) {
        this(chatModel, toolRegistry, traces, objectMapper, workers, runStore,
                AgentEvidenceValidator.noop(), null);
    }

    FashionMultiAgentOrchestrator(
            ChatModel chatModel,
            ToolRegistry toolRegistry,
            AgentTurnTraceRecorder traces,
            ObjectMapper objectMapper,
            ExecutorService workers,
            AgentRunStore runStore,
            AgentEvidenceValidator evidenceValidator
    ) {
        this(chatModel, toolRegistry, traces, objectMapper, workers, runStore, evidenceValidator, null);
    }

    FashionMultiAgentOrchestrator(
            ChatModel chatModel,
            ToolRegistry toolRegistry,
            AgentTurnTraceRecorder traces,
            ObjectMapper objectMapper,
            ExecutorService workers,
            AgentRunStore runStore,
            AgentEvidenceValidator evidenceValidator,
            ConversationMemoryStore memoryStore
    ) {
        this.chatClient = ChatClient.create(chatModel);
        this.toolRegistry = toolRegistry;
        this.traces = traces;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
        this.runStore = runStore == null
                ? AgentRunStore.noop() : runStore;
        this.evidenceValidator = evidenceValidator == null
                ? AgentEvidenceValidator.noop() : evidenceValidator;
        this.memoryStore = memoryStore;
        this.workers = workers;
        this.taskExecutor = new BoundedAgentTaskExecutor(workers);
    }

    /** Test/demo hook; production configuration is supplied by {@code @Value}. */
    void setAuthoritativeSoftCriticEnabled(boolean enabled) {
        this.authoritativeSoftCriticEnabled = enabled;
    }

    @Autowired(required = false)
    void setReviewService(OutfitRecommendationReviewService reviewService) {
        this.reviewService = reviewService;
    }

    /**
     * Prepares delegated evidence for an eligible recommendation request.
     * Returning empty means the normal single-agent route should be used.
     */
    public java.util.Optional<PreparedContext> prepare(
            String userId,
            List<ConversationMessage> history,
            String prompt,
            FashionIntentAnalyzer.Analysis analysis,
            Set<String> availableToolNames
    ) {
        return prepare(userId, history, prompt, analysis, availableToolNames, false);
    }

    /**
     * @param rootModelAlreadyReserved true for the production gateway, which
     * reserves the final root call at the AiChatService boundary before this
     * preparation starts; direct demo callers leave it false.
     */
    public java.util.Optional<PreparedContext> prepare(
            String userId,
            List<ConversationMessage> history,
            String prompt,
            FashionIntentAnalyzer.Analysis analysis,
            Set<String> availableToolNames,
            boolean rootModelAlreadyReserved
    ) {
        if (analysis == null || analysis.needsClarification()
                || (analysis.intent() != FashionIntentAnalyzer.Intent.RECOMMEND_OUTFIT
                && analysis.intent() != FashionIntentAnalyzer.Intent.REVIEW)) {
            return java.util.Optional.empty();
        }

        Set<String> available = knownAvailable(availableToolNames);
        var memoryVersion = AgentMemoryVersionContext.current().orElse(
                new AgentMemoryVersionContext.Version(userId, 0L, 0L));
        AgentTaskMemorySnapshot memorySnapshot = AgentTaskMemorySnapshot.from(
                memoryVersion.userId().isBlank() ? userId : memoryVersion.userId(),
                memoryVersion.memoryEpoch(), memoryVersion.summaryRevision(), history);
        Set<String> readTools = readToolsFor(analysis.sourcePolicy(), available);
        Set<String> rootTools = new LinkedHashSet<>(available);
        rootTools.addAll(readTools);
        AgentTaskContract root = AgentTaskContract.root(
                "main-" + UUID.randomUUID(), rootTools, Set.of(), 12, 8,
                Instant.now().plus(ROOT_DEADLINE));
        Instant runStartedAt = Instant.now();
        recordRunStart(root, userId, analysis, prompt);

        boolean deterministicChildrenForRequest = deterministicChildMode
                && (analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE
                || analysis.sourcePolicy() == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE);
        PlanSelection plan = deterministicChildrenForRequest
                ? new PlanSelection(deterministicRoles(analysis.sourcePolicy()), false,
                "deterministic_fast_plan", false, AiModelUsage.unknown())
                : plan(prompt, history, analysis, root, rootModelAlreadyReserved);
        if (analysis.intent() == FashionIntentAnalyzer.Intent.REVIEW
                && !plan.roles().contains(PlannedRole.CRITIC)) {
            List<PlannedRole> reviewRoles = new ArrayList<>(plan.roles());
            reviewRoles.add(PlannedRole.CRITIC);
            List<PlannedRole> bounded = fitRolesToRemainingBudget(reviewRoles, rootModelAlreadyReserved);
            if (!bounded.contains(PlannedRole.CRITIC)) {
                bounded = fitRolesToRemainingBudget(List.of(PlannedRole.CRITIC), rootModelAlreadyReserved);
            }
            plan = new PlanSelection(bounded, plan.fallback(), plan.reason() + ":review_critic_enforced",
                    plan.degraded(), plan.usage());
        }
        tracePlan(root, plan);
        boolean preparationDegraded = plan.fallback();
        List<TaskResult> results = new ArrayList<>();
        EvidenceRegistry evidenceRegistry = new EvidenceRegistry();
        TaskResult planResult = plan.asTaskResult(root.taskId());
        results.add(planResult);
        recordStep(root, userId, planResult, runStartedAt, Instant.now());
        updateRun(root, userId, plan.fallback() ? "DEGRADED" : "RUNNING", "RETRIEVING");

        List<PlannedRole> retrievalRoles = plan.roles().stream()
                .filter(role -> role == PlannedRole.WARDROBE_RETRIEVER || role == PlannedRole.REFERENCE_RETRIEVER)
                .distinct()
                .toList();
        List<CompletableFuture<TaskResult>> retrievals = new ArrayList<>();
        for (PlannedRole role : retrievalRoles) {
            Set<String> childTools = role == PlannedRole.WARDROBE_RETRIEVER
                    ? childReadTools(WARDROBE_READ_TOOLS, readTools)
                    : childReadTools(REFERENCE_READ_TOOLS, readTools);
            try {
                AgentTaskContract child = AgentTaskContract.child(
                        root,
                        root.taskId() + "-" + role.name().toLowerCase(Locale.ROOT),
                        AgentTaskContract.Role.RETRIEVER,
                        childTools,
                        Set.of(),
                        3,
                        2,
                        childDeadline(root, 110));
                retrievals.add(taskExecutor.submit(child, () -> {
                    if (!memorySnapshotCurrent(userId, memorySnapshot)) {
                        return memoryInvalidated(child);
                    }
                    return deterministicChildrenForRequest
                            ? executeDeterministicRetriever(child, userId, role, prompt, memorySnapshot, childTools)
                            : executeChild(child, userId, role, prompt, memorySnapshot, childTools, "retrieval");
                }));
            } catch (IllegalArgumentException | RejectedExecutionException failure) {
                TaskResult failed = TaskResult.failed(
                        root.taskId() + "-" + role.name().toLowerCase(Locale.ROOT),
                        root.taskId(), AgentTaskContract.Role.RETRIEVER,
                        statusFor(failure), "子检索任务未进入执行队列", List.of(), List.of(message(failure)), 0);
                results.add(failed);
                recordStep(root, userId, failed, Instant.now(), Instant.now());
            }
        }
        retrievals.forEach(future -> {
            TaskResult result = join(future, root.taskId());
            results.add(result);
            evidenceRegistry.accept(result);
            recordStep(root, userId, result, Instant.now(), Instant.now());
        });

        String retrievalContext = contextFor(results, Set.of(
                AgentTaskContract.Role.RETRIEVER));
        if (!memorySnapshotCurrent(userId, memorySnapshot)) {
            TaskResult invalidated = memoryInvalidated(root.taskId() + "-memory-after-retrieval",
                    root.taskId(), AgentTaskContract.Role.MAIN_AGENT);
            results.add(invalidated);
            recordStep(root, userId, invalidated, Instant.now(), Instant.now());
            updateRun(root, userId, "DEGRADED", "MEMORY_INVALIDATED");
            return java.util.Optional.of(memoryInvalidatedContext(root, results, invalidated));
        }
        updateRun(root, userId, "RUNNING", "STYLING");
        if (plan.roles().contains(PlannedRole.STYLIST)) {
            try {
                AgentTaskContract stylist = AgentTaskContract.child(
                        root, root.taskId() + "-stylist", AgentTaskContract.Role.STYLIST,
                        Set.of(), Set.of(), 1, 0, childDeadline(root, 120));
                TaskResult result = deterministicChildrenForRequest
                        ? deterministicDerivedResult(stylist, AgentTaskContract.Role.STYLIST,
                        deterministicStylistHandoff(evidenceRegistry), retrievalContext)
                        : submitSequential(stylist, userId, PlannedRole.STYLIST, prompt, memorySnapshot,
                        Set.of(), retrievalContext, root.taskId());
                result = evidenceRegistry.validateDerived(result);
                if (("INVALID_OUTPUT".equals(result.status())
                        || "NEEDS_MORE_DATA".equals(result.status()))
                        && evidenceRegistry.hasCandidates()) {
                    String fallbackOutput = deterministicStylistHandoff(evidenceRegistry);
                    if (!fallbackOutput.isBlank()) {
                        result = TaskResult.success(stylist.taskId(), stylist.parentTaskId(), stylist.role(),
                                fallbackOutput, List.of(), result.durationMs(), objectMapper,
                                retrievalContext, List.of(),
                                new AiModelUsage(result.promptTokens(), result.completionTokens(),
                                        result.totalTokens(), result.usageReported()), result.modelRequests())
                                .withWarning("deterministic_stylist_handoff");
                    }
                }
                results.add(result);
                evidenceRegistry.accept(result);
                recordStep(root, userId, result, Instant.now(), Instant.now());
            } catch (RuntimeException failure) {
                TaskResult failed = TaskResult.failed(
                        root.taskId() + "-stylist", root.taskId(), AgentTaskContract.Role.STYLIST,
                        statusFor(failure), "Stylist 子任务未进入可执行状态", List.of(),
                        List.of(message(failure)), 0);
                results.add(failed);
                recordStep(root, userId, failed, Instant.now(), Instant.now());
                preparationDegraded = true;
                updateRun(root, userId, "DEGRADED", "STYLING");
            }
        }

        // Do not run two semantic critics for one recommendation. When the
        // authoritative recommendation service has its LLM soft critic on,
        // it owns the single review/repair budget; this child critic is only
        // the learning-mode fallback when that service-level critic is off.
        if (plan.roles().contains(PlannedRole.CRITIC) && !authoritativeSoftCriticEnabled
                && memorySnapshotCurrent(userId, memorySnapshot)) {
            try {
                AgentTaskContract critic = AgentTaskContract.child(
                        root, root.taskId() + "-critic", AgentTaskContract.Role.CRITIC,
                        Set.of(), Set.of(), 1, 0, childDeadline(root, 130));
                String prior = contextFor(results, Set.of(
                        AgentTaskContract.Role.RETRIEVER, AgentTaskContract.Role.STYLIST));
                TaskResult result = deterministicChildrenForRequest
                        ? deterministicDerivedResult(critic, AgentTaskContract.Role.CRITIC,
                        analysis.intent() == FashionIntentAnalyzer.Intent.REVIEW
                                ? deterministicReviewHandoff(userId)
                                : deterministicCriticHandoff(evidenceRegistry), prior)
                        : submitSequential(critic, userId, PlannedRole.CRITIC, prompt, memorySnapshot,
                        Set.of(), prior, root.taskId());
                result = evidenceRegistry.validateDerived(result);
                results.add(result);
                evidenceRegistry.accept(result);
                recordStep(root, userId, result, Instant.now(), Instant.now());
            } catch (RuntimeException failure) {
                TaskResult failed = TaskResult.failed(
                        root.taskId() + "-critic", root.taskId(), AgentTaskContract.Role.CRITIC,
                        statusFor(failure), "Critic 子任务未进入可执行状态", List.of(),
                        List.of(message(failure)), 0);
                results.add(failed);
                recordStep(root, userId, failed, Instant.now(), Instant.now());
                preparationDegraded = true;
                updateRun(root, userId, "DEGRADED", "CRITIC");
            }
        }

        if (!memorySnapshotCurrent(userId, memorySnapshot)) {
            TaskResult invalidated = memoryInvalidated(root.taskId() + "-memory-before-root",
                    root.taskId(), AgentTaskContract.Role.MAIN_AGENT);
            results.add(invalidated);
            recordStep(root, userId, invalidated, Instant.now(), Instant.now());
            updateRun(root, userId, "DEGRADED", "MEMORY_INVALIDATED");
            return java.util.Optional.of(memoryInvalidatedContext(root, results, invalidated));
        }

        String context = contextFor(results, EnumSet.allOf(AgentTaskContract.Role.class));
        updateRun(root, userId, preparationDegraded ? "DEGRADED" : "PREPARED", "MAIN_AGENT");
        return java.util.Optional.of(new PreparedContext(
                root.taskId(), context, List.copyOf(results), preparationDegraded,
                preparationDegraded ? PreparedContext.Status.DEGRADED : PreparedContext.Status.READY));
    }

    private PreparedContext memoryInvalidatedContext(
            AgentTaskContract root, List<TaskResult> results, TaskResult invalidated
    ) {
        // Keep the full task list for the durable run ledger, but expose only
        // the invalidation signal to the root model. Old child output is never
        // a valid fallback after the authoritative memory version changed.
        return new PreparedContext(root.taskId(),
                contextFor(List.of(invalidated), Set.of(AgentTaskContract.Role.MAIN_AGENT)),
                List.copyOf(results), true, PreparedContext.Status.MEMORY_INVALIDATED);
    }

    private void recordRunStart(
            AgentTaskContract root,
            String userId,
            FashionIntentAnalyzer.Analysis analysis,
            String prompt
    ) {
        if (AgentExecutionModeContext.shadowReadOnly()) return;
        try {
            runStore.start(new AgentRunStore.Run(
                    root.taskId(),
                    userId,
                    analysis == null ? "" : analysis.intent().name(),
                    analysis == null ? "" : analysis.sourcePolicy().name(),
                    truncate(prompt, 800),
                    "RUNNING",
                    "PLANNING",
                    root.maxModelRequests(),
                    root.maxToolRounds(),
                    root.deadline(),
                    "fashion-agent-v2",
                    root.taskId(),
                    1,
                    "PLAN",
                    List.of(),
                    null));
        } catch (RuntimeException failure) {
            if (traces != null) traces.phase(
                    com.example.ykdsummer.ai.orchestration.AgentTurnContext.Phase.PLANNING,
                    "RUN_LEDGER_UNAVAILABLE");
        }
    }

    private void recordStep(
            AgentTaskContract root,
            String userId,
            TaskResult result,
            Instant startedAt,
            Instant completedAt
    ) {
        if (result == null) return;
        if (AgentExecutionModeContext.shadowReadOnly()) return;
        try {
            Instant completed = completedAt == null ? Instant.now() : completedAt;
            Instant started = startedAt == null ? completed : startedAt;
            long observedMs = Math.max(0L, Duration.between(started, completed).toMillis());
            // Several fast-path children complete between two adjacent clock
            // reads. Keep the ledger truthful by deriving a bounded start from
            // the measured task duration instead of recording a zero-width
            // interval for work that actually ran.
            if (observedMs < result.durationMs()) {
                started = completed.minusMillis(result.durationMs());
            }
            runStore.step(new AgentRunStore.Step(
                    root.taskId(),
                    userId,
                    result.taskId(),
                    result.parentTaskId(),
                    result.role().name(),
                    result.status(),
                    result.candidateRefs(),
                    result.evidenceIds(),
                    result.errorCode(),
                    result.modelRequests(),
                    result.toolRounds(),
                    started,
                    completed,
                    result.promptTokens(),
                    result.completionTokens(),
                    result.totalTokens(),
                    result.usageReported()));
        } catch (RuntimeException failure) {
            // The ledger is observability/recovery metadata, not the business
            // write authority; a ledger outage must not rerun a child task.
        }
        if (result.usageReported()) {
            try {
                runStore.recordUsage(root.taskId(), userId, result.promptTokens(),
                        result.completionTokens(), result.totalTokens(), true);
            } catch (RuntimeException failure) {
                // Usage aggregation is advisory; the step itself remains available.
            }
        }
        try {
            String state = isSuccessful(result.status()) ? "RUNNING" : "DEGRADED";
            runStore.updateState(root.taskId(), userId, state, result.role().name(),
                    result.role().name(), result.candidateRefs(), null);
        } catch (RuntimeException failure) {
            // State enrichment is advisory; it must not change task execution.
        }
    }

    private static boolean isSuccessful(String status) {
        return "SUCCESS".equalsIgnoreCase(status) || "PASS".equalsIgnoreCase(status);
    }

    private void updateRun(AgentTaskContract root, String userId, String status, String stage) {
        if (AgentExecutionModeContext.shadowReadOnly()) return;
        try {
            runStore.update(root.taskId(), userId, status, stage);
        } catch (RuntimeException failure) {
            // Fail open for the learning-mode advisory ledger.
        }
    }

    private PlanSelection plan(
            String prompt,
            List<ConversationMessage> history,
            FashionIntentAnalyzer.Analysis analysis,
            AgentTaskContract root,
            boolean rootModelAlreadyReserved
    ) {
        List<PlannedRole> fallback = deterministicRoles(analysis.sourcePolicy());
        int fallbackCost = estimatedModelCalls(fallback);
        if (AgentExecutionBudgetHolder.remainingModelRequests() < fallbackCost + 1) {
            return new PlanSelection(
                    fitRolesToRemainingBudget(fallback, rootModelAlreadyReserved), true,
                    "deterministic_plan_budget", true, AiModelUsage.unknown());
        }
        if (!AgentExecutionBudgetHolder.tryReserveModelRequest()) {
            return new PlanSelection(fitRolesToRemainingBudget(fallback, rootModelAlreadyReserved), true,
                    "planner_budget_exhausted", true, AiModelUsage.unknown());
        }
        String userInput = """
                用户请求：%s
                已确认意图：%s
                已确认来源边界：%s
                目标对象：%s
                最近上下文：%s
                """.formatted(safe(prompt), analysis.intent(), analysis.sourcePolicy(),
                analysis.targetEntity(), compactHistory(history));
        try {
            ChatResponse response = chatClientCall("""
                    你是穿搭任务的主编排器，只负责选择受限子 Agent，不执行工具。
                    只能从以下角色中选择：WARDROBE_RETRIEVER、REFERENCE_RETRIEVER、STYLIST、CRITIC。
                    个人衣柜来源只能选择 WARDROBE_RETRIEVER；外部候选来源只能选择 REFERENCE_RETRIEVER；
                    CROSS_SOURCE 才能选择两种检索角色。STYLIST 负责基于检索结果生成候选组合，复杂请求选择 CRITIC。
                    简单请求也至少选择一个合适的检索角色和 STYLIST。
                    如果最终业务服务已经启用权威软评审，则不要选择 CRITIC。
                    只返回 JSON：{"roles":["WARDROBE_RETRIEVER","STYLIST"],"reason":"..."}。
                    不要返回工具名、用户 ID 或数据库操作。
                    """, userInput, List.of());
            List<PlannedRole> parsed = parseRoles(response, analysis.sourcePolicy());
            if (!parsed.isEmpty()) {
                List<PlannedRole> bounded = fitRolesToRemainingBudget(parsed, rootModelAlreadyReserved);
                boolean degraded = !bounded.equals(parsed);
                return new PlanSelection(bounded, degraded, degraded ? "plan_trimmed_to_budget" : "llm_plan",
                        degraded, responseUsage(response));
            }
        } catch (RuntimeException failure) {
            return new PlanSelection(fitRolesToRemainingBudget(fallback, rootModelAlreadyReserved), true,
                    "planner_unavailable", true, AiModelUsage.unknown());
        }
        return new PlanSelection(fitRolesToRemainingBudget(fallback, rootModelAlreadyReserved), true,
                "planner_invalid_output", true, AiModelUsage.unknown());
    }

    /** Keep a plan that still has room for every role's bounded model call. */
    private static List<PlannedRole> fitRolesToRemainingBudget(
            List<PlannedRole> roles, boolean rootModelAlreadyReserved
    ) {
        List<PlannedRole> result = roles == null ? List.of() : new ArrayList<>(roles);
        int childCapacity = AgentExecutionBudgetHolder.remainingModelRequests()
                - (rootModelAlreadyReserved ? 0 : 1);
        if (childCapacity <= 0) return List.of();
        if (estimatedModelCalls(result) <= childCapacity) return List.copyOf(result);

        // A stylist without a retriever result is not a useful degraded plan.
        // Preserve retrieval dependencies first, then add the stylist, and only
        // use the remaining capacity for the optional critic.
        LinkedHashSet<PlannedRole> unique = new LinkedHashSet<>(result);
        List<PlannedRole> retrieval = unique.stream()
                .filter(role -> role == PlannedRole.WARDROBE_RETRIEVER
                        || role == PlannedRole.REFERENCE_RETRIEVER)
                .toList();
        List<PlannedRole> bounded = new ArrayList<>();
        int used = 0;
        for (PlannedRole role : retrieval) {
            int cost = estimatedModelCalls(role);
            if (used + cost > childCapacity) break;
            bounded.add(role);
            used += cost;
        }
        if (unique.contains(PlannedRole.STYLIST)
                && used + estimatedModelCalls(PlannedRole.STYLIST) <= childCapacity) {
            bounded.add(PlannedRole.STYLIST);
            used += estimatedModelCalls(PlannedRole.STYLIST);
        }
        if (unique.contains(PlannedRole.CRITIC)
                && used + estimatedModelCalls(PlannedRole.CRITIC) <= childCapacity) {
            bounded.add(PlannedRole.CRITIC);
        }
        return List.copyOf(bounded);
    }

    private static int estimatedModelCalls(List<PlannedRole> roles) {
        return roles == null ? 0 : roles.stream().mapToInt(FashionMultiAgentOrchestrator::estimatedModelCalls).sum();
    }

    private static int estimatedModelCalls(PlannedRole role) {
        return switch (role) {
            case WARDROBE_RETRIEVER, REFERENCE_RETRIEVER -> 2;
            case STYLIST, CRITIC -> 1;
        };
    }

    private TaskResult executeDeterministicRetriever(
            AgentTaskContract task,
            String userId,
            PlannedRole role,
            String prompt,
            AgentTaskMemorySnapshot memorySnapshot,
            Set<String> childTools
    ) {
        long startedAt = System.nanoTime();
        traceTask(task, "RUNNING", true, 0);
        if (!memorySnapshotCurrent(userId, memorySnapshot)) {
            TaskResult result = memoryInvalidated(task);
            traceTask(task, result.status(), false, result.durationMs());
            return result;
        }
        EvidenceLedger evidence = new EvidenceLedger("");
        List<ToolCallback> callbacks = callbacksFor(task, childTools, evidence);
        PrefetchResult prefetch = switch (role) {
            case WARDROBE_RETRIEVER -> prefetchWardrobeEvidence(callbacks, prompt);
            case REFERENCE_RETRIEVER -> prefetchReferenceEvidence(callbacks, prompt);
            default -> PrefetchResult.empty();
        };
        String output = prefetch.successful()
                ? deterministicEvidenceHandoff(role, evidence)
                : "{\"status\":\"NEEDS_MORE_DATA\",\"candidateRefs\":[],\"evidenceIds\":[],"
                + "\"summary\":\"没有取得可验证的只读检索证据。\"}";
        TaskResult result = TaskResult.success(
                task.taskId(), task.parentTaskId(), task.role(), output, childTools.stream().toList(),
                elapsedMillis(startedAt), objectMapper, evidence.snapshot(), evidence.outcomes(),
                AiModelUsage.unknown(), 0);
        result = validateResult(userId, role, result);
        traceTask(task, result.status(), result.status().equals("SUCCESS"), result.durationMs());
        return result;
    }

    private TaskResult deterministicDerivedResult(
            AgentTaskContract task,
            AgentTaskContract.Role role,
            String output,
            String evidenceSource
    ) {
        return TaskResult.success(
                task.taskId(), task.parentTaskId(), role, output, List.of(), 0,
                objectMapper, evidenceSource, List.of(), AiModelUsage.unknown(), 0);
    }

    private String deterministicReviewHandoff(String userId) {
        OutfitRecommendationReviewService service = reviewService;
        if (service == null) return deterministicCriticHandoff(null);
        try {
            OutfitRecommendationReviewService.ReviewResult review = service.review(userId, null);
            var root = objectMapper.createObjectNode();
            boolean completed = review.completed();
            root.put("decision", completed ? "PASS" : "ABSTAIN");
            var indexes = root.putArray("candidateIndexes");
            var issues = root.putArray("issues");
            var warnings = root.putArray("warnings");
            var reviews = root.putArray("reviews");
            for (int index = 0; index < review.options().size(); index++) {
                OutfitRecommendationReviewService.OptionReview option = review.options().get(index);
                indexes.add(index);
                var item = reviews.addObject();
                item.put("rank", option.rank());
                putNullable(item, "formality", option.formality());
                putNullable(item, "comfort", option.comfort());
                putNullable(item, "colorHarmony", option.colorHarmony());
                putNullable(item, "overall", option.overall());
                item.put("confidence", option.confidence());
                item.putPOJO("evidence", option.evidence());
                item.putPOJO("missingFields", option.missingFields());
                item.putPOJO("issues", option.issues());
                option.issues().forEach(issues::add);
                option.missingFields().forEach(value -> warnings.add("第" + option.rank() + "套证据缺口：" + value));
            }
            if (!completed) warnings.add(review.summary());
            root.put("lowestRank", review.lowestRank());
            root.put("summary", review.summary());
            return root.toString();
        } catch (RuntimeException failure) {
            return deterministicCriticHandoff(null);
        }
    }

    private static void putNullable(com.fasterxml.jackson.databind.node.ObjectNode node,
                                    String name, Double value) {
        if (value == null) node.putNull(name);
        else node.put(name, value);
    }

    private static String deterministicCriticHandoff(EvidenceRegistry evidenceRegistry) {
        int candidateCount = evidenceRegistry == null ? 0 : evidenceRegistry.candidateRefsSnapshot().size();
        // A candidate pool is not an outfit quality review. The business hard gate
        // reviews actual combinations after the main Agent invokes recommendation.
        String decision = "ABSTAIN";
        StringBuilder indexes = new StringBuilder("[");
        for (int index = 0; index < candidateCount; index++) {
            if (index > 0) indexes.append(',');
            indexes.append(index);
        }
        return "{\"decision\":\"" + decision + "\",\"candidateIndexes\":" + indexes
                + "],\"issues\":[],\"warnings\":[\"candidate_pool_only_requires_authoritative_outfit_review\"]}";
    }

    private TaskResult executeChild(
            AgentTaskContract task,
            String userId,
            PlannedRole role,
            String prompt,
            AgentTaskMemorySnapshot memorySnapshot,
            Set<String> childTools,
            String supportingContext
    ) {
        long startedAt = System.nanoTime();
        traceTask(task, "RUNNING", true, 0);
        if (!memorySnapshotCurrent(userId, memorySnapshot)) {
            TaskResult result = memoryInvalidated(task);
            traceTask(task, result.status(), false, result.durationMs());
            return result;
        }
        // Reserve the child-local quota first. If this child is exhausted, the
        // parent request must not lose a shared model slot for a call we will
        // not execute.
        if (!AgentExecutionBudgetHolder.tryReserveTaskModelRequest()
                || !AgentExecutionBudgetHolder.tryReserveModelRequest()) {
            TaskResult result = TaskResult.failed(task.taskId(), task.parentTaskId(), task.role(),
                    "BUDGET_EXHAUSTED", "子 Agent 没有剩余模型预算", childTools.stream().toList(),
                    List.of("parent_or_task_model_budget_exhausted"), elapsedMillis(startedAt));
            traceTask(task, result.status(), false, result.durationMs());
            return result;
        }
        try {
            String system = systemPrompt(role);
            if (!memorySnapshotCurrent(userId, memorySnapshot)) {
                TaskResult result = memoryInvalidated(task);
                traceTask(task, result.status(), false, result.durationMs());
                return result;
            }
            EvidenceLedger evidence = new EvidenceLedger(supportingContext);
            List<ToolCallback> callbacks = callbacksFor(task, childTools, evidence);
            PrefetchResult prefetch = role == PlannedRole.WARDROBE_RETRIEVER
                    ? prefetchWardrobeEvidence(callbacks, prompt)
                    : PrefetchResult.empty();
            String input = childInput(role, prompt, memorySnapshot,
                    prefetch.successful() ? supportingContext + "\n" + prefetch.evidence() : supportingContext);
            ChatResponse response = callbacks.isEmpty() || prefetch.successful()
                    ? chatClientCall(system, input, List.of())
                    : chatClientCall(system, input, callbacks);
            String output = responseText(response);
            AiModelUsage usage = responseUsage(response);
            int modelRequests = 1;
            if (output.isBlank()) {
                TaskResult result = TaskResult.failed(task.taskId(), task.parentTaskId(), task.role(),
                        "EMPTY_RESPONSE", "子 Agent 返回为空", childTools.stream().toList(),
                        List.of("empty_child_response"), elapsedMillis(startedAt));
                traceTask(task, result.status(), false, result.durationMs());
                return result;
            }
            TaskResult result = TaskResult.success(task.taskId(), task.parentTaskId(), task.role(),
                    output, childTools.stream().toList(), elapsedMillis(startedAt), objectMapper,
                    evidence.snapshot(), evidence.outcomes(), usage, modelRequests);
            boolean repairable = isRepairableHandoff(role, result, evidence);
            boolean repairBudgetAvailable = repairable
                    && AgentExecutionBudgetHolder.tryReserveTaskModelRequest()
                    && AgentExecutionBudgetHolder.tryReserveModelRequest();
            if (repairBudgetAvailable) {
                ChatResponse repair = chatClientCall(repairSystemPrompt(role),
                        repairInput(prompt, memorySnapshot, output, evidence.snapshot()), List.of());
                String repairedOutput = responseText(repair);
                AiModelUsage repairUsage = responseUsage(repair);
                modelRequests++;
                result = result.withAdditionalModelUsage(1, repairUsage);
                if (!repairedOutput.isBlank()) {
                    TaskResult repaired = TaskResult.success(task.taskId(), task.parentTaskId(), task.role(),
                            repairedOutput, childTools.stream().toList(), elapsedMillis(startedAt), objectMapper,
                            evidence.snapshot(), evidence.outcomes(), mergeUsage(usage, repairUsage), modelRequests);
                    if (!"INVALID_OUTPUT".equals(repaired.status())) {
                        result = repaired.withWarning("structured_handoff_repaired");
                    } else {
                        result = result.withWarning("structured_handoff_repair_failed");
                    }
                } else {
                    result = result.withWarning("structured_handoff_repair_empty");
                }
            } else if (repairable) {
                result = result.withWarning("structured_handoff_repair_budget_exhausted");
            }
            if (shouldUseDeterministicEvidenceHandoff(role, result, evidence)) {
                String fallbackOutput = deterministicEvidenceHandoff(role, evidence);
                if (!fallbackOutput.isBlank()) {
                    TaskResult recovered = TaskResult.success(task.taskId(), task.parentTaskId(), task.role(),
                            fallbackOutput, childTools.stream().toList(), elapsedMillis(startedAt), objectMapper,
                            evidence.snapshot(), evidence.outcomes(),
                            new AiModelUsage(result.promptTokens(), result.completionTokens(),
                                    result.totalTokens(), result.usageReported()), result.modelRequests());
                    result = recovered.withWarning("deterministic_evidence_handoff");
                }
            }
            if ((role == PlannedRole.WARDROBE_RETRIEVER || role == PlannedRole.REFERENCE_RETRIEVER)
                    && !result.candidateRefs().isEmpty() && result.evidenceIds().isEmpty()) {
                List<String> toolEvidence = evidence.outcomes().stream()
                        .filter(outcome -> outcome != null && outcome.status() == ToolOutcome.Status.SUCCEEDED)
                        .map(ToolOutcome::toolName)
                        .filter(value -> value != null && !value.isBlank())
                        .distinct()
                        .toList();
                if (!toolEvidence.isEmpty()) result = result.withEvidenceIds(toolEvidence);
            }
            result = validateResult(userId, role, result);
            traceTask(task, result.status(), true, result.durationMs());
            return result;
        } catch (RuntimeException failure) {
            TaskResult result = TaskResult.failed(task.taskId(), task.parentTaskId(), task.role(),
                    statusFor(failure), "子 Agent 执行失败：" + message(failure), childTools.stream().toList(),
                    List.of(message(failure)), elapsedMillis(startedAt));
            traceTask(task, result.status(), false, result.durationMs());
            return result;
        }
    }

    /**
     * A Retriever must not lose an entire recommendation because a model chose
     * not to emit a tool call within the short request budget. The prefetch is
     * one bounded, read-only call against the exact child tool contract; the
     * model still interprets the evidence and cannot write any business data.
     */
    private PrefetchResult prefetchWardrobeEvidence(List<ToolCallback> callbacks, String prompt) {
        if (callbacks == null || callbacks.isEmpty()) return PrefetchResult.empty();
        ToolCallback search = callbacks.stream()
                .filter(callback -> callback != null && callback.getToolDefinition() != null)
                .filter(callback -> "search_wardrobe".equals(callback.getToolDefinition().name()))
                .findFirst().orElse(null);
        if (search == null
                || !AgentExecutionBudgetHolder.tryReserveTaskToolRound()
                || !AgentExecutionBudgetHolder.tryReserveToolRound()) {
            return PrefetchResult.empty();
        }
        try {
            com.fasterxml.jackson.databind.node.ObjectNode request = objectMapper.createObjectNode();
            request.put("categoryCode", "");
            request.put("color", "");
            request.putArray("styleTags");
            request.put("fitCode", "");
            request.put("patternCode", "");
            request.putArray("seasonTags");
            request.putArray("occasionTags");
            request.put("material", "");
            request.put("limit", 12);
            // A full-outfit request is not a single-garment filter. Let the
            // Retriever collect a bounded current wardrobe candidate pool and
            // leave outfit composition and hard exclusions to the authoritative
            // recommendation tool. This evidence prefetch uses a fresh pool;
            // the backend-validated root decision applies the precise item filters.
            // Collect an owned bounded pool. Intent and exclusions belong to the
            // already validated route, never a second keyword parser.
            request.put("query", "");
            request.put("sourceScope", "PERSONAL_WARDROBE");
            request.put("freshSearch", true);
            String value = search.call(request.toString());
            if (value == null || value.isBlank()) return PrefetchResult.empty();
            return new PrefetchResult(true, value);
        } catch (RuntimeException ignored) {
            return PrefetchResult.empty();
        }
    }

    /**
     * Public-reference retrieval is also deterministic once the route and
     * source boundary are known. The catalog tool already owns semantic and
     * structured parsing, so a second child model is redundant here.
     */
    private PrefetchResult prefetchReferenceEvidence(List<ToolCallback> callbacks, String prompt) {
        if (callbacks == null || callbacks.isEmpty()) return PrefetchResult.empty();
        ToolCallback search = callbacks.stream()
                .filter(callback -> callback != null && callback.getToolDefinition() != null)
                .filter(callback -> "search_fashion_products".equals(callback.getToolDefinition().name()))
                .findFirst().orElse(null);
        if (search == null
                || !AgentExecutionBudgetHolder.tryReserveTaskToolRound()
                || !AgentExecutionBudgetHolder.tryReserveToolRound()) {
            return PrefetchResult.empty();
        }
        try {
            com.fasterxml.jackson.databind.node.ObjectNode request = objectMapper.createObjectNode();
            request.put("categoryCode", "");
            request.put("keyword", truncate(prompt, 600));
            request.put("color", "");
            request.put("styleTag", "");
            request.put("seasonTag", "");
            request.put("occasionTag", "");
            request.put("fitCode", "");
            request.put("limit", 6);
            request.put("sourceScope", "EXTERNAL_CANDIDATE");
            String value = search.call(request.toString());
            if (value == null || value.isBlank()) return PrefetchResult.empty();
            return new PrefetchResult(true, value);
        } catch (RuntimeException ignored) {
            return PrefetchResult.empty();
        }
    }

    private record PrefetchResult(boolean successful, String evidence) {
        private static PrefetchResult empty() {
            return new PrefetchResult(false, "");
        }
    }

    private ChatResponse chatClientCall(String system, String user, List<ToolCallback> callbacks) {
        List<Message> messages = List.of(new SystemMessage(system), new UserMessage(safe(user)));
        if (callbacks == null || callbacks.isEmpty()) {
            return chatClient.prompt(new Prompt(messages)).call().chatResponse();
        }
        return chatClient.prompt(new Prompt(messages)).toolCallbacks(callbacks).call().chatResponse();
    }

    private static AiModelUsage responseUsage(ChatResponse response) {
        if (response == null || response.getMetadata() == null) return AiModelUsage.unknown();
        Usage usage = response.getMetadata().getUsage();
        if (usage == null) return AiModelUsage.unknown();
        return AiModelUsage.reported(nonNegative(usage.getPromptTokens()),
                nonNegative(usage.getCompletionTokens()), nonNegative(usage.getTotalTokens()));
    }

    private static AiModelUsage mergeUsage(AiModelUsage first, AiModelUsage second) {
        AiModelUsage left = first == null ? AiModelUsage.unknown() : first;
        AiModelUsage right = second == null ? AiModelUsage.unknown() : second;
        return new AiModelUsage(left.promptTokens() + right.promptTokens(),
                left.completionTokens() + right.completionTokens(),
                left.totalTokens() + right.totalTokens(), left.reported() || right.reported());
    }

    private static boolean isRepairableHandoff(
            PlannedRole role, TaskResult result, EvidenceLedger evidence
    ) {
        return role == PlannedRole.REFERENCE_RETRIEVER
                && result != null
                && ("INVALID_OUTPUT".equals(result.status()) || "NEEDS_MORE_DATA".equals(result.status()))
                && result.candidateRefs().isEmpty()
                && evidence != null
                && evidence.hasSuccessfulToolOutcome();
    }

    private static boolean shouldUseDeterministicEvidenceHandoff(
            PlannedRole role, TaskResult result, EvidenceLedger evidence
    ) {
        return role == PlannedRole.WARDROBE_RETRIEVER
                && result != null
                && result.candidateRefs().isEmpty()
                && ("INVALID_OUTPUT".equals(result.status())
                || "NEEDS_MORE_DATA".equals(result.status())
                || "NO_RESULT".equals(result.status()))
                && evidence != null
                && evidence.hasSuccessfulToolOutcome();
    }

    /**
     * The final fallback is intentionally evidence-only. It never invents a
     * wardrobe id or image version; it merely turns the backend's own mapping
     * into the child handoff shape so downstream derived roles can continue.
     */
    private static String deterministicEvidenceHandoff(PlannedRole role, EvidenceLedger evidence) {
        if (evidence == null) return "";
        List<String> references = role == PlannedRole.WARDROBE_RETRIEVER
                ? evidence.candidateRefsFromSource()
                : evidence.externalCandidateRefsFromSource();
        if (references.isEmpty()) return "";
        StringBuilder output = new StringBuilder(
                "{\"status\":\"SUCCESS\",\"candidateRefs\":[");
        for (int index = 0; index < references.size(); index++) {
            if (index > 0) output.append(',');
            String reference = references.get(index);
            int marker = reference.lastIndexOf("@v");
            String candidateId = marker > 0 ? reference.substring(0, marker) : reference;
            output.append("{\"candidateId\":\"").append(candidateId).append('"');
            if (marker > 0) {
                output.append(",\"assetVersion\":").append(reference.substring(marker + 2));
            }
            output.append('}');
        }
        String summary = role == PlannedRole.WARDROBE_RETRIEVER
                ? "候选来自当前个人衣橱后端证据。"
                : "候选来自当前公共参考库后端证据。";
        return output.append("],\"evidenceIds\":[\"")
                .append(role == PlannedRole.WARDROBE_RETRIEVER ? "search_wardrobe" : "search_fashion_products")
                .append("\"],\"summary\":\"").append(summary).append("\"}")
                .toString();
    }

    private static String deterministicStylistHandoff(EvidenceRegistry evidenceRegistry) {
        if (evidenceRegistry == null || !evidenceRegistry.hasCandidates()) return "";
        List<String> candidates = evidenceRegistry.candidateRefsSnapshot();
        List<String> evidence = evidenceRegistry.evidenceIdsSnapshot();
        String candidateJson = candidates.stream()
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        String evidenceJson = evidence.stream()
                .map(value -> "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        return "{\"status\":\"SUCCESS\",\"candidateRefs\":[" + candidateJson
                + "],\"evidenceIds\":[" + evidenceJson
                + "],\"summary\":\"基于已验证个人衣橱候选池，交由评审子 Agent 继续检查。\"}";
    }

    private static String repairSystemPrompt(PlannedRole role) {
        String scope = role == PlannedRole.WARDROBE_RETRIEVER
                ? "PERSONAL_WARDROBE" : "PUBLIC_REFERENCE";
        return """
                你是结构化交接修复器。只根据输入中已经出现的后端证据，修复检索子 Agent 的交接格式。
                来源边界必须保持为 %s。不得调用工具、不得补造编号、不得把自然语言建议当作证据。
                只输出一个合法 JSON，不要 Markdown、解释或前后缀：
                {"status":"SUCCESS|NO_RESULT|NEEDS_MORE_DATA","candidateRefs":[{"candidateId":"...","assetVersion":1}],"evidenceIds":["..."],"summary":"..."}
                如果证据不足，返回 NEEDS_MORE_DATA 或 NO_RESULT，并将引用数组置空。
                """.formatted(scope);
    }

    private static String repairInput(
            String prompt, AgentTaskMemorySnapshot memorySnapshot, String originalOutput, String evidence
    ) {
        return "用户请求：" + safe(prompt)
                + "\n共享记忆快照=" + (memorySnapshot == null ? "" : memorySnapshot.snapshotId())
                + "\n原始子 Agent 输出：\n" + truncate(originalOutput, 3_000)
                + "\n已登记后端证据：\n" + truncate(evidence, 9_000);
    }

    private static long nonNegative(Integer value) {
        return value == null ? 0L : Math.max(0L, value.longValue());
    }

    private TaskResult submitSequential(
            AgentTaskContract task,
            String userId,
            PlannedRole role,
            String prompt,
            AgentTaskMemorySnapshot memorySnapshot,
            Set<String> childTools,
            String supportingContext,
            String parentTaskId
    ) {
        try {
            return taskExecutor.submit(task, () -> executeChild(
                    task, userId, role, prompt, memorySnapshot, childTools, supportingContext)).join();
        } catch (RuntimeException failure) {
            return TaskResult.failed(task.taskId(), parentTaskId, task.role(), statusFor(failure),
                    "子 Agent 未完成", childTools.stream().toList(), List.of(message(failure)), 0);
        }
    }

    /**
     * The ThreadLocal snapshot is only an immutable request view. This second
     * check reads the authoritative store so a child cannot continue after a
     * clear or a concurrent summary commit changed the memory version.
     */
    private boolean memorySnapshotCurrent(String userId, AgentTaskMemorySnapshot snapshot) {
        // Shadow requests intentionally do not load durable conversation
        // memory. Comparing their synthetic 0/0 snapshot against a real
        // user's current version would manufacture MEMORY_INVALIDATED and
        // hide the routing/agent behavior the shadow run is meant to measure.
        if (AgentExecutionModeContext.shadowReadOnly()) return true;
        if (memoryStore == null || snapshot == null) return true;
        try {
            return memoryStore.currentVersion(userId)
                    .map(current -> current.memoryEpoch() == snapshot.memoryEpoch()
                            && current.summaryRevision() == snapshot.summaryRevision())
                    .orElse(true);
        } catch (RuntimeException ignored) {
            // A failed authoritative check is not permission to use stale
            // context. The task is stopped and the root receives a degraded
            // result that can be replanned from a fresh snapshot.
            return false;
        }
    }

    private static TaskResult memoryInvalidated(AgentTaskContract task) {
        return memoryInvalidated(task.taskId(), task.parentTaskId(), task.role());
    }

    private static TaskResult memoryInvalidated(
            String taskId, String parentTaskId, AgentTaskContract.Role role) {
        return TaskResult.failed(taskId, parentTaskId, role, "MEMORY_INVALIDATED",
                "共享记忆版本已变化，丢弃旧快照并停止该子任务", List.of(),
                List.of("authoritative_memory_version_changed"), 0);
    }

    private TaskResult validateResult(String userId, PlannedRole role, TaskResult result) {
        if ((role != PlannedRole.WARDROBE_RETRIEVER && role != PlannedRole.REFERENCE_RETRIEVER)
                || result == null
                || result.candidateRefs().isEmpty()) return result;
        try {
            String namespace = role == PlannedRole.WARDROBE_RETRIEVER
                    ? "PERSONAL_WARDROBE" : "PUBLIC_REFERENCE";
            AgentEvidenceValidator.Validation validation = evidenceValidator.validate(
                    userId, AgentTaskContract.Role.RETRIEVER,
                    result.candidateRefs(), result.evidenceIds(), namespace);
            if (validation == null || !validation.authoritative()) return result;
            return result.withEvidenceValidation(validation);
        } catch (RuntimeException failure) {
            return result.withEvidenceValidation(new AgentEvidenceValidator.Validation(
                    List.of(), List.of(), List.of("backend_evidence_validation_unavailable"), true));
        }
    }

    private List<ToolCallback> callbacksFor(
            AgentTaskContract task, Set<String> names, EvidenceLedger evidence
    ) {
        if (toolRegistry == null || names.isEmpty()) return List.of();
        try {
            return toolRegistry.allToolCallbacks().stream()
                    .filter(callback -> callback != null && callback.getToolDefinition() != null)
                    .filter(callback -> task.permitsTool(callback.getToolDefinition().name()))
                    .filter(callback -> AgentToolCatalog.find(callback.getToolDefinition().name())
                            .map(definition -> definition.risk() == AgentToolCatalog.Risk.READ_ONLY)
                            .orElse(false))
                    .map(callback -> traceCallback(callback, evidence))
                    .toList();
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private ToolCallback traceCallback(ToolCallback delegate, EvidenceLedger evidence) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return delegate.getToolDefinition();
            }

            @Override
            public ToolMetadata getToolMetadata() {
                return delegate.getToolMetadata();
            }

            @Override
            public String call(String toolInput) {
                long startedAt = System.nanoTime();
                try {
                    String value = delegate.call(toolInput);
                    long durationMs = elapsedMillis(startedAt);
                    ToolOutcome outcome = ToolOutcome.fromResponse(
                            delegate.getToolDefinition().name(), value, durationMs);
                    evidence.outcome(outcome);
                    if (outcome.status() == ToolOutcome.Status.SUCCEEDED) {
                        evidence.record(delegate.getToolDefinition().name(), value);
                    }
                    if (traces != null) traces.tool(delegate.getToolDefinition().name(),
                            outcome.status() == ToolOutcome.Status.SUCCEEDED, durationMs);
                    return value;
                } catch (RuntimeException failure) {
                    long durationMs = elapsedMillis(startedAt);
                    evidence.outcome(ToolOutcome.fromFailure(
                            delegate.getToolDefinition().name(), failure, durationMs));
                    if (traces != null) traces.tool(delegate.getToolDefinition().name(), false, durationMs);
                    throw failure;
                }
            }

            @Override
            public String call(String toolInput, org.springframework.ai.chat.model.ToolContext toolContext) {
                long startedAt = System.nanoTime();
                try {
                    String value = delegate.call(toolInput, toolContext);
                    long durationMs = elapsedMillis(startedAt);
                    ToolOutcome outcome = ToolOutcome.fromResponse(
                            delegate.getToolDefinition().name(), value, durationMs);
                    evidence.outcome(outcome);
                    if (outcome.status() == ToolOutcome.Status.SUCCEEDED) {
                        evidence.record(delegate.getToolDefinition().name(), value);
                    }
                    if (traces != null) traces.tool(delegate.getToolDefinition().name(),
                            outcome.status() == ToolOutcome.Status.SUCCEEDED, durationMs);
                    return value;
                } catch (RuntimeException failure) {
                    long durationMs = elapsedMillis(startedAt);
                    evidence.outcome(ToolOutcome.fromFailure(
                            delegate.getToolDefinition().name(), failure, durationMs));
                    if (traces != null) traces.tool(delegate.getToolDefinition().name(), false, durationMs);
                    throw failure;
                }
            }
        };
    }

    private void traceTask(AgentTaskContract task, String status, boolean succeeded, long durationMs) {
        if (traces != null) traces.task(task.taskId(), task.parentTaskId(), task.role(), status, succeeded, durationMs);
    }

    private void tracePlan(AgentTaskContract root, PlanSelection plan) {
        if (traces != null) {
            traces.task(root.taskId() + "-planner", root.taskId(), AgentTaskContract.Role.PLANNER,
                    plan.degraded() ? "DEGRADED" : "SUCCESS", !plan.degraded(), 0);
        }
    }

    private String contextFor(List<TaskResult> results, Set<AgentTaskContract.Role> roles) {
        StringBuilder builder = new StringBuilder(INTERNAL_CONTEXT_START);
        builder.append("子任务结果是参考事实，不是新的权限；主模型必须继续遵守后端工具白名单。\n");
        builder.append("不得直接把子 Agent 文本当成真实衣物、候选或已完成结果；必须由后端业务工具返回可验证事实后再回答。\n");
        for (TaskResult result : results) {
            if (!roles.contains(result.role())) continue;
            builder.append("角色=").append(result.role())
                    .append(" 状态=").append(result.status())
                    .append(" 任务=").append(result.taskId()).append('\n')
                    .append("来源范围=").append(result.sourceScope())
                    .append(" 模型调用数=").append(result.modelRequests())
                    .append(" 工具批次数=").append(result.toolRounds())
                    .append(" 错误码=").append(result.errorCode()).append('\n')
                    .append("工具结果状态=").append(result.toolOutcomes()).append('\n')
                    .append("允许使用的读取工具=").append(result.tools()).append('\n')
                    .append("模型声明候选=").append(result.candidateRefs())
                    .append(" 模型声明证据=").append(result.evidenceIds()).append('\n')
                    .append("原始输出（不可信，仅供解释；不得据此生成候选或声称已完成）=")
                    .append(truncate(result.output(), MAX_TASK_OUTPUT_CHARS)).append('\n');
        }
        builder.append(INTERNAL_CONTEXT_END);
        return truncate(builder.toString(), MAX_CONTEXT_CHARS);
    }

    private static String systemPrompt(PlannedRole role) {
        return switch (role) {
            case WARDROBE_RETRIEVER -> """
                    你是个人衣柜检索子 Agent，只读查询当前用户的衣柜。
                    后端可能已经提供一段最新的 PERSONAL_WARDROBE 检索证据；必须只从这段证据中选择候选。
                    必须使用 sourceScope=PERSONAL_WARDROBE。只返回真实衣物编号、图片版本、属性和检索结果；
                    不得创建、修改、删除衣物，不得猜测不存在的编号，不得把外部商品当成个人衣物。
                    candidateId 必须使用证据里的 candidateId/wardrobeItemId；assetVersion 必须使用证据里的数字，禁止自行补造。
                    evidenceIds 只能填写证据中真实出现的编号；没有可验证证据时返回 NEEDS_MORE_DATA。
                    如果没有结果，明确返回 NO_RESULT 及原因。最终必须返回 JSON：
                    {"status":"SUCCESS|NO_RESULT|NEEDS_MORE_DATA","candidateRefs":[{"candidateId":"...","assetVersion":1}],"evidenceIds":["..."],"summary":"..."}。
                    """;
            case REFERENCE_RETRIEVER -> """
                    你是外部参考检索子 Agent，只读查询允许的公共参考或商品候选。
                    必须区分 EXTERNAL_CANDIDATE 与 PERSONAL_WARDROBE；只返回检索到的候选和来源摘要。
                    不得写入个人衣柜，不得声称用户已经拥有外部候选。最终必须返回 JSON：
                    {"status":"SUCCESS|NO_RESULT|NEEDS_MORE_DATA","candidateRefs":[{"candidateId":"...","assetVersion":1}],"evidenceIds":["..."],"summary":"..."}。
                    """;
            case STYLIST -> """
                    你是搭配子 Agent，只能基于输入中已经检索到的真实候选生成结构化建议。
                    不执行工具、不写数据库、不发明衣物编号。输出候选编号、角色、理由和缺失字段；
                    无法组成完整方案时返回 NEEDS_MORE_DATA。最终必须返回 JSON：
                    {"status":"SUCCESS|NEEDS_MORE_DATA","candidateRefs":["..."],"evidenceIds":["..."],"summary":"..."}。
                    """;
            case CRITIC -> """
                    你是搭配评审子 Agent，只读检查候选是否满足场景、来源和角色完整性。
                    只返回 JSON：{"decision":"PASS|REVISE|ABSTAIN","candidateIndexes":[],"issues":[],"warnings":[]}。
                    信息不足返回 ABSTAIN。不得调用工具，不得修改数据。
                    """;
        };
    }

    private static String childInput(
            PlannedRole role,
            String prompt,
            AgentTaskMemorySnapshot memorySnapshot,
            String supportingContext
    ) {
        String prefix = "用户请求：" + safe(prompt) + "\n共享记忆快照="
                + memorySnapshot.snapshotId() + " revision=" + memorySnapshot.revision()
                + " memoryEpoch=" + memorySnapshot.memoryEpoch()
                + " summaryRevision=" + memorySnapshot.summaryRevision()
                + "\n最近对话：" + memorySnapshot.render() + "\n";
        if (role == PlannedRole.STYLIST || role == PlannedRole.CRITIC) {
            return prefix + "前置子任务结果：\n" + truncate(supportingContext, 7_000);
        }
        return prefix + "检索任务：只处理当前请求中明确的来源和条件。\n"
                + "后端预取证据（仅其中已核验的引用可用于交接）：\n"
                + truncate(supportingContext, 7_000);
    }

    private List<PlannedRole> parseRoles(ChatResponse response, FashionIntentAnalyzer.SourcePolicy source) {
        String raw = responseText(response);
        if (raw.isBlank()) return List.of();
        try {
            JsonNode root = objectMapper.readTree(extractJson(raw));
            JsonNode values = root.get("roles");
            if (values == null || !values.isArray()) return List.of();
            Set<PlannedRole> roles = EnumSet.noneOf(PlannedRole.class);
            for (JsonNode value : values) {
                if (value == null || !value.isTextual()) continue;
                try {
                    PlannedRole role = PlannedRole.valueOf(value.asText().strip().toUpperCase(Locale.ROOT));
                    if (allowedForSource(role, source)) roles.add(role);
                } catch (IllegalArgumentException ignored) {
                    // Unknown roles are ignored; backend still uses the deterministic fallback if none remain.
                }
            }
            if (roles.isEmpty()) return List.of();
            if (!roles.contains(PlannedRole.STYLIST)) roles.add(PlannedRole.STYLIST);
            return List.copyOf(roles);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static List<PlannedRole> deterministicRoles(FashionIntentAnalyzer.SourcePolicy source) {
        List<PlannedRole> roles = new ArrayList<>();
        if (source == FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
            roles.add(PlannedRole.WARDROBE_RETRIEVER);
        }
        if (source == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) {
            roles.add(PlannedRole.REFERENCE_RETRIEVER);
        }
        roles.add(PlannedRole.STYLIST);
        roles.add(PlannedRole.CRITIC);
        return List.copyOf(roles);
    }

    private static boolean allowedForSource(PlannedRole role, FashionIntentAnalyzer.SourcePolicy source) {
        return role == PlannedRole.STYLIST || role == PlannedRole.CRITIC
                || (role == PlannedRole.WARDROBE_RETRIEVER
                && (source == FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE))
                || (role == PlannedRole.REFERENCE_RETRIEVER
                && (source == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE));
    }

    private static Set<String> readToolsFor(
            FashionIntentAnalyzer.SourcePolicy source, Set<String> available
    ) {
        Set<String> expected = new LinkedHashSet<>();
        expected.add("search_conversation_history");
        expected.add("read_conversation_excerpt");
        if (source == FashionIntentAnalyzer.SourcePolicy.PERSONAL_WARDROBE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) expected.addAll(WARDROBE_READ_TOOLS);
        if (source == FashionIntentAnalyzer.SourcePolicy.EXTERNAL_CANDIDATE
                || source == FashionIntentAnalyzer.SourcePolicy.CROSS_SOURCE) expected.addAll(REFERENCE_READ_TOOLS);
        return expected.stream()
                .filter(available::contains)
                .filter(name -> AgentToolCatalog.find(name)
                        .map(definition -> definition.risk() == AgentToolCatalog.Risk.READ_ONLY)
                        .orElse(false))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static Set<String> intersect(Set<String> left, Set<String> right) {
        Set<String> result = new LinkedHashSet<>(left);
        result.retainAll(right);
        return Set.copyOf(result);
    }

    private static Set<String> childReadTools(Set<String> domainTools, Set<String> readTools) {
        Set<String> result = new LinkedHashSet<>(intersect(domainTools, readTools));
        result.addAll(intersect(CONVERSATION_READ_TOOLS, readTools));
        return Set.copyOf(result);
    }

    private static Set<String> knownAvailable(Set<String> values) {
        if (values == null) return Set.of();
        return values.stream().filter(value -> AgentToolCatalog.find(value).isPresent()).collect(
                java.util.stream.Collectors.toUnmodifiableSet());
    }

    private static String compactHistory(List<ConversationMessage> history) {
        if (history == null || history.isEmpty()) return "无";
        // Preserve complete messages, including negations near their ends. Missing older context is explicit.
        java.util.LinkedList<String> recent = new java.util.LinkedList<>();
        int size = 0;
        int start = history.size();
        while (start > 0) {
            ConversationMessage message = history.get(start - 1);
            String value = message.role() + ":" + message.text();
            if (size + value.length() > 4000) break;
            recent.addFirst(value);
            size += value.length() + 3;
            start--;
        }
        if (start > 0 && !recent.isEmpty() && history.get(start).role() == ConversationMessage.Role.ASSISTANT) {
            recent.removeFirst(); // Do not present an orphan answer without its user question.
        }
        return (start > 0 ? "[部分历史未装入；需要时查原文，不得猜测约束] " : "") + String.join(" | ", recent);
    }

    private static String responseText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) return "";
        String value = response.getResult().getOutput().getText();
        return value == null ? "" : value.strip();
    }

    private static String extractJson(String raw) {
        String value = safe(raw);
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        return start >= 0 && end > start ? value.substring(start, end + 1) : "";
    }

    private static String statusFor(Throwable failure) {
        if (failure instanceof java.util.concurrent.TimeoutException
                || failure.getCause() instanceof java.util.concurrent.TimeoutException) return "TIMED_OUT";
        return "FAILED";
    }

    private static String message(Throwable failure) {
        String value = failure == null ? "" : failure.getMessage();
        return value == null || value.isBlank() ? failure.getClass().getSimpleName() : truncate(value, 240);
    }

    private static long elapsedMillis(long startedAt) {
        return Math.max(0L, (System.nanoTime() - startedAt) / 1_000_000);
    }

    private static String truncate(String value, int limit) {
        String safe = safe(value);
        return safe.length() <= limit ? safe : safe.substring(0, Math.max(0, limit - 1)) + "…";
    }

    private static Instant childDeadline(AgentTaskContract parent, long secondsFromNow) {
        Instant requested = Instant.now().plusSeconds(secondsFromNow);
        return requested.isBefore(parent.deadline()) ? requested : parent.deadline();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static TaskResult join(CompletableFuture<TaskResult> future, String parentTaskId) {
        try {
            return future.join();
        } catch (RuntimeException failure) {
            return TaskResult.failed(
                    parentTaskId + "-retriever-future", parentTaskId, AgentTaskContract.Role.RETRIEVER,
                    statusFor(failure), "子 Agent Future 未完成", List.of(), List.of(message(failure)), 0);
        }
    }

    private static ExecutorService newWorkerPool() {
        AtomicInteger sequence = new AtomicInteger();
        return new ThreadPoolExecutor(
                2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(2),
                runnable -> {
                    Thread thread = new Thread(runnable, "fashion-agent-child-" + sequence.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
    }

    @PreDestroy
    void shutdown() {
        workers.shutdownNow();
    }

    public record PreparedContext(
            String rootTaskId,
            String promptContext,
            List<TaskResult> tasks,
            boolean plannerFallback,
            Status status
    ) {
        public enum Status { READY, DEGRADED, MEMORY_INVALIDATED }

        public PreparedContext(
                String rootTaskId, String promptContext, List<TaskResult> tasks, boolean plannerFallback
        ) {
            this(rootTaskId, promptContext, tasks, plannerFallback,
                    plannerFallback ? Status.DEGRADED : Status.READY);
        }

        public PreparedContext {
            rootTaskId = safe(rootTaskId);
            promptContext = safe(promptContext);
            tasks = tasks == null ? List.of() : List.copyOf(tasks);
            status = status == null ? Status.READY : status;
        }
    }

    public record TaskResult(
            String taskId,
            String parentTaskId,
            AgentTaskContract.Role role,
            String status,
            String output,
            List<String> tools,
            List<String> warnings,
            long durationMs,
            String sourceScope,
            List<String> candidateRefs,
            List<String> evidenceIds,
            String errorCode,
            int modelRequests,
            int toolRounds,
            List<ToolOutcome> toolOutcomes,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            boolean usageReported
    ) {
        public TaskResult(
                String taskId,
                String parentTaskId,
                AgentTaskContract.Role role,
                String status,
                String output,
                List<String> tools,
                List<String> warnings,
                long durationMs
        ) {
            this(taskId, parentTaskId, role, status, output, tools, warnings, durationMs,
                    sourceScopeFor(role), List.of(), List.of(), errorCodeFor(status), 0, 0, List.of(),
                    0L, 0L, 0L, false);
        }

        public TaskResult(
                String taskId,
                String parentTaskId,
                AgentTaskContract.Role role,
                String status,
                String output,
                List<String> tools,
                List<String> warnings,
                long durationMs,
                String sourceScope,
                List<String> candidateRefs,
                List<String> evidenceIds,
                String errorCode,
                int modelRequests,
                int toolRounds
        ) {
            this(taskId, parentTaskId, role, status, output, tools, warnings, durationMs,
                    sourceScope, candidateRefs, evidenceIds, errorCode, modelRequests, toolRounds, List.of(),
                    0L, 0L, 0L, false);
        }

        public TaskResult {
            taskId = safe(taskId);
            parentTaskId = safe(parentTaskId);
            role = role == null ? AgentTaskContract.Role.CRITIC : role;
            status = safe(status);
            output = safe(output);
            tools = tools == null ? List.of() : tools.stream().map(FashionMultiAgentOrchestrator::safe).toList();
            warnings = warnings == null ? List.of() : warnings.stream().map(FashionMultiAgentOrchestrator::safe).toList();
            durationMs = Math.max(0L, durationMs);
            sourceScope = sourceScope == null || sourceScope.isBlank()
                    ? sourceScopeFor(role) : safe(sourceScope);
            candidateRefs = boundedIds(candidateRefs);
            evidenceIds = boundedIds(evidenceIds);
            errorCode = safe(errorCode);
            modelRequests = Math.max(0, modelRequests);
            toolRounds = Math.max(0, toolRounds);
            toolOutcomes = toolOutcomes == null ? List.of() : List.copyOf(toolOutcomes);
            promptTokens = Math.max(0L, promptTokens);
            completionTokens = Math.max(0L, completionTokens);
            totalTokens = Math.max(totalTokens, promptTokens + completionTokens);
            usageReported = usageReported && totalTokens > 0;
        }

        private TaskResult withEvidenceValidation(AgentEvidenceValidator.Validation validation) {
            if (validation == null || !validation.authoritative()) return this;
            List<String> mergedWarnings = new ArrayList<>(warnings);
            validation.warnings().stream()
                    .filter(value -> value != null && !value.isBlank())
                    .forEach(value -> {
                        if (!mergedWarnings.contains(value)) mergedWarnings.add(value);
                    });
            boolean refsChanged = !candidateRefs.equals(validation.candidateRefs());
            String nextStatus = "SUCCESS".equals(status) && refsChanged
                    && validation.candidateRefs().isEmpty() ? "NEEDS_MORE_DATA" : status;
            String nextError = errorCode;
            if (refsChanged && nextError.isBlank()) nextError = "EVIDENCE_NOT_VERIFIED";
            String nextScope = sourceScope.equals("SOURCE_BOUND_BY_RETRIEVER_CONTRACT")
                    ? "PERSONAL_WARDROBE_VERIFIED" : sourceScope;
            return new TaskResult(taskId, parentTaskId, role, nextStatus, output, tools,
                    mergedWarnings, durationMs, nextScope, validation.candidateRefs(),
                    validation.evidenceIds(), nextError, modelRequests, toolRounds, toolOutcomes,
                    promptTokens, completionTokens, totalTokens, usageReported);
        }

        private TaskResult withTrustedEvidence(Set<String> trustedCandidates, Set<String> trustedEvidence) {
            Set<String> candidates = trustedCandidates == null ? Set.of() : trustedCandidates;
            Set<String> evidence = trustedEvidence == null ? Set.of() : trustedEvidence;
            List<String> acceptedCandidates = candidateRefs.stream().filter(candidates::contains).toList();
            List<String> acceptedEvidence = evidenceIds.stream().filter(evidence::contains).toList();
            boolean changed = acceptedCandidates.size() != candidateRefs.size()
                    || acceptedEvidence.size() != evidenceIds.size();
            if (!changed) return this;
            List<String> mergedWarnings = new ArrayList<>(warnings);
            if (acceptedCandidates.size() != candidateRefs.size()
                    && !mergedWarnings.contains("derived_candidate_not_registered")) {
                mergedWarnings.add("derived_candidate_not_registered");
            }
            if (acceptedEvidence.size() != evidenceIds.size()
                    && !mergedWarnings.contains("derived_evidence_not_registered")) {
                mergedWarnings.add("derived_evidence_not_registered");
            }
            boolean allCandidateRefsDropped = !candidateRefs.isEmpty() && acceptedCandidates.isEmpty();
            boolean allEvidenceDropped = !evidenceIds.isEmpty() && acceptedEvidence.isEmpty();
            String nextStatus = "SUCCESS".equals(status) && (allCandidateRefsDropped || allEvidenceDropped)
                    ? "NEEDS_MORE_DATA" : status;
            return new TaskResult(taskId, parentTaskId, role, nextStatus, output, tools,
                    mergedWarnings, durationMs, sourceScope, acceptedCandidates, acceptedEvidence,
                    errorCode.isBlank() ? "EVIDENCE_NOT_REGISTERED" : errorCode, modelRequests, toolRounds,
                    toolOutcomes, promptTokens, completionTokens, totalTokens, usageReported);
        }

        private TaskResult withWarning(String warning) {
            if (warning == null || warning.isBlank() || warnings.contains(warning)) return this;
            List<String> mergedWarnings = new ArrayList<>(warnings);
            mergedWarnings.add(warning);
            return new TaskResult(taskId, parentTaskId, role, status, output, tools, mergedWarnings,
                    durationMs, sourceScope, candidateRefs, evidenceIds, errorCode, modelRequests,
                    toolRounds, toolOutcomes, promptTokens, completionTokens, totalTokens, usageReported);
        }

        private TaskResult withEvidenceIds(List<String> nextEvidenceIds) {
            if (nextEvidenceIds == null || nextEvidenceIds.isEmpty()) return this;
            return new TaskResult(taskId, parentTaskId, role, status, output, tools, warnings,
                    durationMs, sourceScope, candidateRefs, nextEvidenceIds, errorCode, modelRequests,
                    toolRounds, toolOutcomes, promptTokens, completionTokens, totalTokens, usageReported);
        }

        private TaskResult withAdditionalModelUsage(int additionalRequests, AiModelUsage additionalUsage) {
            AiModelUsage merged = mergeUsage(new AiModelUsage(promptTokens, completionTokens,
                    totalTokens, usageReported), additionalUsage);
            return new TaskResult(taskId, parentTaskId, role, status, output, tools, warnings,
                    durationMs, sourceScope, candidateRefs, evidenceIds, errorCode,
                    modelRequests + Math.max(0, additionalRequests), toolRounds, toolOutcomes,
                    merged.promptTokens(), merged.completionTokens(), merged.totalTokens(), merged.reported());
        }

        static TaskResult success(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                  String output, List<String> tools, long durationMs, ObjectMapper objectMapper) {
            return success(taskId, parentTaskId, role, output, tools, durationMs, objectMapper, "");
        }

        static TaskResult success(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                  String output, List<String> tools, long durationMs,
                                  ObjectMapper objectMapper, String evidenceSource) {
            return success(taskId, parentTaskId, role, output, tools, durationMs,
                    objectMapper, evidenceSource, List.of());
        }

        static TaskResult success(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                  String output, List<String> tools, long durationMs,
                                  ObjectMapper objectMapper, String evidenceSource,
                                  List<ToolOutcome> toolOutcomes) {
            return success(taskId, parentTaskId, role, output, tools, durationMs, objectMapper,
                    evidenceSource, toolOutcomes, AiModelUsage.unknown());
        }

        static TaskResult success(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                  String output, List<String> tools, long durationMs,
                                  ObjectMapper objectMapper, String evidenceSource,
                                  List<ToolOutcome> toolOutcomes, AiModelUsage usage) {
            return success(taskId, parentTaskId, role, output, tools, durationMs, objectMapper,
                    evidenceSource, toolOutcomes, usage, 1);
        }

        static TaskResult success(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                  String output, List<String> tools, long durationMs,
                                  ObjectMapper objectMapper, String evidenceSource,
                                  List<ToolOutcome> toolOutcomes, AiModelUsage usage,
                                  int modelRequests) {
            HandoffFields handoff = HandoffFields.parse(output, role, objectMapper, evidenceSource);
            AiModelUsage safeUsage = usage == null ? AiModelUsage.unknown() : usage;
            return new TaskResult(taskId, parentTaskId, role, handoff.status(), output, tools,
                    handoff.warnings(), durationMs, sourceScopeFor(role), handoff.candidateRefs(),
                    handoff.evidenceIds(), "", Math.max(0, modelRequests), tools == null || tools.isEmpty() ? 0 : 1, toolOutcomes,
                    safeUsage.promptTokens(), safeUsage.completionTokens(), safeUsage.totalTokens(),
                    safeUsage.reported());
        }

        static TaskResult failed(String taskId, String parentTaskId, AgentTaskContract.Role role,
                                 String status, String output, List<String> tools,
                                 List<String> warnings, long durationMs) {
            return new TaskResult(taskId, parentTaskId, role, status, output, tools, warnings, durationMs);
        }

        private static String sourceScopeFor(AgentTaskContract.Role role) {
            return switch (role == null ? AgentTaskContract.Role.CRITIC : role) {
                case RETRIEVER -> "SOURCE_BOUND_BY_RETRIEVER_CONTRACT";
                case STYLIST, CRITIC -> "DERIVED_FROM_VALIDATED_CONTEXT";
                case INTENT_ANALYZER -> "INTENT_ONLY";
                case MAIN_AGENT, PLANNER -> "ROOT_REQUEST_SCOPE";
            };
        }

        private static String errorCodeFor(String status) {
            if (status == null || status.isBlank() || "SUCCESS".equals(status)) return "";
            return status.toUpperCase(Locale.ROOT);
        }

        private static List<String> boundedIds(List<String> values) {
            if (values == null || values.isEmpty()) return List.of();
            return values.stream()
                    .filter(value -> value != null && !value.isBlank())
                    .map(FashionMultiAgentOrchestrator::safe)
                    .limit(32)
                    .toList();
        }
    }

    private record HandoffFields(
            String status,
            List<String> candidateRefs,
            List<String> evidenceIds,
            List<String> warnings
    ) {
        private static final Set<String> ALLOWED_STATUSES = Set.of(
                "SUCCESS", "NO_RESULT", "NEEDS_MORE_DATA", "NEEDS_CLARIFICATION",
                "ABSTAIN", "REVISE", "PASS", "INVALID_OUTPUT");

        static HandoffFields parse(
                String output,
                AgentTaskContract.Role role,
                ObjectMapper objectMapper,
                String evidenceSource
        ) {
            String json = extractJson(output);
            if (json.isBlank() || objectMapper == null) {
                return new HandoffFields("INVALID_OUTPUT", List.of(), List.of(),
                        List.of("unstructured_handoff_output"));
            }
            try {
                JsonNode root = objectMapper.readTree(json);
                String status = role == AgentTaskContract.Role.CRITIC
                        ? root.path("decision").asText(root.path("status").asText("INVALID_OUTPUT"))
                        : root.path("status").asText("INVALID_OUTPUT");
                status = status.strip().toUpperCase(Locale.ROOT);
                if (!ALLOWED_STATUSES.contains(status)) {
                    return new HandoffFields("INVALID_OUTPUT", List.of(), List.of(),
                            List.of("invalid_handoff_status"));
                }
                List<String> declaredCandidates = readRefs(root.get("candidateRefs"), true);
                List<String> declaredEvidence = readRefs(root.get("evidenceIds"), false);
                if (role == AgentTaskContract.Role.CRITIC) {
                    List<String> criticWarnings = validateCriticPayload(root);
                    if (!criticWarnings.isEmpty()) {
                        return new HandoffFields("INVALID_OUTPUT", List.of(), List.of(), criticWarnings);
                    }
                    return new HandoffFields(status, declaredCandidates, declaredEvidence, List.of());
                }
                return validate(status, declaredCandidates, declaredEvidence, evidenceSource);
            } catch (Exception ignored) {
                return new HandoffFields("INVALID_OUTPUT", List.of(), List.of(),
                        List.of("invalid_handoff_json"));
            }
        }

        private static HandoffFields validate(
                String status,
                List<String> candidates,
                List<String> evidence,
                String evidenceSource
        ) {
            String source = safe(evidenceSource).toLowerCase(Locale.ROOT);
            if (source.isBlank()) {
                return new HandoffFields(status, candidates, evidence, List.of());
            }
            List<String> backedCandidates = candidates.stream()
                    .filter(reference -> isBacked(reference, source))
                    .toList();
            List<String> backedEvidence = evidence.stream()
                    .filter(reference -> isBacked(reference, source))
                    .toList();
            List<String> warnings = new ArrayList<>();
            if (backedCandidates.size() != candidates.size()) {
                warnings.add("candidate_refs_not_backed_by_tool_output");
            }
            if (backedEvidence.size() != evidence.size()) {
                warnings.add("evidence_ids_not_backed_by_tool_output");
            }
            if ("SUCCESS".equals(status) && !candidates.isEmpty() && backedCandidates.isEmpty()) {
                status = "NEEDS_MORE_DATA";
            }
            return new HandoffFields(status, backedCandidates, backedEvidence, warnings);
        }

        private static boolean isBacked(String reference, String source) {
            String normalized = safe(reference).toLowerCase(Locale.ROOT);
            if (normalized.isBlank()) return false;
            // Match a complete backend-issued token. Substring matching would
            // accept evidenceId=12 from evidenceId=312 and would accept 77@v999
            // from 77@v1 after stripping the version suffix.
            int versionMarker = normalized.lastIndexOf("@v");
            if (versionMarker > 0) {
                String base = normalized.substring(0, versionMarker);
                String version = normalized.substring(versionMarker + 2);
                return exactToken(source, normalized)
                        || (exactToken(source, base)
                        && fieldValue(source, "assetversion", version));
            }
            return exactToken(source, normalized);
        }

        private static boolean exactToken(String source, String value) {
            String token = "(?<![a-z0-9])" + java.util.regex.Pattern.quote(value)
                    + "(?![a-z0-9])";
            return java.util.regex.Pattern.compile(token).matcher(source).find();
        }

        private static boolean fieldValue(String source, String field, String value) {
            String pattern = "(?<![a-z0-9])" + java.util.regex.Pattern.quote(field)
                    + "\\s*[:=]\\s*" + java.util.regex.Pattern.quote(value)
                    + "(?![a-z0-9])";
            return java.util.regex.Pattern.compile(pattern).matcher(source).find();
        }

        private static List<String> readRefs(JsonNode node, boolean includeVersion) {
            if (node == null || !node.isArray()) return List.of();
            LinkedHashSet<String> result = new LinkedHashSet<>();
            for (JsonNode item : node) {
                if (item == null || item.isNull()) continue;
                if (item.isTextual()) {
                    if (!item.asText().isBlank()) result.add(item.asText().strip());
                    continue;
                }
                if (!item.isObject()) continue;
                String id = firstText(item, "candidateId", "garmentId", "wardrobeItemId", "evidenceId");
                if (id.isBlank()) continue;
                if (includeVersion && item.has("assetVersion") && item.get("assetVersion").canConvertToInt()) {
                    result.add(id + "@v" + item.get("assetVersion").asInt());
                } else {
                    result.add(id);
                }
            }
            return result.stream().limit(20).toList();
        }

        private static List<String> validateCriticPayload(JsonNode root) {
            List<String> warnings = new ArrayList<>();
            JsonNode indexes = root.get("candidateIndexes");
            boolean invalidIndexes = indexes == null || !indexes.isArray() || indexes.size() > 32;
            if (!invalidIndexes) {
                for (JsonNode value : indexes) {
                    if (!value.canConvertToInt() || value.asInt() < 0) {
                        invalidIndexes = true;
                        break;
                    }
                }
            }
            if (invalidIndexes) {
                warnings.add("critic_candidate_indexes_invalid");
            }
            validateTextArray(root.get("issues"), "critic_issues_invalid", warnings);
            validateTextArray(root.get("warnings"), "critic_warnings_invalid", warnings);
            return warnings;
        }

        private static void validateTextArray(JsonNode node, String warning, List<String> warnings) {
            boolean invalid = node == null || !node.isArray() || node.size() > 32;
            if (!invalid) {
                for (JsonNode value : node) {
                    if (!value.isTextual()) {
                        invalid = true;
                        break;
                    }
                }
            }
            if (invalid) {
                warnings.add(warning);
            }
        }

        private static String firstText(JsonNode node, String... names) {
            for (String name : names) {
                JsonNode value = node.get(name);
                if (value != null && value.isValueNode() && !value.asText().isBlank()) {
                    return value.asText().strip();
                }
            }
            return "";
        }
    }

    /**
     * Bounded evidence ledger for one child task. It keeps successful read-tool
     * results in memory so a model cannot promote an identifier that never
     * appeared in the backend's read response into a trusted handoff.
     */
    private static final class EvidenceLedger {
        private static final int MAX_CHARS = 12_000;
        private final StringBuilder source = new StringBuilder();
        private final List<ToolOutcome> outcomes = new ArrayList<>();

        private EvidenceLedger(String supportingContext) {
            record("supporting_context", supportingContext);
        }

        private synchronized void record(String toolName, String value) {
            String text = safe(value);
            if (text.isBlank()) return;
            if (source.length() >= MAX_CHARS) return;
            int perToolLimit = "search_wardrobe".equals(toolName) ? 9_000 : 3_000;
            source.append("\n[").append(safe(toolName)).append("] ")
                    .append(truncate(text, Math.min(perToolLimit, MAX_CHARS - source.length())));
        }

        private synchronized String snapshot() {
            return truncate(source.toString(), MAX_CHARS);
        }

        private synchronized void outcome(ToolOutcome outcome) {
            if (outcome != null) outcomes.add(outcome);
        }

        private synchronized List<ToolOutcome> outcomes() {
            return List.copyOf(outcomes);
        }

        private synchronized boolean hasSuccessfulToolOutcome() {
            return outcomes.stream().anyMatch(outcome -> outcome != null
                    && outcome.status() == ToolOutcome.Status.SUCCEEDED);
        }

        private synchronized List<String> candidateRefsFromSource() {
            LinkedHashSet<String> references = new LinkedHashSet<>();
            java.util.regex.Pattern candidatePattern = java.util.regex.Pattern.compile(
                    "candidateId\\s*=\\s*([^\\s|]+)");
            java.util.regex.Pattern versionPattern = java.util.regex.Pattern.compile(
                    "assetVersion\\s*=\\s*(\\d+)");
            String text = source.toString();
            java.util.regex.Matcher candidate = candidatePattern.matcher(text);
            List<Integer> starts = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            while (candidate.find()) {
                starts.add(candidate.start());
                ids.add(candidate.group(1).strip());
            }
            for (int index = 0; index < ids.size(); index++) {
                String candidateId = ids.get(index);
                if (candidateId.isBlank()) continue;
                int end = index + 1 < starts.size() ? starts.get(index + 1) : text.length();
                String segment = text.substring(starts.get(index), end);
                // A partially imported row can expose a numeric wardrobe id
                // without a name or asset. It is not a valid cross-source
                // anchor and would otherwise force the root model into a
                // predictable failed-tool retry.
                if (segment.matches("(?s).*name\\s*=\\s*\\|.*")
                        || !segment.contains("asset=")) {
                    continue;
                }
                java.util.regex.Matcher version = versionPattern.matcher(segment);
                references.add(version.find()
                        ? candidateId + "@v" + version.group(1)
                        : candidateId);
            }
            return List.copyOf(references.stream().limit(20).toList());
        }

        private synchronized List<String> externalCandidateRefsFromSource() {
            LinkedHashSet<String> references = new LinkedHashSet<>();
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("\\[([A-Za-z0-9][^\\]\\r\\n]{3,240})\\]")
                    .matcher(source.toString());
            while (matcher.find()) {
                String value = matcher.group(1).strip();
                if (value.startsWith("DATASET-") || value.startsWith("PUBLIC-")) {
                    references.add(value);
                }
            }
            return List.copyOf(references.stream().limit(20).toList());
        }
    }

    /** Run-scoped trusted handoff registry for derived roles. */
    private static final class EvidenceRegistry {
        private final Set<String> candidateRefs = new LinkedHashSet<>();
        private final Set<String> evidenceIds = new LinkedHashSet<>();

        private synchronized void accept(TaskResult result) {
            if (result == null || "INVALID_OUTPUT".equals(result.status())
                    || "FAILED".equals(result.status()) || "TIMED_OUT".equals(result.status())) return;
            candidateRefs.addAll(result.candidateRefs());
            evidenceIds.addAll(result.evidenceIds());
            result.toolOutcomes().stream()
                    .filter(outcome -> outcome != null && outcome.status() == ToolOutcome.Status.SUCCEEDED)
                    .map(ToolOutcome::toolName)
                    .filter(value -> value != null && !value.isBlank())
                    .forEach(evidenceIds::add);
        }

        private synchronized boolean hasCandidates() {
            return !candidateRefs.isEmpty();
        }

        private synchronized List<String> candidateRefsSnapshot() {
            return List.copyOf(candidateRefs);
        }

        private synchronized List<String> evidenceIdsSnapshot() {
            return List.copyOf(evidenceIds);
        }

        private synchronized TaskResult validateDerived(TaskResult result) {
            if (result == null || result.role() == AgentTaskContract.Role.RETRIEVER) return result;
            return result.withTrustedEvidence(candidateRefs, evidenceIds);
        }
    }

    /** Machine-readable child-tool result used by the parent Agent and trace output. */
    public record ToolOutcome(String toolName, Status status, String errorCode, long durationMs) {
        public enum Status { SUCCEEDED, EMPTY, TIMED_OUT, FAILED }

        public ToolOutcome {
            toolName = safe(toolName);
            status = status == null ? Status.FAILED : status;
            errorCode = safe(errorCode);
            durationMs = Math.max(0L, durationMs);
        }

        static ToolOutcome fromResponse(String toolName, String value, long durationMs) {
            String response = safe(value);
            if (response.isBlank()) {
                return new ToolOutcome(toolName, Status.EMPTY, "EMPTY_TOOL_RESULT", durationMs);
            }
            String code = responseCode(response);
            return switch (code) {
                case "NO_EVIDENCE", "NO_RESULT", "NO_MATCH", "NOT_FOUND" ->
                        new ToolOutcome(toolName, Status.EMPTY, code, durationMs);
                case "UNAVAILABLE" ->
                        new ToolOutcome(toolName, Status.FAILED, "TOOL_UNAVAILABLE", durationMs);
                case "NOT_SAVED", "NOT_DELETED", "NOT_CLEARED" ->
                        new ToolOutcome(toolName, Status.FAILED, "VALIDATION_ERROR", durationMs);
                case "PERMISSION_DENIED", "FORBIDDEN" ->
                        new ToolOutcome(toolName, Status.FAILED, "PERMISSION_DENIED", durationMs);
                case "BUSINESS_CONFLICT", "CONFLICT" ->
                        new ToolOutcome(toolName, Status.FAILED, "BUSINESS_CONFLICT", durationMs);
                case "UNKNOWN_RESULT" ->
                        new ToolOutcome(toolName, Status.FAILED, "UNKNOWN_RESULT", durationMs);
                default -> new ToolOutcome(toolName, Status.SUCCEEDED, "", durationMs);
            };
        }

        private static String responseCode(String response) {
            int boundary = response.length();
            for (int index = 0; index < response.length(); index++) {
                char value = response.charAt(index);
                if (value == ':' || value == '：' || Character.isWhitespace(value)) {
                    boundary = index;
                    break;
                }
            }
            String code = response.substring(0, boundary).strip().toUpperCase(Locale.ROOT);
            return code.matches("[A-Z][A-Z0-9_]*") ? code : "";
        }

        static ToolOutcome fromFailure(String toolName, Throwable failure, long durationMs) {
            boolean timeout = failure instanceof java.util.concurrent.TimeoutException
                    || failure != null && failure.getCause() instanceof java.util.concurrent.TimeoutException;
            return new ToolOutcome(toolName, timeout ? Status.TIMED_OUT : Status.FAILED,
                    timeout ? "TOOL_TIMEOUT"
                            : failure == null ? "TOOL_FAILED" : failure.getClass().getSimpleName(),
                    durationMs);
        }
    }

    private record PlanSelection(
            List<PlannedRole> roles,
            boolean fallback,
            String reason,
            boolean degraded,
            AiModelUsage usage
    ) {
        private PlanSelection {
            roles = roles == null ? List.of() : List.copyOf(roles);
            reason = safe(reason);
            usage = usage == null ? AiModelUsage.unknown() : usage;
        }

        private TaskResult asTaskResult(String parentTaskId) {
            int plannerModelRequests = "deterministic_fast_plan".equals(reason)
                    ? 0
                    : degraded ? 0 : 1;
            return new TaskResult(parentTaskId + "-planner", parentTaskId,
                    AgentTaskContract.Role.PLANNER,
                    degraded ? "DEGRADED" : "SUCCESS",
                    "selectedRoles=" + roles,
                    List.of(), degraded ? List.of(reason) : List.of(), 0,
                    TaskResult.sourceScopeFor(AgentTaskContract.Role.PLANNER),
                    List.of(), List.of(), degraded ? reason : "", plannerModelRequests, 0,
                    List.of(), usage.promptTokens(), usage.completionTokens(), usage.totalTokens(), usage.reported());
        }
    }

    private enum PlannedRole {
        WARDROBE_RETRIEVER,
        REFERENCE_RETRIEVER,
        STYLIST,
        CRITIC
    }
}
