package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Validates user-visible fashion claims against structured tool evidence.
 *
 * <p>The guard never invents a completed action. It either allows a proven
 * answer, removes unverifiable markdown image links, or asks the caller to run
 * one bounded repair turn. Callers that cannot repair use the truthful
 * {@link Evaluation#fallbackText()}.</p>
 */
@Component
public class FashionResponseEvidenceGuard {
    private static final Pattern MARKDOWN_IMAGE =
            Pattern.compile("!\\[[^\\]]*]\\([^)]*\\)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OUTFIT_SELECTION =
            Pattern.compile("(^|\\s|选|要|就)(第)?[一二三123]套($|\\s|吧|了|不错|这个|那套)");
    private static final Pattern PREVIEW_SELECTION =
            Pattern.compile("第?[一二三四五六七八九十\\d]+页.{0,8}(左上|右上|左下|右下)|"
                    + "(左上|右上|左下|右下).{0,8}(那件|这件|衣服|单品)");
    private static final Pattern ASYNC_PENDING_SENTENCE = Pattern.compile(
            "(?m)[^。！？\\n]*(?:正在后台生成|仍在后台生成|正在生成|生成中|后台处理中|"
                    + "完成后会自动发|完成后会主动发)[^。！？\\n]*[。！？]?");
    private static final Pattern INTERNAL_NARRATION_LINE = Pattern.compile(
            "(?m)^.*(?:\\[/?内部|服务端证据修复轮|完全遵守规则|系统提示词|"
                    + "wardrobeItemId|candidateId|optionId).*(?:\\R|$)");
    private static final Pattern INTERNAL_METADATA_CLAUSE = Pattern.compile(
            "(?:；|,)?\\s*(?:召回通道=[^；。\\n]+|；?依据=[^；。\\n]+|"
                    + "本次向量候选数=\\d+，?硬条件通过数=\\d+)[；。]?");

    private static final Set<String> REAL_DATA_MARKERS = Set.of(
            "衣柜", "衣橱", "外部候选", "外面的衣服", "公共搭配", "公共参考", "真实单品",
            "上衣", "上装", "下装", "裤子", "裙子", "外套", "穿搭", "搭配", "试穿", "换装",
            "提取", "抠图", "衣物草稿");
    private static final Set<String> RETRIEVAL_ACTIONS = Set.of(
            "找", "查", "搜索", "检索", "推荐", "看看", "查看", "展示", "发给我", "发我",
            "搭一套", "配一套", "配条", "配件", "有哪些", "有没有");
    private static final Set<String> OUTFIT_REQUESTS = Set.of(
            "搭一套", "配一套", "选一套", "推荐穿搭", "推荐一套", "怎么穿", "穿什么", "衣服搭配");
    private static final Set<String> IMAGE_REQUESTS = Set.of(
            "图片给我", "图片发", "发图片", "真实图片", "长什么样", "看看衣服", "放一起看看",
            "拼接图", "搭配图");
    private static final Set<String> TASK_REQUESTS = Set.of(
            "生成概念图", "概念穿搭图", "生成效果图", "穿到我身上", "试穿", "换装", "提取",
            "抠图", "重新生成", "重新提取");
    private static final Set<String> TASK_CLAIMS = Set.of(
            "正在生成", "正在为你生成", "生成中", "还在生成", "已生成", "已经生成", "生成好了",
            "图片已", "完成后会自动", "正在提交", "已提交", "后台处理中", "还在后台处理",
            "任务编号");
    private static final Set<String> TEMPORARY_IMAGE_REFERENCE_MARKERS = Set.of(
            "临时参考", "本次参考", "这张图片作为参考", "图片作为本次参考");
    private static final Set<String> EXPLICIT_NO_SEARCH_MARKERS = Set.of(
            "不要搜索", "不要检索", "不搜索", "不检索", "先不搜索", "先不检索");
    private static final Set<String> RETRIEVAL_CLAIMS = Set.of(
            "推荐第", "建议第", "找到以下", "已为你找到", "符合条件的衣服", "候选如下");
    private static final Set<String> HONEST_NO_RESULT_CLAIMS = Set.of(
            "没有可用", "没有符合", "暂时没有", "暂无", "未找到", "无法形成", "缺口", "没有合适",
            "没有足够", "没有匹配");
    private static final Set<String> SELECTION_CLAIMS = Set.of(
            "已锁定", "已经锁定", "已选定", "已经选定", "已选择第");
    private static final Set<String> SOURCE_BOUND_ACTIONS = Set.of(
            "SEARCH_PUBLIC_REFERENCE", "SEARCH_EXTERNAL_CANDIDATES", "SEARCH_PERSONAL_WARDROBE",
            "RECOMMEND_OUTFIT", "OUTFIT_BOARD", "SELECT_OPTION", "REPLACE_GARMENT",
            "COMPARE_SOURCES", "REVIEW_OUTFIT");
    private static final Set<String> SOURCE_BOUND_TOOLS = Set.of(
            "compose_retained_outfit",
            "compose_quoted_outfit","try_on_quoted_outfit",
            "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items",
            "recommend_outfits_from_wardrobe", "show_current_recommended_wardrobe_items",
            "explain_current_outfit_sources", "review_current_outfits", "search_fashion_products",
            "find_external_outfits", "search_quoted_companions", "recommend_external_companion_garments",
            "recommend_cross_source_companion", "search_temporary_garment_candidates",
            "search_fashion_references", "search_fashion_catalog", "select_current_outfit",
            "select_temporary_garment_candidate", "select_recommended_outfit",
            "compose_temporary_garment_outfit_board", "compose_external_outfit_board");

    public String guard(String userId, String userPrompt, String answer, List<AiArtifact> artifacts) {
        return guard(userId, userPrompt, answer, artifacts, List.of());
    }

    public String guard(
            String userId,
            String userPrompt,
            String answer,
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> toolEvidence
    ) {
        Evaluation evaluation = evaluate(userId, userPrompt, answer, artifacts, toolEvidence);
        return evaluation.requiresRepair() ? evaluation.fallbackText() : evaluation.text();
    }

    public Evaluation evaluate(
            String userId,
            String userPrompt,
            String answer,
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> toolEvidence
    ) {
        return evaluate(userId, userPrompt, answer, artifacts, toolEvidence, null);
    }

    /**
     * Evaluates a reply against the semantic plan that authorized the turn.
     * The plan is optional for legacy unit callers, but ACTIVE requests always
     * provide it. This prevents the evidence layer from re-routing by scanning
     * the user's natural-language wording after the model has already planned.
     */
    public Evaluation evaluate(
            String userId,
            String userPrompt,
            String answer,
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> toolEvidence,
            LlmToolRoutePlanner.Plan routePlan
    ) {
        String original = clean(answer);
        String text = clean(MARKDOWN_IMAGE.matcher(original).replaceAll(""));
        boolean removedImageLink = !text.equals(original);
        String withoutPendingClaim = hasImageArtifact(artifacts) && !hasTaskCreatedEvidence(toolEvidence)
                ? clean(ASYNC_PENDING_SENTENCE.matcher(text).replaceAll("")) : text;
        boolean removedPendingClaim = !withoutPendingClaim.equals(text);
        String withoutInternalLines = INTERNAL_NARRATION_LINE.matcher(withoutPendingClaim).replaceAll("");
        String withoutInternalNarration = clean(INTERNAL_METADATA_CLAUSE.matcher(withoutInternalLines).replaceAll(""));
        boolean removedInternalNarration = !withoutInternalNarration.equals(withoutPendingClaim);
        text = withoutInternalNarration;

        // A persisted status lookup with no matching task is still a truthful
        // answer. Do not let the model reuse an old “image could not be read”
        // sentence from conversation memory.
        boolean taskStatusRead = routePlan == null
                ? isImageTaskStatusQuestion(visibleRequest(userPrompt))
                : routePlan.selectedTools().stream().anyMatch(Set.of(
                        "check_image_task", "get_temporary_garment_cutout_status",
                        "check_virtual_tryon_status", "check_selected_outfit_tryon_status")::contains);
        if (taskStatusRead
                && toolEvidence != null
                && toolEvidence.stream().anyMatch(value -> value != null
                && "TASK_STATUS_READ".equals(value.kind())
                && "NOT_FOUND".equals(value.state()))
                && !containsAny(text, Set.of("没有可查询", "没有找到", "没有任务", "无法判断", "不存在", "未找到"))) {
            text = "当前没有可查询的图片任务，因此暂时无法判断失败原因；如果你有任务编号，可以发给我继续查询。";
        }

        EnumSet<Requirement> required = routePlan == null
                ? requirements(userPrompt, original, toolEvidence)
                : requirements(routePlan, original);
        if (requiresSourceMatch(routePlan)) {
            required.add(Requirement.SOURCE_MATCHED);
        }
        if (isHonestZeroHitResponse(original, toolEvidence)) {
            // A real zero-hit lookup is a successful, truthful outcome. It cannot
            // attach a garment image, so an image request must not trigger a repair
            // loop that repeats the same empty lookup.
            required.remove(Requirement.IMAGE_ATTACHED);
        }
        EnumSet<Requirement> observed = observed(artifacts, toolEvidence);
        if (requiresSourceMatch(routePlan)
                && hasMatchingSourceEvidence(toolEvidence, routePlan)) {
            observed.add(Requirement.SOURCE_MATCHED);
        }
        EnumSet<Requirement> missing = EnumSet.copyOf(required);
        boolean wardrobeMutationRequest = routePlan == null
                ? isWardrobeMutationRequest(visibleRequest(userPrompt))
                : routePlan.selectedTools().stream().anyMatch(Set.of(
                        "submit_garment_cutout", "confirm_wardrobe_candidate")::contains);
        missing.removeIf(requirement -> satisfies(requirement, observed, wardrobeMutationRequest));

        // A confirmation can discover that the durable draft is not ready yet. A real cutout
        // task plus an explicit pending reply is useful progress, but it is not proof that the
        // wardrobe row was created. Allow only that truthful intermediate state.
        if (missing.contains(Requirement.STATE_CHANGED)
                && (routePlan == null
                ? isWardrobeFinalConfirmationRequest(visibleRequest(userPrompt))
                : routePlan.selectedTools().contains("confirm_wardrobe_candidate"))
                && hasTaskCreatedEvidence(toolEvidence)
                && isTruthfulPendingWardrobeReply(text)) {
            missing.remove(Requirement.STATE_CHANGED);
        }

        List<String> observedDetails = observedDetails(artifacts, toolEvidence);
        if (!missing.isEmpty()) {
            String truthfulFallback = fallback(missing, routePlan == null ? userPrompt : "");
            if(missing.contains(Requirement.TASK_PROVEN)) {
                var rejection=toolEvidence.stream().filter(e->"TASK_REJECTED".equals(e.kind())&&e.state().startsWith("GARMENT_")).reduce((a,b)->b);
                if(rejection.isPresent())truthfulFallback=FashionGarmentSourceException.message(rejection.get().state());
            }
            if (missing.contains(Requirement.TASK_PROVEN)
                    && routePlan == null
                    && isInspectedImageExtractionWithoutTask(
                    visibleRequest(userPrompt), toolEvidence)) {
                truthfulFallback = "我已经检查了当前图片，但这轮没有形成可提交的提取任务。请补拍目标衣物的大部分轮廓，确保类别、颜色和主要形状清晰可见。";
            }
            return new Evaluation(
                    text,
                    Decision.REPAIR_REQUIRED,
                    Set.copyOf(required),
                    Set.copyOf(missing),
                    observedDetails,
                    removedImageLink || removedPendingClaim || removedInternalNarration,
                    truthfulFallback,
                    repairInstruction(routePlan == null ? userPrompt : "", missing, routePlan));
        }

        if (removedImageLink || removedPendingClaim || removedInternalNarration) {
            if (text.isBlank() && observed.contains(Requirement.IMAGE_ATTACHED)) {
                text = "真实图片已作为本轮附件提供。";
            } else if (text.isBlank()) {
                text = "已移除未经验证的图片链接。";
            }
            return new Evaluation(text, (removedPendingClaim || removedInternalNarration)
                    ? Decision.SANITIZED_RESPONSE : Decision.SANITIZED_LINKS,
                    Set.copyOf(required), Set.of(),
                    observedDetails, true, "", "");
        }
        return new Evaluation(text, Decision.ALLOW, Set.copyOf(required), Set.of(),
                observedDetails, false, "", "");
    }

    private static EnumSet<Requirement> requirements(
            String prompt, String answer, List<ToolExecutionEvidence> evidence
    ) {
        String request = normalized(prompt);
        String response = normalized(answer);
        EnumSet<Requirement> required = EnumSet.noneOf(Requirement.class);

        if (OUTFIT_SELECTION.matcher(request).find() || PREVIEW_SELECTION.matcher(request).find()
                || containsAny(response, SELECTION_CLAIMS)) {
            required.add(Requirement.STATE_CHANGED);
        }
        boolean explicitTaskRequest = containsAny(request, TASK_REQUESTS);
        // Retrieval tools often truthfully say “图片已随本轮附上”.  That is
        // an attachment claim, not proof that an image-generation/try-on task
        // was created. Only treat that wording as a task claim when the user
        // actually requested a task in this turn.
        boolean implicitTaskClaim = containsAny(response, Set.of(
                "正在生成", "正在为你生成", "生成中", "还在生成", "已生成",
                "完成后会自动", "正在提交", "已提交", "后台处理中", "还在后台处理", "任务编号"));
        if (explicitTaskRequest || implicitTaskClaim) {
            required.add(Requirement.TASK_PROVEN);
        }
        if (explicitTaskRequest && !implicitTaskClaim && !containsAny(response, TASK_CLAIMS)
                && containsAny(response, Set.of("先确认", "先选择", "还没有", "需要先", "无法直接",
                "请先", "告诉我", "哪一套", "哪件"))) {
            required.remove(Requirement.TASK_PROVEN);
        }
        if (isWardrobeMutationRequest(request)) {
            if (isWardrobeFinalConfirmationRequest(request)) {
                required.add(Requirement.STATE_CHANGED);
            } else if (!containsAny(request, Set.of("手工", "手动", "不需要图片", "无需图片"))) {
                required.add(Requirement.TASK_PROVEN);
            }
        }
        // A status question must be grounded in the persisted task store. A
        // language model may otherwise repeat the previous successful-looking
        // answer from conversation memory without checking the current state.
        if (isImageTaskStatusQuestion(request)) {
            required.add(Requirement.TASK_PROVEN);
        }
        if (isReviewRequest(request)) {
            required.add(Requirement.REVIEW_COMPLETED);
        }
        boolean outfitNegated = containsAny(request, Set.of(
                "不做穿搭", "不要穿搭", "不推荐衣服", "不推荐穿搭", "只查询天气", "只查天气"));
        boolean weatherOnly = containsAny(request, Set.of("天气", "气温", "温度", "下雨", "降雨"))
                && (outfitNegated || !containsAny(request, Set.of("搭配", "穿搭", "推荐衣服", "推荐一套", "找衣服",
                "衣服", "衣物", "上衣", "下装", "裤", "裙", "外套", "衣橱里", "衣柜里")));
        boolean realDataRequest = !weatherOnly && (containsAny(request, REAL_DATA_MARKERS)
                && containsAny(request, RETRIEVAL_ACTIONS))
                || containsAny(request, OUTFIT_REQUESTS);
        if (realDataRequest || containsAny(response, RETRIEVAL_CLAIMS)) {
            required.add(Requirement.RETRIEVAL_COMPLETED);
        }
        if (isTemporaryAnalysisOnlyRequest(request)) {
            required.remove(Requirement.RETRIEVAL_COMPLETED);
            required.add(Requirement.IMAGE_INSPECTED);
        }
        if (containsAny(request, IMAGE_REQUESTS)) {
            required.add(Requirement.IMAGE_ATTACHED);
        }
        boolean temporaryBoardRequest = containsAny(request, Set.of("拼接", "并排"))
                && containsAny(request, Set.of("衣服", "衣物", "上衣", "下装", "裤", "候选"));
        if (temporaryBoardRequest) {
            required.add(Requirement.IMAGE_ATTACHED);
            required.add(Requirement.STATE_CHANGED);
        }

        // Explicit concept generation is not a wardrobe retrieval.  The
        // natural-language variants below must be treated identically; otherwise
        // a successful generate_image task is incorrectly repaired as if a real
        // wardrobe lookup were missing.
        if (isConceptImageRequest(request)) {
            required.remove(Requirement.RETRIEVAL_COMPLETED);
        }
        // Photo extraction can legitimately end with “no reliable candidate”.
        // IMAGE_INSPECTED proves that the photo was actually examined; do not
        // turn an honest re-shoot request into a false task-submission failure.
        if (isHonestImageExtractionNoHit(request, response, evidence)) {
            required.remove(Requirement.TASK_PROVEN);
        }
        // A selection command locks existing state; it must not force a new retrieval.
        if (OUTFIT_SELECTION.matcher(request).find() && !containsAny(request, RETRIEVAL_ACTIONS)) {
            required.remove(Requirement.RETRIEVAL_COMPLETED);
        }
        // Selecting an existing candidate or composing its board consumes a previously
        // verified candidate page. The successful state receipt proves this action;
        // requiring a fresh search would repeat the side effect and hide the real image.
        if (evidence != null && evidence.stream().anyMatch(value -> value != null
                && value.provesStateChange()
                && Set.of("select_temporary_garment_candidate", "compose_temporary_garment_outfit_board")
                .contains(value.toolName()))) {
            required.remove(Requirement.RETRIEVAL_COMPLETED);
        }
        return required;
    }

    /** Active requests are checked from the semantic plan; user wording never selects proof requirements. */
    private static EnumSet<Requirement> requirements(LlmToolRoutePlanner.Plan plan, String answer) {
        EnumSet<Requirement> required = EnumSet.noneOf(Requirement.class);
        Set<String> tools = plan == null ? Set.of() : Set.copyOf(plan.selectedTools());
        Set<String> retrievalTools = Set.of(
                "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items",
                "recommend_outfits_from_wardrobe", "show_current_recommended_wardrobe_items",
                "explain_current_outfit_sources", "review_current_outfits", "search_fashion_products",
                "find_external_outfits", "search_quoted_companions", "recommend_external_companion_garments",
                "compose_external_outfit_board",
                "recommend_cross_source_companion", "search_temporary_garment_candidates",
                "search_fashion_references", "search_fashion_catalog");
        Set<String> taskTools = Set.of(
                "generate_image", "create_image_revision", "create_multi_image_revision",
                "virtual_try_on_wardrobe_item", "virtual_try_on_temporary_outfit",
                "virtual_try_on_selected_outfit", "retry_temporary_outfit_tryon",
                "retry_selected_outfit_tryon", "submit_garment_cutout");
        Set<String> stateTools = Set.of(
                "select_current_outfit", "select_temporary_garment_candidate", "select_wardrobe_preview_item",
                "confirm_wardrobe_candidate", "save_person_tryon_template", "remember_user_preference",
                "forget_user_preference");
        Set<String> imageTools = Set.of(
                "search_quoted_companions",
                "compose_retained_outfit",
                "show_wardrobe_items", "show_current_recommended_wardrobe_items",
                "show_selected_outfit_board", "compose_temporary_garment_outfit_board",
                "compose_external_outfit_board");
        Set<String> inspectionTools = Set.of("inspect_image", "analyze_image_garments", "analyze_wardrobe_photo");

        if (!java.util.Collections.disjoint(tools, retrievalTools)
                || containsAny(normalized(answer), RETRIEVAL_CLAIMS)) {
            required.add(Requirement.RETRIEVAL_COMPLETED);
        }
        if (!java.util.Collections.disjoint(tools, taskTools)
                || containsAny(normalized(answer), TASK_CLAIMS)) {
            required.add(Requirement.TASK_PROVEN);
        }
        // Finding replacement options has not committed a replacement. Require a selection
        // receipt only when a mutating operation was planned, not for pure candidate discovery.
        boolean replacementDiscovery = "REPLACE_GARMENT".equals(normalizedUpper(plan.action()))
                && !tools.isEmpty() && Set.of("search_temporary_garment_candidates", "search_fashion_catalog",
                "search_fashion_products", "search_wardrobe", "search_wardrobe_semantic",
                "find_external_outfits", "search_quoted_companions", "recommend_external_companion_garments",
                "recommend_cross_source_companion", "resolve_quoted_garments").containsAll(tools);
        if (!java.util.Collections.disjoint(tools, stateTools)
                || Set.of("SELECT_OPTION", "SAVE_PREFERENCE", "FORGET_PREFERENCE").contains(normalizedUpper(plan.action()))
                || "REPLACE_GARMENT".equals(normalizedUpper(plan.action())) && !replacementDiscovery
                || replacementDiscovery && (containsAny(normalized(answer), SELECTION_CLAIMS)
                || containsAny(normalized(answer), Set.of("已换成", "已经换成", "已更换", "已经更换")))) {
            required.add(Requirement.STATE_CHANGED);
        }
        if (!java.util.Collections.disjoint(tools, imageTools)
                || "OUTFIT_BOARD".equalsIgnoreCase(plan.action())) {
            required.add(Requirement.IMAGE_ATTACHED);
        }
        if (!java.util.Collections.disjoint(tools, inspectionTools)) {
            required.add(Requirement.IMAGE_INSPECTED);
        }
        if (tools.contains("review_current_outfits")) required.add(Requirement.REVIEW_COMPLETED);
        // Image version pinning is not another selection. Active plans declare state changes structurally.
        return required;
    }

    private static boolean isTemporaryAnalysisOnlyRequest(String request) {
        if (request == null || request.isBlank()) return false;
        return containsAny(request, TEMPORARY_IMAGE_REFERENCE_MARKERS)
                && containsAny(request, EXPLICIT_NO_SEARCH_MARKERS)
                && containsAny(request, Set.of("识别", "看到了什么", "图片里是什么"));
    }

    private static boolean requiresSourceMatch(LlmToolRoutePlanner.Plan routePlan) {
        String source = routePlan == null ? "" : normalizedUpper(routePlan.source());
        if (!Set.of("PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE", "PUBLIC_REFERENCE", "CROSS_SOURCE")
                .contains(source)) return false;
        String action = normalizedUpper(routePlan.action());
        boolean sourceBoundPlan = SOURCE_BOUND_ACTIONS.contains(action)
                || routePlan.selectedTools().stream().anyMatch(SOURCE_BOUND_TOOLS::contains);
        return sourceBoundPlan;
    }

    private static boolean isImageTaskStatusQuestion(String request) {
        if (request == null || request.isBlank()) return false;
        boolean taskContext = request.contains("图片任务") || request.contains("图片的任务")
                || request.contains("图片生成失败")
                || (request.contains("图片") && request.contains("任务"));
        boolean retryContext = containsAny(request, Set.of("失败", "允许重试", "只重试", "重试受影响"))
                && containsAny(request, Set.of("任务", "图片", "上一张", "供应商", "视觉质检"));
        return (taskContext && containsAny(request, Set.of(
                "状态", "成功", "失败", "结果", "进行中", "生成", "查询")))
                || retryContext
                || containsAny(request, Set.of("真实失败状态", "读取失败状态"));
    }

    private static boolean isReviewRequest(String request) {
        return request != null && containsAny(request, Set.of(
                "评审", "评测", "打分", "评分", "评估", "评价", "审核", "审查",
                "不合格项", "指出问题", "哪里不满足", "优缺点", "严格检查", "严格评估"));
    }

    private static boolean hasMatchingSourceEvidence(
            List<ToolExecutionEvidence> evidence,
            LlmToolRoutePlanner.Plan routePlan
    ) {
        if (evidence == null || evidence.isEmpty()) return false;
        String source = normalizedUpper(routePlan == null ? "" : routePlan.source());
        Set<String> provedTools = evidence.stream().filter(value -> value != null)
                .filter(ToolExecutionEvidence::provesRetrieval)
                .map(ToolExecutionEvidence::toolName)
                .collect(java.util.stream.Collectors.toSet());
        boolean personal = !java.util.Collections.disjoint(provedTools, Set.of(
                "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items",
                "recommend_outfits_from_wardrobe", "show_current_recommended_wardrobe_items",
                "explain_current_outfit_sources", "review_current_outfits"));
        boolean external = !java.util.Collections.disjoint(provedTools, Set.of(
                "search_fashion_products", "find_external_outfits", "search_quoted_companions",
                "recommend_external_companion_garments", "compose_external_outfit_board",
                "search_temporary_garment_candidates"));
        boolean selectedOrComposedExternal = evidence.stream().anyMatch(value -> value != null
                && value.provesStateChange()
                && Set.of("select_temporary_garment_candidate", "compose_temporary_garment_outfit_board")
                .contains(value.toolName()));
        // This tool reads both the user's uploaded source version and the
        // selected external candidate version before it can report COMPOSED.
        boolean composedTemporaryWithExternal = evidence.stream().anyMatch(value -> value != null
                && value.provesStateChange()
                && "compose_temporary_garment_outfit_board".equals(value.toolName())
                && "COMPOSED".equals(value.state()));
        Set<String> selectedSources=evidence.stream().filter(value->value!=null&&"SOURCE_VERIFIED".equals(value.kind())&&value.count()>0
            &&Set.of("compose_retained_outfit","compose_quoted_outfit","search_quoted_companions","try_on_quoted_outfit","select_current_outfit","show_selected_outfit_board","virtual_try_on_selected_outfit").contains(value.toolName())&&routePlan!=null&&routePlan.selectedTools().contains(value.toolName()))
            .map(ToolExecutionEvidence::state).collect(java.util.stream.Collectors.toSet());
        personal|=selectedSources.contains("PERSONAL_WARDROBE");
        external|=selectedSources.contains("EXTERNAL_CANDIDATE");
        boolean publicReference = provedTools.contains("search_fashion_references")||selectedSources.contains("PUBLIC_REFERENCE");
        boolean crossSource = provedTools.contains("recommend_cross_source_companion");
        crossSource|=selectedSources.contains("TEMPORARY_IMAGE")&&external;
        return switch (source) {
            case "PERSONAL_WARDROBE" -> personal;
            case "EXTERNAL_CANDIDATE" -> external || selectedOrComposedExternal;
            case "PUBLIC_REFERENCE" -> publicReference;
            case "CROSS_SOURCE" -> crossSource || composedTemporaryWithExternal || (personal && external);
            default -> false;
        };
    }

    private static EnumSet<Requirement> observed(
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> evidence
    ) {
        EnumSet<Requirement> observed = EnumSet.noneOf(Requirement.class);
        if (hasImageArtifact(artifacts)) observed.add(Requirement.IMAGE_ATTACHED);
        if (evidence != null) {
            for (ToolExecutionEvidence value : evidence) {
                if (value == null) continue;
                if (value.provesTask()) observed.add(Requirement.TASK_PROVEN);
                if ("TASK_STATUS_READ".equals(value.kind())) observed.add(Requirement.TASK_PROVEN);
                if (value.provesRetrieval()) observed.add(Requirement.RETRIEVAL_COMPLETED);
                if (value.provesStateChange()) observed.add(Requirement.STATE_CHANGED);
                if (value.provesReview()) observed.add(Requirement.REVIEW_COMPLETED);
                if ("IMAGE_INSPECTED".equals(value.kind())
                        && Set.of("inspect_image", "analyze_image_garments", "analyze_wardrobe_photo")
                        .contains(value.toolName())
                        && "SUCCEEDED".equals(value.state()) && value.count() > 0) {
                    observed.add(Requirement.IMAGE_INSPECTED);
                }
            }
        }
        return observed;
    }

    private static boolean satisfies(
            Requirement required, EnumSet<Requirement> observed, boolean strictWardrobeTaskProof
    ) {
        if (observed.contains(required)) return true;
        return !strictWardrobeTaskProof
                && required == Requirement.TASK_PROVEN
                && observed.contains(Requirement.IMAGE_ATTACHED);
    }

    private static List<String> observedDetails(
            List<AiArtifact> artifacts,
            List<ToolExecutionEvidence> evidence
    ) {
        LinkedHashSet<String> details = new LinkedHashSet<>();
        long imageCount = artifacts == null ? 0 : artifacts.stream()
                .filter(FashionResponseEvidenceGuard::isRealImage).count();
        if (imageCount > 0) details.add("IMAGE_ATTACHED:" + imageCount);
        if (evidence != null) {
            for (ToolExecutionEvidence value : evidence) {
                if (value == null) continue;
                details.add(value.kind() + ":" + value.toolName() + ":" + value.state() + ":" + value.count());
            }
        }
        return List.copyOf(details);
    }

    private static String fallback(Set<Requirement> missing, String prompt) {
        if (missing.contains(Requirement.STATE_CHANGED)) {
            if (isWardrobeFinalConfirmationRequest(visibleRequest(prompt))) {
                return "我理解你是要把刚才识别出的衣服加入衣橱，但这轮还没有拿到可确认的真实入库回执。"
                        + "我会先重新核对图片和衣物草稿；如果目标不唯一，我会具体问你是哪一件，不会直接猜或假装已入库。";
            }
            return "这次没有成功选中新的衣服或方案。请再告诉我想选哪一套。";
        }
        if (missing.contains(Requirement.TASK_PROVEN)) {
            if (isImageTaskStatusQuestion(visibleRequest(prompt))) {
                return "这次还没有拿到真实的图片任务状态，请稍后再查询。";
            }
            return "这次没有成功提交图片处理，请稍后再试。";
        }
        if (missing.contains(Requirement.REVIEW_COMPLETED)) {
            return "这次没有拿到当前搭配的真实评审回执，我不会凭图片印象编造分数；请稍后再试。";
        }
        if (missing.contains(Requirement.IMAGE_INSPECTED)) {
            return "我这次还没有成功识别这张图片里的衣物，暂时不能确认识别结果。请重新发送图片后再试。";
        }
        if (missing.contains(Requirement.RETRIEVAL_COMPLETED)) {
            return "这次没能确认合适的真实衣服。你可以换个条件再试一次。";
        }
        if (missing.contains(Requirement.IMAGE_ATTACHED)) {
            if (missing.contains(Requirement.SOURCE_MATCHED)) {
                return "这次没有拿到可展示的真实搭配图片，来源校验或图片准备没有完成；我不会用原图或概念图冒充拼接结果。请重试，或重新上传单品图后再选。";
            }
            return "这次没有拿到可展示的真实图片，请稍后重试。";
        }
        if (missing.contains(Requirement.SOURCE_MATCHED)) {
            return "这次没有按你指定的来源完成检索。请明确按指定来源再试一次。";
        }
        return "这次没有拿到可发送的真实图片，请稍后再试。";
    }

    private static String repairInstruction(String prompt, Set<Requirement> missing) {
        return repairInstruction(prompt, missing, null);
    }

    private static String repairInstruction(
            String prompt, Set<Requirement> missing, LlmToolRoutePlanner.Plan routePlan
    ) {
        List<String> actions = new ArrayList<>();
        String request = normalized(prompt);
        if (missing.contains(Requirement.IMAGE_INSPECTED)) {
            if (routePlan != null && routePlan.selectedTools().contains("inspect_image")) {
                actions.add("调用 inspect_image 只读检查当前上传图片，一次性总结可见衣物类别、颜色、版型和不确定项；不得搜索、保存衣橱或生成图片");
            } else {
                actions.add("调用 analyze_image_garments 只读识别当前上传图片；不得搜索、保存衣橱或生成图片");
            }
        }
        if (missing.contains(Requirement.STATE_CHANGED)) {
            if (isWardrobeFinalConfirmationRequest(request)) {
                actions.add("先读取当前用户的待确认衣物候选；若当前图片尚未建立候选，先调用 analyze_wardrobe_photo，"
                        + "再按真实候选调用 submit_garment_cutout；只有 confirm_wardrobe_candidate 成功后才能说已加入衣橱，"
                        + "多个候选只追问颜色、类别或位置这一项必要信息");
            } else if (PREVIEW_SELECTION.matcher(request).find()) {
                actions.add("调用 select_wardrobe_preview_item，根据页码和格子位置锁定真实衣柜单品");
            } else {
                actions.add("调用 select_current_outfit 或与当前待选方案匹配的服务端选择工具");
            }
        }
        if (missing.contains(Requirement.RETRIEVAL_COMPLETED)) {
            actions.add("继续按本轮结构化 RoutePlan 的工具与来源完成真实检索；来源未指定时不得自行切换或默认个人衣橱");
        }
        if (missing.contains(Requirement.SOURCE_MATCHED)) {
            FashionSearchScope plannedScope = plannedScope(routePlan);
            if (plannedScope == FashionSearchScope.PUBLIC_REFERENCE) {
                actions.add("调用 search_fashion_references，且不要用个人衣橱结果冒充公共参考");
            } else if (plannedScope == FashionSearchScope.PERSONAL_WARDROBE) {
                actions.add("调用 search_wardrobe 或 recommend_outfits_from_wardrobe，且不要用公共参考冒充个人衣橱");
            } else if (plannedScope == FashionSearchScope.EXTERNAL_CANDIDATE) {
                actions.add("调用 find_external_outfits 或其他明确外部来源检索工具");
            } else {
                actions.add("RoutePlan 必须明确来源后才能修复来源不匹配；不得从用户原话猜测来源");
            }
        }
        if (missing.contains(Requirement.IMAGE_ATTACHED)) {
            actions.add("使用真实衣物展示或确定性拼图工具附加图片；除非用户明确要概念图，否则禁止 generate_image");
        }
        if (missing.contains(Requirement.TASK_PROVEN)) {
            if (isWardrobeMutationRequest(request)) {
                actions.add("调用 analyze_wardrobe_photo 检查当前图片，再按真实候选调用 submit_garment_cutout；"
                        + "只有真实工具返回成功后才能说已提交，最终入库必须等待用户确认");
            } else if (isConceptImageRequest(request)) {
                actions.add("调用 generate_image 并返回真实任务状态");
            } else {
                actions.add("调用与试穿、抠图或图片处理请求匹配的任务工具");
            }
        }
        if (missing.contains(Requirement.REVIEW_COMPLETED)) {
            actions.add("调用 review_current_outfits，读取当前已保存搭配及真实衣橱属性后再逐套评分");
        }
        return "[服务端证据修复轮]\n"
                + "上一轮没有完成用户请求所需的结构化证据。请继续完成原始任务，不要复述本说明，也不要声称未执行的动作。\n"
                + "必须完成：" + String.join("；", actions) + "。\n"
                + "如果工具返回无结果或失败，请如实说明工具结果，禁止编造衣服、图片、任务或选择状态。";
    }

    private static FashionSearchScope plannedScope(LlmToolRoutePlanner.Plan routePlan) {
        if (routePlan == null || routePlan.source() == null || routePlan.source().isBlank()) {
            return null;
        }
        return FashionSearchScope.parse(routePlan.source());
    }

    private static boolean hasImageArtifact(List<AiArtifact> artifacts) {
        return artifacts != null && artifacts.stream().anyMatch(FashionResponseEvidenceGuard::isRealImage);
    }

    private static boolean hasTaskCreatedEvidence(List<ToolExecutionEvidence> evidence) {
        return evidence != null && evidence.stream().anyMatch(value -> value != null && value.provesTask());
    }

    private static boolean isConceptImageRequest(String request) {
        return request != null && containsAny(request, Set.of(
                "概念图", "概念穿搭", "示意图", "灵感图", "插画", "不用真实衣服",
                "不使用我的衣柜", "不用我的衣柜", "不使用衣柜", "不用衣柜"));
    }

    private static boolean isWardrobeMutationRequest(String request) {
        return request != null
                && containsAny(request, Set.of("衣橱", "衣柜", "橱窗"))
                && containsAny(request, Set.of("加入", "添加", "保存", "存入", "放入", "放进", "提取", "抠图"));
    }

    private static boolean isWardrobeFinalConfirmationRequest(String request) {
        return isWardrobeMutationRequest(request)
                && containsAny(request, Set.of("确认", "同意", "就这件", "就这个", "满意", "直接加入"));
    }

    private static boolean isTruthfulPendingWardrobeReply(String answer) {
        // A status tool may return only the persisted lifecycle state (for
        // example “任务已排队” or “图片正在后台生成”) without repeating the
        // word “草稿”. With a real TASK_CREATED receipt, those states are
        // equally truthful intermediate results and must reach the user instead
        // of being replaced by the generic “no入库回执” fallback.
        return containsAny(answer, Set.of("草稿", "等待确认", "尚未加入", "还没有加入", "未入库", "需要确认",
                "任务已排队", "图片正在后台生成", "正在后台生成", "图片正在生成", "后台处理中"))
                && !containsAny(answer, Set.of("已加入衣橱", "已经加入衣橱", "已成功入库", "已经入库"));
    }

    private static boolean isHonestImageExtractionNoHit(
            String request, String answer, List<ToolExecutionEvidence> evidence
    ) {
        boolean extraction = request != null && containsAny(request, Set.of(
                "提取", "抠图", "抠出", "加入个人橱窗", "加入衣柜", "加入衣橱"));
        boolean honest = containsAny(answer, Set.of(
                "没有识别", "无法识别", "未能识别", "没有可靠", "无法可靠", "补拍",
                "重新拍", "提供清晰", "轮廓", "没有可提取"));
        boolean inspected = evidence != null && evidence.stream().anyMatch(value -> value != null
                && "IMAGE_INSPECTED".equals(value.kind())
                && "analyze_wardrobe_photo".equals(value.toolName()));
        return extraction && honest && inspected;
    }

    private static boolean isInspectedImageExtractionWithoutTask(
            String request, List<ToolExecutionEvidence> evidence
    ) {
        boolean extraction = request != null && containsAny(request, Set.of(
                "提取", "抠图", "抠出", "加入个人橱窗", "加入衣柜", "加入衣橱"));
        boolean inspected = evidence != null && evidence.stream().anyMatch(value -> value != null
                && "IMAGE_INSPECTED".equals(value.kind())
                && ("analyze_wardrobe_photo".equals(value.toolName())
                || "inspect_image".equals(value.toolName())));
        return extraction && inspected;
    }

    private static boolean isHonestZeroHitResponse(
            String answer, List<ToolExecutionEvidence> evidence
    ) {
        boolean zeroHitRetrieval = evidence != null && evidence.stream()
                .anyMatch(value -> value != null && value.provesRetrieval() && value.count() == 0);
        return zeroHitRetrieval && containsAny(answer, HONEST_NO_RESULT_CLAIMS);
    }

    private static boolean isRealImage(AiArtifact artifact) {
        return artifact != null && artifact.type() == AiArtifact.Type.IMAGE
                && artifact.bytes() != null && artifact.bytes().length > 0;
    }

    private static boolean containsAny(String value, Set<String> markers) {
        String normalized = normalized(value);
        return markers.stream().map(FashionResponseEvidenceGuard::normalized).anyMatch(normalized::contains);
    }

    private static String normalized(String value) {
        return clean(value).toLowerCase(Locale.ROOT);
    }

    private static String normalizedUpper(String value) {
        return clean(value).toUpperCase(Locale.ROOT);
    }

    private static String visibleRequest(String prompt) {
        String request = normalized(prompt);
        int marker = request.indexOf("\n[内部");
        return marker < 0 ? request : request.substring(0, marker);
    }

    private static String clean(String value) {
        if (value == null) return "";
        return value.replace('\u0000', ' ')
                .replaceAll("[\\t ]{2,}", " ")
                .replaceAll("\\R{3,}", "\n\n")
                .strip();
    }

    public enum Decision {
        ALLOW,
        SANITIZED_LINKS,
        SANITIZED_RESPONSE,
        REPAIR_REQUIRED
    }

    public enum Requirement {
        RETRIEVAL_COMPLETED,
        SOURCE_MATCHED,
        STATE_CHANGED,
        TASK_PROVEN,
        IMAGE_ATTACHED,
        IMAGE_INSPECTED,
        REVIEW_COMPLETED
    }

    public record Evaluation(
            String text,
            Decision decision,
            Set<Requirement> requiredEvidence,
            Set<Requirement> missingEvidence,
            List<String> observedEvidence,
            boolean answerRewritten,
            String fallbackText,
            String repairInstruction
    ) {
        public Evaluation {
            text = clean(text);
            requiredEvidence = requiredEvidence == null ? Set.of() : Set.copyOf(requiredEvidence);
            missingEvidence = missingEvidence == null ? Set.of() : Set.copyOf(missingEvidence);
            observedEvidence = observedEvidence == null ? List.of() : List.copyOf(observedEvidence);
            fallbackText = clean(fallbackText);
            repairInstruction = clean(repairInstruction);
        }

        public boolean requiresRepair() {
            return decision == Decision.REPAIR_REQUIRED;
        }
    }
}
