package com.example.ykdsummer.ai.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.example.ykdsummer.ai.config.AiProperties;
import com.example.ykdsummer.ai.model.AiFile;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.memory.ConversationContextService;
import com.example.ykdsummer.ai.orchestration.AgentExecutionModeContext;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudget;
import com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder;
import com.example.ykdsummer.ai.orchestration.CurrentVisualTurn;
import com.example.ykdsummer.ai.orchestration.AgentMemoryVersionContext;
import com.example.ykdsummer.fashion.application.FashionAgentWorkflowContextProvider;
import com.example.ykdsummer.fashion.application.FashionImageGenerationGate;
import com.example.ykdsummer.fashion.application.FashionResponseEvidenceGuard;
import com.example.ykdsummer.fashion.application.FashionRecommendationActionStore;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest;
import com.example.ykdsummer.fashion.application.WardrobeConfirmationReferenceStore;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore;
import com.example.ykdsummer.persistence.ConversationHistoryStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 管理隔离的用户对话、持久上下文与经核验的模型回复。
 *
 * <p>本类不直接发送 HTTP，也不知道微信如何长轮询。它接收
 * {@link com.example.ykdsummer.bot.service.ILinkReplyService} 整理好的用户 ID、文字和图片，
 * 找到该用户自己的历史记录，然后调用 {@link LlmGateway}。</p>
 *
 * <p>Caffeine 缓存最近对话；启用持久化时从历史仓库与上下文服务恢复。网页还通过
 * channel context provider 补充当前 Journey 的选款和异步图片回执。</p>
 */
@Service
public class AiChatService {

    public static final String DISABLED_REPLY = "AI 功能暂未启用";
    public static final String AUTH_ERROR_REPLY = "AI 服务认证失败，请联系管理员";
    public static final String UNAVAILABLE_REPLY = "AI 暂时没有响应，请稍后重试";
    public static final String EMPTY_REPLY = "暂时没有生成有效回答";
    public static final String AGENT_ROUND_LIMIT_REPLY = "这个任务连续调用工具次数较多，已停止继续执行。你可以把需求拆得更具体一些再试。";
    public static final String MEMORY_INVALIDATED_REPLY = "本轮对话记忆刚刚发生变化，旧的推荐结果已丢弃。请重新发送当前穿搭需求。";

    private static final Logger log = LoggerFactory.getLogger(AiChatService.class);

    private final AiProperties properties;
    private final LlmGateway gateway;
    private final AiTraceLogger trace;
    private final AiUsageMeter usageMeter;
    private final TokenBudgetPolicy budgetPolicy;
    private volatile ConversationHistoryStore conversationHistory = ConversationHistoryStore.disabled();
    private volatile ConversationContextService conversationContext;
    private volatile FashionAgentWorkflowContextProvider fashionWorkflowContext;
    private volatile List<AgentConversationContextProvider> channelContexts = List.of();
    private volatile FashionGuideReplyComposer guideComposer;
    private volatile FashionSearchContextStore fashionSearchContexts;
    private volatile FashionImageGenerationGate fashionImageGenerationGate;
    private volatile FashionResponseEvidenceGuard fashionResponseEvidenceGuard = new FashionResponseEvidenceGuard();
    @Value("${app.fashion.response-guard-v2.enabled:true}")
    private boolean fashionResponseGuardV2Enabled = true;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.example.ykdsummer.fashion.application.ColorPolicyStore recoveryColors;
    private volatile FashionRecommendationActionStore fashionRecommendationActions;
    private volatile com.example.ykdsummer.fashion.application.FashionExternalSelectionStore fashionExternalSelections;
    private volatile com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore fashionSelectedOutfits;
    private volatile com.example.ykdsummer.fashion.application.FashionGarmentAnchorStore fashionGarmentAnchors;
    private volatile WardrobeConfirmationReferenceStore wardrobeConfirmationReferences;
    private volatile FashionAgentRunRecovery fashionAgentRunRecovery;
    private volatile FashionWardrobePreviewSelectionStore wardrobePreviewSelections;
    /** key 是 iLink fromUserId，value 是该微信用户自己的最近对话。 */
    private final Cache<String, UserConversation> conversations;

    public AiChatService(AiProperties properties, LlmGateway gateway) {
        this(properties, gateway, AiTraceLogger.disabled(), AiUsageMeter.disabled(),
                new TokenBudgetPolicy(new com.example.ykdsummer.ai.config.AiUsageProperties()));
    }

    public AiChatService(AiProperties properties, LlmGateway gateway, AiTraceLogger trace) {
        this(properties, gateway, trace, AiUsageMeter.disabled(),
                new TokenBudgetPolicy(new com.example.ykdsummer.ai.config.AiUsageProperties()));
    }

    @Autowired
    public AiChatService(
            AiProperties properties,
            LlmGateway gateway,
            AiTraceLogger trace,
            AiUsageMeter usageMeter,
            TokenBudgetPolicy budgetPolicy
    ) {
        this.properties = properties;
        this.gateway = gateway;
        this.trace = trace;
        this.usageMeter = usageMeter;
        this.budgetPolicy = budgetPolicy;
        this.conversations = Caffeine.newBuilder()
                .maximumSize(properties.getMaxMemoryUsers())
                .expireAfterAccess(safeMemoryTimeout(properties.getMemoryIdleTimeout()))
                .build();
    }

    @Autowired(required = false)
    void setConversationHistory(ConversationHistoryStore conversationHistory) {
        this.conversationHistory = conversationHistory == null ? ConversationHistoryStore.disabled() : conversationHistory;
    }

    @Autowired(required = false)
    void setConversationContext(ConversationContextService conversationContext) {
        this.conversationContext = conversationContext;
    }

    @Autowired(required = false)
    void setWardrobeConfirmationReferences(WardrobeConfirmationReferenceStore references) {
        this.wardrobeConfirmationReferences = references;
    }

    @Autowired(required = false)
    void setFashionAgentRunRecovery(FashionAgentRunRecovery recovery) {
        this.fashionAgentRunRecovery = recovery;
    }

    @Autowired(required = false)
    void setFashionWorkflowContext(FashionAgentWorkflowContextProvider fashionWorkflowContext) {
        this.fashionWorkflowContext = fashionWorkflowContext;
    }

    @Autowired(required = false)
    void setChannelContexts(List<AgentConversationContextProvider> providers) {
        channelContexts = providers == null ? List.of() : List.copyOf(providers);
    }

    @Autowired(required = false)
    void setGuideComposer(FashionGuideReplyComposer composer) { guideComposer = composer; }

    @Autowired(required = false)
    void setFashionSearchContexts(FashionSearchContextStore fashionSearchContexts) {
        this.fashionSearchContexts = fashionSearchContexts;
    }

    @Autowired(required = false)
    void setFashionImageGenerationGate(FashionImageGenerationGate fashionImageGenerationGate) {
        this.fashionImageGenerationGate = fashionImageGenerationGate;
    }

    @Autowired(required = false)
    void setFashionResponseEvidenceGuard(FashionResponseEvidenceGuard guard) {
        this.fashionResponseEvidenceGuard = guard == null ? new FashionResponseEvidenceGuard() : guard;
    }

    @Autowired(required = false)
    void setFashionRecommendationActions(FashionRecommendationActionStore fashionRecommendationActions) {
        this.fashionRecommendationActions = fashionRecommendationActions;
    }

    @Autowired(required = false)
    void setFashionExternalSelections(
            com.example.ykdsummer.fashion.application.FashionExternalSelectionStore fashionExternalSelections) {
        this.fashionExternalSelections = fashionExternalSelections;
    }

    @Autowired(required = false)
    void setFashionSelectedOutfits(
            com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore fashionSelectedOutfits) {
        this.fashionSelectedOutfits = fashionSelectedOutfits;
    }

    @Autowired(required = false)
    void setFashionGarmentAnchors(
            com.example.ykdsummer.fashion.application.FashionGarmentAnchorStore fashionGarmentAnchors) {
        this.fashionGarmentAnchors = fashionGarmentAnchors;
    }

    @Autowired(required = false)
    void setWardrobePreviewSelections(FashionWardrobePreviewSelectionStore wardrobePreviewSelections) {
        this.wardrobePreviewSelections = wardrobePreviewSelections;
    }

    /**
     * 回答一条普通问题。调用者是 ILinkReplyService，返回值最终仍会作为文字发回微信。
     *
     * @param userId 入站 WeixinMessage.fromUserId()，用于隔离不同用户的历史
     * @param prompt 当前消息中的文字，或微信已提供的语音转写
     * @param images 本轮入站图片的解密字节；没有图片时是空列表
     */
    public String answer(String userId, String prompt, List<AiImage> images) {
        return answer(userId, prompt, images, List.of());
    }

    /** 文件和图片都只用于当前轮次，不把二进制内容放入聊天记忆。 */
    public String answer(String userId, String prompt, List<AiImage> images, List<AiFile> files) {
        return answerRich(userId, prompt, images, files).text();
    }

    /** 供微信回复层使用：除文字外还能带回本轮 Agent 工具生成的图片。 */
    public AssistantAnswer answerRich(String userId, String prompt, List<AiImage> images, List<AiFile> files) {
        return answerInternal(userId, prompt, prompt, images, files);
    }

    /**
     * “语音：”模式的回答入口。模型额外收到简洁播报要求，但聊天记录只保存用户真实问题，
     * 不把内部的长度限制带进下一轮对话。
     */
    public String answerForVoice(String userId, String prompt) {
        String modelPrompt = prompt + "\n\n请用自然、适合语音播报的简洁中文回答，最多 120 个汉字。";
        return answerInternal(userId, prompt, modelPrompt, List.of(), List.of()).text();
    }

    /**
     * 允许业务层附加用户不可见的内部协议提示，同时聊天记忆只保存用户真正发送的文字。
     * TJY 文件生成协议使用这个入口让模型返回 FILE_GEN||JSON 标记。
     */
    public String answerWithInternalPrompt(
            String userId,
            String userPrompt,
            String modelPrompt,
            List<AiFile> files
    ) {
        return answerInternal(userId, userPrompt, modelPrompt, List.of(), files == null ? List.of() : files).text();
    }

    public AssistantAnswer answerWithInternalPromptRich(
            String userId, String userPrompt, String modelPrompt, List<AiFile> files
    ) {
        return answerWithInternalPromptRich(userId, userPrompt, modelPrompt, List.of(), files);
    }

    /** Internal prompt entry point that preserves the current turn's visual inputs. */
    public AssistantAnswer answerWithInternalPromptRich(
            String userId, String userPrompt, String modelPrompt,
            List<AiImage> images, List<AiFile> files
    ) {
        return answerWithInternalPromptRich(userId, userPrompt, modelPrompt, images, files,
                CurrentVisualTurn.current().userUpload());
    }

    /**
     * Visual edit planning must use the current pixels and edit instruction as its source of truth.
     * Retain dialogue goals and questions while explicitly prioritizing new visual facts over old descriptions.
     */
    public AssistantAnswer answerWithInternalPromptRich(
            String userId, String userPrompt, String modelPrompt,
            List<AiImage> images, List<AiFile> files, boolean freshVisualContext
    ) {
        return answerInternal(
                userId,
                userPrompt,
                modelPrompt,
                images == null ? List.of() : images,
                files == null ? List.of() : files,
                freshVisualContext
        );
    }

    private AssistantAnswer answerInternal(
            String userId, String memoryPrompt, String modelPrompt, List<AiImage> images, List<AiFile> files
    ) {
        return answerInternal(userId, memoryPrompt, modelPrompt, images, files, false);
    }

    private AssistantAnswer answerInternal(
            String userId, String memoryPrompt, String modelPrompt, List<AiImage> images, List<AiFile> files,
            boolean freshVisualContext
    ) {
        WardrobeConfirmationRequest request = WardrobeConfirmationRequest.open(userId);
        AgentExecutionBudget executionBudget = AgentExecutionBudgetHolder.current()
            .orElseGet(()->AgentExecutionBudget.forRequest(memoryPrompt, images, files));
        try (AgentExecutionBudgetHolder.Scope ignored = AgentExecutionBudgetHolder.open(executionBudget)) {
            return answerInRequest(userId, memoryPrompt, modelPrompt, images, files, freshVisualContext);
        } finally {
            WardrobeConfirmationReferenceStore references = wardrobeConfirmationReferences;
            if (references != null && !AgentExecutionModeContext.shadowReadOnly()) {
                references.remember(userId, request.attemptsSnapshot());
            }
            request.close();
        }
    }

    private AssistantAnswer answerInRequest(
            String userId,
            String memoryPrompt,
            String modelPrompt,
            List<AiImage> images,
            List<AiFile> files,
            boolean freshVisualContext
    ) {
        if (!properties.isEnabled()) {
            return AssistantAnswer.text(DISABLED_REPLY);
        }
        if ((userId == null || !userId.startsWith("storefront:"))
                && (images == null || images.isEmpty()) && (files == null || files.isEmpty())
                && StandaloneGreetingPolicy.matches(memoryPrompt)) {
            // A greeting is a new social turn, not a request to resume whichever old task
            // happens to be most salient in the retained conversation history.
            return AssistantAnswer.text(StandaloneGreetingPolicy.REPLY);
        }
        boolean shadow = AgentExecutionModeContext.shadowReadOnly();
        // Caffeine 按访问时间自动过期，并对总用户数设置上限，避免长期运行后 Map 无限增长。
        ConversationContextService memory = shadow ? null : conversationContext;
        AgentMemoryVersionContext.Scope memoryVersionScope = null;
        UserConversation conversation = shadow ? new UserConversation(List.of()) : conversations.get(userId,
                ignored -> new UserConversation(memory == null
                        ? conversationHistory.load(ignored, properties.getMaxMemoryMessages()) : List.of()));
        /*
         * Caffeine 负责会话对象的容量和过期，不负责同一用户两次请求的历史顺序。
         * synchronized 锁住该用户自己的会话：同一用户必须一个问题回答完再记下一条；
         * 不同用户锁的是不同对象，仍然可以并行。
         */
        synchronized (conversation) {
            try {
                if (memory != null) memory.open(userId, memoryText(memoryPrompt, images, files));
                List<ConversationMessage> history = conversation.copyMessages();
                String recoveryContext = "";
                if (!shadow) {
                    AgentSessionContext.set(userId, "agent", memoryPrompt);
                    try {
                        FashionAgentRunRecovery.RecoveryDecision recovery =
                                recoverFashionAgentRunDecision(userId, memoryPrompt);
                        if (recovery != null) {
                            if (recovery.kind() != FashionAgentRunRecovery.RecoveryDecision.Kind.READ_ONLY_REPLAN) {
                                rememberLocalTurn(conversation, userId, memoryPrompt, recovery.message(), images, files);
                                return AssistantAnswer.text(recovery.message());
                            }
                            recoveryContext = "\n[只读恢复上下文]\n" + recovery.message()
                                    + "\n候选引用=" + recovery.candidateRefs()
                                    + "\n证据引用=" + recovery.evidenceIds()
                                    + "\n这是重新规划参考，不是业务成功凭证；不得执行写操作。\n[/只读恢复上下文]";
                        }
                    } finally {
                        AgentSessionContext.clear();
                    }
                }
                String effectiveModelPrompt = shadow ? modelPrompt
                        : withFashionWorkflowContext(userId, modelPrompt) + recoveryContext;
                if (memory != null) {
                    var prepared = memory.prepare(userId, effectiveModelPrompt);
                    history = prepared.history();
                    effectiveModelPrompt += prepared.context();
                    memoryVersionScope = AgentMemoryVersionContext.open(
                            userId, prepared.memoryEpoch(), prepared.summaryRevision());
                }
                if (freshVisualContext) effectiveModelPrompt += FashionGuidePolicy.CURRENT_PHOTO;
                /*
                 * Completion 与 Responses 请求都设置为 store=false，服务端不替我们保存上下文。
                 * 所以每次调用都复制最近历史，并连同本轮 prompt/images 重新发给模型。
                 */
                com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("CHAT_CONTEXT",java.util.Map.of("historyCount",history.size(),"history",history,"userInput",memoryPrompt,"modelInput",effectiveModelPrompt,"images",images==null?0:images.size(),"files",files==null?0:files.size(),"memoryEnabled",memory!=null));
                trace.request(userId, memoryPrompt, effectiveModelPrompt, history.size(), images, files);
                AiRequestBudget budget = budgetPolicy.plan(history, effectiveModelPrompt, images, files);
                AiUsageMeter.Reservation reservation = usageMeter.reserve(userId, budget);
                if (!reservation.allowed()) {
                    log.info("AI request rejected by budget, user={}, reason={}, taskClass={}",
                            anonymize(userId), reservation.rejectReason(), budget.taskClass());
                    return AssistantAnswer.text(reservation.rejectReason() == AiUsageMeter.RejectReason.INPUT_TOO_LARGE
                            ? AiUsageMeter.INPUT_TOO_LARGE_REPLY
                            : AiUsageMeter.DAILY_LIMIT_REPLY);
                }
                LlmGateway.ModelReply reply;
                boolean settled = false;
                long gatewayStartedAt = System.nanoTime();
                try {
                    if (!AgentExecutionBudgetHolder.tryReserveModelRequest()) {
                        throw new AiGatewayException(AiGatewayException.Kind.AGENT_ROUND_LIMIT);
                    }
                    AgentSessionContext.setOriginalUserRequest(memoryPrompt);
                    try {
                        reply = gateway.generate(userId, history, effectiveModelPrompt, images, files, budget);
                    } finally {
                        AgentSessionContext.clearOriginalUserRequest();
                    }
                    reply = decodeVerifiedToolText(reply);
                    String safeModelText = ToolCallTextGuard.sanitize(reply.text());
                    if (!java.util.Objects.equals(safeModelText, reply.text())) {
                        log.warn("Textual tool-call markup returned by model; suppressing user reply, user={}",
                                anonymize(userId));
                        reply = new LlmGateway.ModelReply(safeModelText, reply.model(), reply.artifacts(),
                                reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                    }
                    long durationMs = elapsedMillis(gatewayStartedAt);
                    usageMeter.complete(reservation, reply.protocol(), reply.model(), reply.usage(), durationMs);
                    trace.modelCompleted(userId, reply.protocol(), reply.model(), durationMs, reply.usage(), reply.text());
                    settled = true;
                    List<String> terminalTools=reply.routePlan()==null?List.of():reply.routePlan().selectedTools();
                    if(reply.artifacts().isEmpty()&&!terminalTools.isEmpty()&&reply.toolEvidence().stream().anyMatch(e->
                            "EXECUTION_UNAVAILABLE".equals(e.kind())&&terminalTools.contains(e.toolName()))) {
                        if(memory!=null)memory.complete(userId,reply.text(),false);
                        return AssistantAnswer.text(reply.text());
                    }
                    if ("llm-tool-route-planner-fail-closed".equals(reply.protocol())) {
                        if (memory != null) memory.complete(userId, reply.text(), false);
                        return AssistantAnswer.text(reply.text());
                    }
                    if ("llm-tool-route-planner".equals(reply.protocol())) {
                        if (memory != null) memory.complete(userId, reply.text(), false);
                        return AssistantAnswer.text(reply.text());
                    }
                    FashionResponseEvidenceGuard evidenceGuard = fashionResponseEvidenceGuard;
                    if (evidenceGuard != null && !shadow) {
                        FashionResponseEvidenceGuard.Evaluation evaluation = evidenceGuard.evaluate(
                                userId, memoryPrompt, reply.text(), reply.artifacts(), reply.toolEvidence(),
                                reply.routePlan());
                        traceGuardDecision(userId, evaluation, 0);
                        if (evaluation.requiresRepair() && fashionResponseGuardV2Enabled
                                && WardrobeConfirmationRequest.attempts(userId).isEmpty()
                                && reply.artifacts().isEmpty()&&reply.toolEvidence().stream().noneMatch(e->e.provesStateChange()||e.kind().equals("TASK_CREATED"))
                                && reply.routePlan()!=null&&reply.routePlan().decision()==LlmToolRoutePlanner.Decision.ROUTE
                                && reply.routePlan().selectedTools().stream().allMatch(n->com.example.ykdsummer.ai.orchestration.AgentToolCatalog.find(n).map(d->d.risk()==com.example.ykdsummer.ai.orchestration.AgentToolCatalog.Risk.READ_ONLY).orElse(false))) {
                            LlmGateway.ModelReply repaired = repairFashionEvidence(
                                    userId, memoryPrompt, effectiveModelPrompt, history, images, files, evaluation,reply.routePlan());
                            if (repaired != null && !"llm-tool-route-planner-fail-closed".equals(repaired.protocol())
                                    && !"llm-tool-route-planner".equals(repaired.protocol())) {
                                reply = mergeReplies(reply, repaired);
                                evaluation = evidenceGuard.evaluate(
                                        userId, memoryPrompt, reply.text(), reply.artifacts(), reply.toolEvidence(),
                                        reply.routePlan());
                                traceGuardDecision(userId, evaluation, 1);
                            }
                        }
                        String guardedText = evaluation.requiresRepair()
                                ? evaluation.fallbackText() : evaluation.text();
                        if (!guardedText.equals(reply.text()) || evaluation.requiresRepair()) {
                            reply = new LlmGateway.ModelReply(guardedText, reply.model(),
                                    evaluation.requiresRepair() ? List.of() : reply.artifacts(),
                                    reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                        }
                    }
                    String normalizedToolText = normalizeWeatherRecommendationToolLeak(
                            memoryPrompt, reply.text(), reply.toolEvidence(), !reply.artifacts().isEmpty());
                    if (!normalizedToolText.equals(reply.text())) {
                        log.warn("Structured weather tool output leaked into fashion reply; normalized, user={}",
                                anonymize(userId));
                        reply = new LlmGateway.ModelReply(normalizedToolText, reply.model(), reply.artifacts(),
                                reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                    }
                    // A current image supplied in this very request is already visual evidence: the
                    // compatible vision gateway received its pixels and generated the answer from that
                    // multimodal input. Requiring a second inspect_image round here would add latency
                    // and, worse, suppress a valid direct vision response. Keep the structured tool
                    // evidence requirement for history-only image references where no pixels arrived.
                    boolean hasCurrentVisualInput = hasVisualInput(images, files);
                    if (VisualEvidencePolicy.requiresInspection(memoryPrompt, modelPrompt)
                            && !hasCurrentVisualInput
                            && !VisualEvidencePolicy.hasInspectionEvidence(reply.toolEvidence())
                            && !VisualEvidencePolicy.hasGroundedGarmentSearch(reply.toolEvidence())) {
                        log.warn("Visual response suppressed without inspection evidence, user={}", anonymize(userId));
                        reply = new LlmGateway.ModelReply(
                                VisualEvidencePolicy.MISSING_INSPECTION_REPLY, reply.model(), List.of(),
                                reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                    }
                } catch (AiGatewayException exception) {
                    long durationMs = elapsedMillis(gatewayStartedAt);
                    String protocol = anticipatedProtocol(images, files);
                    usageMeter.fail(reservation, protocol, "", exception.kind().name(), durationMs);
                    trace.modelFailure(userId, protocol, "", durationMs, exception.kind().name());
                    throw exception;
                } catch (RuntimeException exception) {
                    long durationMs = elapsedMillis(gatewayStartedAt);
                    String protocol = anticipatedProtocol(images, files);
                    usageMeter.fail(reservation, protocol, "", "UNEXPECTED_ERROR", durationMs);
                    trace.modelFailure(userId, protocol, "", durationMs, "UNEXPECTED_ERROR");
                    throw exception;
                } finally {
                    if (!settled) {
                        usageMeter.release(reservation);
                    }
                }
                // Persist the authoritative business reply even when it corrects the model's status claim.
                if (memory != null) {
                    String memoryReply = memory.authoritativeReply(userId, reply.text());
                    if (memoryReply != null && !memoryReply.equals(reply.text())) {
                        reply = new LlmGateway.ModelReply(memoryReply, reply.model(), reply.artifacts(),
                                reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                    }
                }
                FashionGuideReplyComposer composer = guideComposer;
                if (!shadow && composer != null && !reply.toolEvidence().isEmpty()
                        && !fashionResponseEvidenceGuard.evaluate(userId, memoryPrompt, reply.text(),
                                reply.artifacts(), reply.toolEvidence(), reply.routePlan()).requiresRepair()) {
                    String wording = composer.compose(userId, memoryPrompt, effectiveModelPrompt, reply.text(),
                            reply.artifacts(), reply.toolEvidence());
                    var phrasingProof = fashionResponseEvidenceGuard.evaluate(userId, memoryPrompt, wording,
                            reply.artifacts(), reply.toolEvidence(), reply.routePlan());
                    if (!phrasingProof.requiresRepair() && wording.equals(phrasingProof.text())) {
                        reply = new LlmGateway.ModelReply(wording, reply.model(), reply.artifacts(),
                                reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                    }
                }
                reply = decodeVerifiedToolText(reply);
                String finalSafeText = ToolCallTextGuard.sanitize(reply.text());
                if (!java.util.Objects.equals(finalSafeText, reply.text())) {
                    log.warn("Tool-call markup reached final reply boundary; suppressing user reply, user={}",
                            anonymize(userId));
                    reply = new LlmGateway.ModelReply(finalSafeText, reply.model(), reply.artifacts(),
                            reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
                }
                rememberLocalTurn(conversation, userId, memoryPrompt, reply.text(), images, files,
                        reply.artifacts());
                long imageArtifactCount = reply.artifacts().stream().filter(artifact -> artifact.type()
                        == com.example.ykdsummer.ai.model.AiArtifact.Type.IMAGE).count();
                long selectableArtifactCount = reply.artifacts().stream().filter(artifact -> artifact.type()
                        == com.example.ykdsummer.ai.model.AiArtifact.Type.IMAGE && artifact.selectionRank() > 0).count();
                long actionableArtifactCount = reply.artifacts().stream().filter(artifact -> artifact.type()
                        == com.example.ykdsummer.ai.model.AiArtifact.Type.IMAGE && artifact.selectionAction() != null).count();
                log.info("Agent reply image metadata imageCount={} selectableCount={} actionableCount={}",
                        imageArtifactCount, selectableArtifactCount, actionableArtifactCount);
                if (!fashionResponseEvidenceGuard.evaluate(userId, memoryPrompt, reply.text(),
                        reply.artifacts(), reply.toolEvidence(), reply.routePlan()).requiresRepair()) {
                    com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome.complete(reply.routePlan(), reply.toolEvidence());
                }
                return new AssistantAnswer(reply.text(), reply.artifacts(), reply.toolEvidence());
            } catch (ConversationContextService.Replayed replay) {
                return AssistantAnswer.text(replay.reply());
            } catch (ConversationContextService.Unavailable exception) {
                log.warn("Conversation memory unavailable user={} reason={} detail={}",
                        anonymize(userId), exception.reasonCode(), exception.reasonMessage());
                return AssistantAnswer.text(ConversationContextService.UNAVAILABLE_REPLY);
            } catch (AiGatewayException exception) {
                // AiTraceLogger already emitted the protocol, duration and sanitized user label for this failure.
                log.debug("AI request mapped to user-safe reply, user={}, kind={}", anonymize(userId), exception.kind());
                String memoryReceipt = memory == null ? null : memory.confirmedReply(userId);
                if (memoryReceipt != null) {
                    rememberLocalTurn(conversation, userId, memoryPrompt, memoryReceipt, images, files);
                    return AssistantAnswer.text(memoryReceipt);
                }
                String failedReply = switch (exception.kind()) {
                    case AUTHENTICATION -> AUTH_ERROR_REPLY;
                    case EMPTY_RESPONSE -> EMPTY_REPLY;
                    case MEMORY_INVALIDATED -> MEMORY_INVALIDATED_REPLY;
                    case TEMPORARY_UNAVAILABLE -> UNAVAILABLE_REPLY;
                    case AGENT_ROUND_LIMIT -> AGENT_ROUND_LIMIT_REPLY;
                };
                if (memory != null) memory.complete(userId, failedReply, false);
                return AssistantAnswer.text(failedReply);
            } catch (RuntimeException exception) {
                log.debug("Unexpected AI failure mapped to user-safe reply, user={}, type={}",
                        anonymize(userId), exception.getClass().getSimpleName());
                String memoryReceipt = memory == null ? null : memory.confirmedReply(userId);
                if (memoryReceipt != null) {
                    rememberLocalTurn(conversation, userId, memoryPrompt, memoryReceipt, images, files);
                    return AssistantAnswer.text(memoryReceipt);
                }
                if (memory != null) memory.complete(userId, UNAVAILABLE_REPLY, false);
                return AssistantAnswer.text(UNAVAILABLE_REPLY);
            } finally {
                if (memoryVersionScope != null) memoryVersionScope.close();
                if (memory != null) memory.close();
            }
        }
    }

    private FashionAgentRunRecovery.RecoveryDecision recoverFashionAgentRunDecision(String userId, String prompt) {
        FashionAgentRunRecovery recovery = fashionAgentRunRecovery;
        return recovery == null ? null : recovery.decide(userId, prompt).orElse(null);
    }

    private LlmGateway.ModelReply repairFashionEvidence(
            String userId,
            String memoryPrompt,
            String effectiveModelPrompt,
            List<ConversationMessage> history,
            List<AiImage> images,
            List<AiFile> files,
            FashionResponseEvidenceGuard.Evaluation evaluation,LlmToolRoutePlanner.Plan verifiedPlan
    ) {
        if(!com.example.ykdsummer.ai.orchestration.AgentRecovery.reserve("ANSWER_GUARD","MISSING_EVIDENCE",evaluation.repairInstruction(),true))return null;
        String repairPrompt = effectiveModelPrompt + "\n\n" + evaluation.repairInstruction();
        AiRequestBudget repairBudget = budgetPolicy.plan(history, repairPrompt, images, files);
        AiUsageMeter.Reservation repairReservation = usageMeter.reserve(userId, repairBudget);
        if (!repairReservation.allowed()) {
            log.info("Fashion evidence repair skipped by budget, user={}, reason={}, taskClass={}",
                    anonymize(userId), repairReservation.rejectReason(), repairBudget.taskClass());
            return null;
        }
        if (!AgentExecutionBudgetHolder.tryReserveModelRequest()) {
            log.info("Fashion evidence repair skipped by shared Agent budget, user={}", anonymize(userId));
            usageMeter.release(repairReservation);
            return null;
        }
        boolean settled = false;
        long startedAt = System.nanoTime();
        var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
        var colors=recoveryColors!=null&&owner!=null&&!owner.journeyId().isBlank()?recoveryColors.load(userId,owner.journeyId()):com.example.ykdsummer.fashion.application.EffectiveColorContext.current();
        try(var colorScope=com.example.ykdsummer.fashion.application.EffectiveColorContext.open(colors);
            var recovery=com.example.ykdsummer.ai.orchestration.AgentReplanControl.evidenceRepair(verifiedPlan,evaluation.repairInstruction())) {
            AgentSessionContext.setOriginalUserRequest(memoryPrompt);
            LlmGateway.ModelReply repaired =
                    gateway.generate(userId, history, repairPrompt, images, files, repairBudget);
            repaired = decodeVerifiedToolText(repaired);
            String safeText = ToolCallTextGuard.sanitize(repaired.text());
            if (!java.util.Objects.equals(safeText, repaired.text())) {
                log.warn("Tool-call markup returned by evidence repair; suppressing user reply, user={}",
                        anonymize(userId));
                repaired = new LlmGateway.ModelReply(safeText, repaired.model(), repaired.artifacts(),
                        repaired.usage(), repaired.protocol(), repaired.toolEvidence(), repaired.routePlan());
            }
            long durationMs = elapsedMillis(startedAt);
            usageMeter.complete(repairReservation, repaired.protocol(), repaired.model(), repaired.usage(), durationMs);
            trace.modelCompleted(
                    userId, repaired.protocol(), repaired.model(), durationMs, repaired.usage(), repaired.text());
            settled = true;
            return repaired;
        } catch (AiGatewayException failure) {
            long durationMs = elapsedMillis(startedAt);
            String protocol = anticipatedProtocol(images, files);
            usageMeter.fail(repairReservation, protocol, "", "EVIDENCE_REPAIR_" + failure.kind().name(), durationMs);
            trace.modelFailure(userId, protocol, "", durationMs, "EVIDENCE_REPAIR_" + failure.kind().name());
            settled = true;
            return null;
        } catch (RuntimeException failure) {
            long durationMs = elapsedMillis(startedAt);
            String protocol = anticipatedProtocol(images, files);
            usageMeter.fail(repairReservation, protocol, "", "EVIDENCE_REPAIR_UNEXPECTED_ERROR", durationMs);
            trace.modelFailure(userId, protocol, "", durationMs, "EVIDENCE_REPAIR_UNEXPECTED_ERROR");
            settled = true;
            return null;
        } finally {
            AgentSessionContext.clearOriginalUserRequest();
            if (!settled) usageMeter.release(repairReservation);
        }
    }

    private void traceGuardDecision(
            String userId,
            FashionResponseEvidenceGuard.Evaluation evaluation,
            int repairAttempt
    ) {
        trace.fashionGuardDecision(
                userId,
                evaluation.decision().name(),
                evaluation.requiredEvidence(),
                evaluation.missingEvidence(),
                evaluation.observedEvidence(),
                evaluation.answerRewritten(),
                repairAttempt);
    }

    /** Prevents a raw weather-tool object from becoming the user-facing answer after a successful recommendation. */
    static String normalizeWeatherRecommendationToolLeak(
            String prompt,
            String reply,
            List<ToolExecutionEvidence> evidence,
            boolean hasArtifacts
    ) {
        if (reply == null || reply.isBlank() || evidence == null || evidence.stream().noneMatch(
                AiChatService::isOutfitRetrievalEvidence)) {
            return reply;
        }
        String trimmed = reply.strip();
        boolean rawWeatherObject = trimmed.startsWith("{") && trimmed.endsWith("}")
                && trimmed.contains("\"weather\"")
                && (trimmed.contains("\"temperatureCelsius\"") || trimmed.contains("\"temperature\""));
        // A model can emit the weather tool object even when the user's outfit
        // request only mentions a city/scene (for example “杭州周末出游”).
        // The structured evidence is the reliable signal here: a weather-shaped
        // JSON reply after an outfit retrieval is never a valid user-facing
        // recommendation, regardless of which weather keyword survived intent
        // parsing.
        if (!rawWeatherObject) return reply;
        boolean personal = evidence.stream().anyMatch(item -> item != null
                && "recommend_outfits_from_wardrobe".equals(item.toolName()));
        boolean external = evidence.stream().anyMatch(item -> item != null
                && "find_external_outfits".equals(item.toolName()));
        if (personal) {
            return hasArtifacts
                    ? "已结合当前天气，从你的衣橱完成了穿搭推荐，穿搭图已随本轮消息附上。"
                    : "已结合当前天气，从你的衣橱完成了穿搭推荐。";
        }
        String source = external ? "外部候选" : "公共穿搭参考库";
        return hasArtifacts
                ? "已结合当前天气，从" + source + "完成了穿搭检索，相关图片已随本轮消息附上。"
                : "已结合当前天气，从" + source + "完成了穿搭检索。";
    }

    private static boolean isOutfitRetrievalEvidence(ToolExecutionEvidence item) {
        if (item == null || !item.provesRetrieval()) return false;
        return Set.of("recommend_outfits_from_wardrobe", "find_external_outfits",
                "search_fashion_references").contains(item.toolName());
    }


    private static boolean hasVisualInput(List<AiImage> images, List<AiFile> files) {
        return (images != null && !images.isEmpty()) || (files != null && !files.isEmpty());
    }

    private static LlmGateway.ModelReply mergeReplies(
            LlmGateway.ModelReply first,
            LlmGateway.ModelReply repaired
    ) {
        boolean newCandidatePage = repaired.toolEvidence().stream().anyMatch(ToolExecutionEvidence::provesRetrieval)
                && repaired.artifacts().stream().anyMatch(a -> !a.recommendationPageKey().isBlank());
        List<AiArtifact> mergedArtifacts = new ArrayList<>(first.artifacts().stream()
                .filter(a -> !newCandidatePage || a.recommendationPageKey().isBlank()).toList());
        for (AiArtifact candidate : repaired.artifacts()) {
            if (mergedArtifacts.stream().noneMatch(existing -> sameArtifact(existing, candidate))) {
                mergedArtifacts.add(candidate);
            }
        }
        LinkedHashSet<ToolExecutionEvidence> mergedEvidence = new LinkedHashSet<>(first.toolEvidence().stream()
                .filter(e -> !newCandidatePage || !e.provesRetrieval()).toList());
        mergedEvidence.addAll(repaired.toolEvidence());
        return new LlmGateway.ModelReply(
                repaired.text(),
                repaired.model(),
                mergedArtifacts,
                repaired.usage(),
                repaired.protocol(),
                List.copyOf(mergedEvidence),
                repaired.routePlan() == null ? first.routePlan() : repaired.routePlan());
    }

    private static LlmGateway.ModelReply decodeVerifiedToolText(LlmGateway.ModelReply reply) {
        if (reply.toolEvidence().isEmpty()) return reply;
        String text = reply.text();
        // Spring AI return-direct and a model may each wrap a String result. Decode only
        // complete JSON strings; never replace backslashes inside ordinary customer text.
        for (int layer = 0; layer < 2; layer++) {
            String decoded = ReturnDirectToolCallback.directOutput(text);
            if (java.util.Objects.equals(decoded, text)) break;
            text = decoded;
        }
        return java.util.Objects.equals(text, reply.text()) ? reply : new LlmGateway.ModelReply(text,
                reply.model(), reply.artifacts(), reply.usage(), reply.protocol(), reply.toolEvidence(), reply.routePlan());
    }

    private static boolean sameArtifact(AiArtifact left, AiArtifact right) {
        if (left == right) return true;
        if (left == null || right == null || left.type() != right.type()) return false;
        if (left.bytes() != null && right.bytes() != null) {
            return Arrays.equals(left.bytes(), right.bytes());
        }
        return left.version() == right.version()
                && java.util.Objects.equals(left.assetId(), right.assetId());
    }

    public void clear(String userId) {
        clear(userId, false);
    }

    /** Clears conversation-derived memory once; durable wardrobe/assets remain outside this lifecycle. */
    public void clear(String userId, boolean includePreferences) {
        if (AgentExecutionModeContext.shadowReadOnly()) return;
        // “清空”命令传入当前发送者 ID，只删除这一位用户的记录。
        UserConversation removed = conversations.getIfPresent(userId);
        conversations.invalidate(userId);
        if (removed != null) {
            synchronized (removed) {
                removed.messages.clear();
            }
        }
        if (conversationContext != null) conversationContext.clear(userId, includePreferences);
        else conversationHistory.clear(userId);
        FashionSearchContextStore searchContexts = fashionSearchContexts;
        if (searchContexts != null) searchContexts.clear(userId);
        FashionImageGenerationGate imageGate = fashionImageGenerationGate;
        if (imageGate != null) imageGate.clear(userId);
        FashionRecommendationActionStore actions = fashionRecommendationActions;
        if (actions != null) actions.clear(userId);
        com.example.ykdsummer.fashion.application.FashionExternalSelectionStore external = fashionExternalSelections;
        if (external != null) external.clear(userId);
        com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore selected = fashionSelectedOutfits;
        if (selected != null) selected.clear(userId);
        com.example.ykdsummer.fashion.application.FashionGarmentAnchorStore anchors = fashionGarmentAnchors;
        if (anchors != null) anchors.clear(userId);
        FashionWardrobePreviewSelectionStore previews = wardrobePreviewSelections;
        if (previews != null) previews.clear(userId);
        WardrobeConfirmationReferenceStore confirmationReferences = wardrobeConfirmationReferences;
        if (confirmationReferences != null) confirmationReferences.clear(userId);
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    private String withFashionWorkflowContext(String userId, String modelPrompt) {
        // The gateway installs the fixed policy once as a SystemMessage.
        // Only changing workflow facts belong in this user-message context.
        String result = modelPrompt;
        FashionAgentWorkflowContextProvider provider = fashionWorkflowContext;
        if (provider != null) {
            try { result += "\n" + java.util.Objects.toString(provider.contextFor(userId), ""); }
            catch (RuntimeException failure) {
                log.warn("Fashion workflow context could not be loaded, user={}", anonymize(userId));
            }
        }
        for (AgentConversationContextProvider channel : channelContexts) {
            try { result += "\n" + java.util.Objects.toString(channel.contextFor(userId), ""); }
            catch (RuntimeException failure) {
                log.warn("Channel conversation context unavailable, user={}, type={}",
                        anonymize(userId), failure.getClass().getSimpleName());
                // Missing persisted UI facts must not be silently replaced by guesses.
                result += "\n[内部会话回执缺失]网页状态暂不可读，不得猜测历史选款或成品，必要时追问。[/内部会话回执缺失]";
            }
        }
        return result;
    }

    private void rememberLocalTurn(
            UserConversation conversation, String userId, String memoryPrompt, String reply,
            List<AiImage> images, List<AiFile> files
    ) {
        rememberLocalTurn(conversation, userId, memoryPrompt, reply, images, files, List.of());
    }

    /**
     * Keeps a compact, text-only receipt of outbound media in the conversation memory.
     * The image bytes are still delivered through iLink and are never copied into the
     * LLM history; the receipt lets a later turn know that the previous answer included
     * a real image and what kind of image it was.
     */
    private void rememberLocalTurn(
            UserConversation conversation, String userId, String memoryPrompt, String reply,
            List<AiImage> images, List<AiFile> files, List<AiArtifact> artifacts
    ) {
        if (AgentExecutionModeContext.shadowReadOnly()) return;
        ConversationMessage userMessage = new ConversationMessage(
                ConversationMessage.Role.USER, memoryText(memoryPrompt, images, files));
        String durableReply = memoryTextWithArtifactReceipt(reply, artifacts);
        ConversationMessage assistantMessage = new ConversationMessage(
                ConversationMessage.Role.ASSISTANT, durableReply);
        conversation.remember(userMessage, properties.getMaxMemoryMessages());
        conversation.remember(assistantMessage, properties.getMaxMemoryMessages());
        if (conversationContext != null) conversationContext.complete(userId, durableReply, true);
        else conversationHistory.appendTurn(userId, userMessage, assistantMessage);
    }

    private static String memoryTextWithArtifactReceipt(String reply, List<AiArtifact> artifacts) {
        String base = reply == null ? "" : reply;
        if (artifacts == null || artifacts.isEmpty()) return base;
        String receipt = artifacts.stream()
                .filter(artifact -> artifact != null && artifact.bytes() != null && artifact.bytes().length > 0)
                .map(artifact -> {
                    String kind = artifact.type() == null ? "媒体" : switch (artifact.type()) {
                        case IMAGE -> "图片";
                        case AUDIO -> "语音文件";
                        case DOCUMENT -> "文档";
                    };
                    String description = artifact.description() == null
                            ? "" : artifact.description().replace('\n', ' ').strip();
                    return description.isBlank() ? kind : kind + "（" + description + "）";
                })
                .distinct()
                .collect(java.util.stream.Collectors.joining("、"));
        if (receipt.isBlank()) return base;
        return base + "\n[本轮已生成并准备发送真实" + receipt
                + "；后续用户说‘刚才的图片/拼接板/试穿图’时，应按真实任务状态或图片资产处理，不要说本轮没有图片。]";
    }

    public String model() {
        return properties.getModel();
    }

    int conversationCount() {
        conversations.cleanUp();
        return Math.toIntExact(conversations.estimatedSize());
    }

    /**
     * 图片只服务于当前模型请求，不把 Base64 大数据放进历史；历史中只留下“本轮带图”的文字提示。
     */
    private static String memoryText(String prompt, List<AiImage> images, List<AiFile> files) {
        int imageCount = images == null ? 0 : images.size();
        List<AiFile> safeFiles = files == null ? List.of() : files;
        StringBuilder memory = new StringBuilder(prompt);
        if (imageCount > 0) {
            memory.append("\n[本轮附带了 ").append(imageCount).append(" 张图片]");
        }
        if (!safeFiles.isEmpty()) {
            memory.append("\n[本轮附带文件：")
                    .append(safeFiles.stream().map(AiFile::fileName).collect(java.util.stream.Collectors.joining("、")))
                    .append(']');
        }
        return memory.toString();
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    private static String anticipatedProtocol(List<AiImage> images, List<AiFile> files) {
        return files != null && !files.isEmpty() ? "responses" : "chat-completions";
    }

    private static long elapsedMillis(long startedAt) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    private static Duration safeMemoryTimeout(Duration configured) {
        return configured == null || configured.isZero() || configured.isNegative()
                ? Duration.ofHours(2)
                : configured;
    }

    private static final class UserConversation {
        /** USER 和 ASSISTANT 消息交替存放，条数达到上限时从最旧消息开始删除。 */
        private final List<ConversationMessage> messages;

        private UserConversation(List<ConversationMessage> initialMessages) {
            this.messages = new ArrayList<>(initialMessages == null ? List.of() : initialMessages);
        }

        private List<ConversationMessage> copyMessages() {
            return List.copyOf(messages);
        }

        private void remember(ConversationMessage message, int maxMessages) {
            messages.add(message);
            // maxMessages 统计的是消息条数，不是问答轮数；默认 20 条约等于 10 轮。
            while (messages.size() > maxMessages) {
                messages.removeFirst();
            }
        }

    }

    public record AssistantAnswer(
            String text,
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> toolEvidence
    ) {
        public AssistantAnswer(String text, List<AiArtifact> artifacts) {
            this(text, artifacts, List.of());
        }

        public AssistantAnswer {
            text = text == null ? "" : text;
            artifacts = artifacts == null ? List.of() : List.copyOf(artifacts);
            toolEvidence = toolEvidence == null ? List.of() : List.copyOf(toolEvidence);
        }

        public static AssistantAnswer text(String value) {
            return new AssistantAnswer(value, List.of());
        }
    }
}
