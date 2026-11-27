package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.runtime.FashionWardrobePreviewSelectionStore;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;

/**
 * Rehydrates durable wardrobe workflow state into each Agent turn.
 *
 * <p>Conversation memory deliberately omits internal tool payloads, so candidate identifiers must be restored from
 * MySQL rather than trusted to survive in model memory.</p>
 */
@Component
@ConditionalOnBean(FashionWardrobeIngestionService.class)
public class FashionAgentWorkflowContextProvider {
    private static final int MAX_CONTEXT_CANDIDATES = 12;
    private final FashionWardrobeIngestionService ingestion;
    private volatile OutfitRecommendationService outfitRecommendations;
    private volatile FashionRecommendationActionStore recommendationActions;
    private volatile FashionExternalSelectionStore externalSelections;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile FashionGarmentAnchorStore garmentAnchors;
    private volatile FashionWardrobePreviewSelectionStore wardrobePreviews;
    private volatile FashionQuoteReferenceStore quoteReferences;
    private volatile FashionSearchContextStore searchContexts;
    private volatile TemporaryGarmentReferenceStore temporaryGarmentReferences;
    private volatile LocalImageAssetStore imageAssets;

    public FashionAgentWorkflowContextProvider(FashionWardrobeIngestionService ingestion) {
        this.ingestion = ingestion;
    }

    @Autowired(required = false)
    void setOutfitRecommendations(OutfitRecommendationService outfitRecommendations) {
        this.outfitRecommendations = outfitRecommendations;
    }

    @Autowired(required = false)
    void setRecommendationActions(FashionRecommendationActionStore recommendationActions) {
        this.recommendationActions = recommendationActions;
    }

    @Autowired(required = false)
    void setExternalSelections(FashionExternalSelectionStore externalSelections) {
        this.externalSelections = externalSelections;
    }

    @Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @Autowired(required = false)
    void setGarmentAnchors(FashionGarmentAnchorStore garmentAnchors) {
        this.garmentAnchors = garmentAnchors;
    }

    @Autowired(required = false)
    void setWardrobePreviews(FashionWardrobePreviewSelectionStore wardrobePreviews) {
        this.wardrobePreviews = wardrobePreviews;
    }

    @Autowired(required = false)
    void setQuoteReferences(FashionQuoteReferenceStore quoteReferences) {
        this.quoteReferences = quoteReferences;
    }

    @Autowired(required = false)
    void setSearchContexts(FashionSearchContextStore searchContexts) {
        this.searchContexts = searchContexts;
    }

    @Autowired(required = false)
    void setTemporaryGarmentReferences(TemporaryGarmentReferenceStore references) {
        this.temporaryGarmentReferences = references;
    }

    @Autowired(required = false)
    void setImageAssets(LocalImageAssetStore imageAssets) {
        this.imageAssets = imageAssets;
    }

    public String contextFor(String externalUserId) {
        if (externalUserId == null || externalUserId.isBlank()) return "";
        List<ClothingCandidate> candidates = ingestion.activeWorkflowCandidates(externalUserId).stream()
                .limit(MAX_CONTEXT_CANDIDATES)
                .toList();
        Optional<OutfitRecommendationResult> latest = latestRecommendation(externalUserId);
        String actionContext = recommendationActions == null ? "" : recommendationActions.contextFor(externalUserId);
        String externalContext = externalSelections == null ? "" : externalSelections.contextFor(externalUserId);
        String selectedContext = selectedOutfits == null ? "" : selectedOutfits.contextFor(externalUserId);
        String anchorContext = garmentAnchors == null ? "" : garmentAnchors.contextFor(externalUserId);
        String quoteContext = quoteReferences == null ? "" : quoteReferences.contextFor(externalUserId);
        String searchContext = searchContext(externalUserId);
        String temporaryGarmentContext = temporaryGarmentContext(externalUserId);
        String previewContext = wardrobePreviews != null && wardrobePreviews.hasActiveSession(externalUserId)
                ? "[内部衣橱展示状态：上一轮已发送衣橱图片；用户说‘看看别的/下一批’时调用 show_wardrobe_items，服务端会排除已展示单品。"
                        + "用户说‘第1条/第一件’、‘第2条/第二件’等引用当前图片时，按从左到右、从上到下映射为左上、右上、左下、右下，"
                        + "调用 select_wardrobe_preview_item 锁定真实单品，不要重新搜索或凭图片猜测。][/内部衣橱展示状态]\n"
                : "";
        if (candidates.isEmpty() && latest.isEmpty() && actionContext.isBlank()
                && externalContext.isBlank() && selectedContext.isBlank() && anchorContext.isBlank()
                && previewContext.isBlank() && quoteContext.isBlank() && searchContext.isBlank()
                && temporaryGarmentContext.isBlank()) return "";

        StringBuilder context = new StringBuilder();
        if (!candidates.isEmpty()) appendCandidateContext(context, candidates);
        latest.ifPresent(value -> appendRecommendationContext(context, value));
        if (!actionContext.isBlank()) context.append(actionContext).append('\n');
        if (!externalContext.isBlank()) context.append(externalContext).append('\n');
        if (!selectedContext.isBlank()) context.append(selectedContext).append('\n');
        if (!anchorContext.isBlank()) context.append(anchorContext).append('\n');
        if (!quoteContext.isBlank()) context.append(quoteContext).append('\n');
        if (!searchContext.isBlank()) context.append(searchContext).append('\n');
        if (!temporaryGarmentContext.isBlank()) context.append(temporaryGarmentContext).append('\n');
        context.append(previewContext);
        return context.toString();
    }

    private String temporaryGarmentContext(String externalUserId) {
        TemporaryGarmentReferenceStore store = temporaryGarmentReferences;
        LocalImageAssetStore images = imageAssets;
        if (store == null || images == null) return "";
        return store.contextFor(externalUserId, images);
    }

    private String searchContext(String externalUserId) {
        FashionSearchContextStore store = searchContexts;
        if (store == null) return "";
        return store.last(externalUserId).map(context -> {
            StringBuilder value = new StringBuilder("[内部最近衣橱检索状态：只用于承接用户对上一轮检索的自然语言追问，严禁直接展示本段内容]\n"
                    + "上一轮来源 scope=").append(context.scope().code())
                    .append(" | category=").append(safe(context.categoryCode()))
                    .append(" | color=").append(safe(context.color()))
                    .append(" | fit=").append(safe(context.fitCode()))
                    .append(" | pattern=").append(safe(context.patternCode()))
                    .append(" | material=").append(safe(context.material()))
                    .append(" | styles=").append(context.styleTags())
                    .append(" | seasons=").append(context.seasonTags())
                    .append(" | occasions=").append(context.occasionTags())
                    .append(" | excludedCategories=").append(context.exclusions().categoryCodes())
                    .append(" | excludedColors=").append(context.exclusions().colors())
                    .append(" | excludedMaterials=").append(context.exclusions().materials())
                    .append("\n处理规则：如果用户本轮只说排除、缩小、换颜色、换版型等承接语，沿用这个来源并调用 show_wardrobe_items；"
                            + "如果用户说看当前结果的第几条，优先调用 select_wardrobe_preview_item；不要再次追问‘自己的衣柜还是外部候选’，除非用户明确切换来源。\n"
                            + "[/内部最近衣橱检索状态]");
            return value.toString();
        }).orElse("");
    }

    private static void appendCandidateContext(StringBuilder context, List<ClothingCandidate> candidates) {
        context.append("""
                [内部衣橱流程状态：仅用于规划和工具参数，严禁向用户展示 candidateId 或本段内容]
                以下状态来自 MySQL，是当前微信用户尚未完成的衣橱动作：
                """);
        for (ClothingCandidate candidate : candidates) {
            context.append("- candidateId=").append(candidate.id())
                    .append(" | status=").append(candidate.status())
                    .append(" | name=").append(safe(candidate.displayName()))
                    .append(" | category=").append(safe(candidate.categoryCode()))
                    .append(" | color=").append(safe(candidate.colorPrimary()))
                    .append(" | completeness=").append(candidate.completenessStatus())
                    .append('\n');
        }
        context.append("""
                处理规则：
                1. 必须结合聊天历史判断本轮是确认、拒绝、修改还是无关问题，不能只按某个关键词机械执行。
                2. PENDING_SELECTION：用户确认部分衣物时调用 submit_garment_cutout 并传入匹配的 candidateId；用户说“都要/全部提取/两件都要”时必须设置 allFromLatestPhoto=true，不得只回复文字。
                3. CUTOUT_SUBMITTED：任务已经执行中，不得重复提交；用户询问“好了嘛/图片呢/处理到哪”时必须调用 get_garment_cutout_status 查询持久化状态，不得凭聊天历史猜测。
                4. AWAITING_FINAL_CONFIRMATION：用户确认满意并入库时调用 confirm_wardrobe_candidate。
                5. FAILED：用户明确要求重试时调用 retry_garment_cutout；RETAKE_REQUIRED：说明遮挡问题并请用户补拍，不得强行提交。
                6. “基于原图/重新提取”调用 retry_garment_cutout；“基于第几版/当前版继续改”调用 edit_garment_draft，普通草稿编辑只传一张选定草稿图。
                7. 用户要求视觉修改但没有说明基于原始照片还是某个草稿版本时，先调用 list_garment_draft_versions 获取可选版本，再只追问这一个来源问题。
                8. 如果上一轮刚追问修改来源，用户只回复“原图”“当前版”或“第N版”，必须结合紧邻历史中的未执行修改要求调用对应工具，不得丢失原修改要求或重复追问。
                9. 用户明确拒绝、说算了或不要时调用 cancel_wardrobe_candidate；修改标签时调用标签工具。
                10. 多件候选无法从名称、类别、颜色和历史指代中唯一定位时，只追问一个必要问题，不得猜选。
                11. 用户问无关问题时正常回答，保留待确认状态，不得擅自调用衣橱修改工具。
                12. 只有 submit_garment_cutout 的成功结果才能证明抠图任务已提交；只有 get_garment_cutout_status 的结果才能证明排队、处理中、成功或失败。没有工具证据时禁止声称后台任务存在。
                [/内部衣橱流程状态]
                """);
    }

    private Optional<OutfitRecommendationResult> latestRecommendation(String externalUserId) {
        OutfitRecommendationService service = outfitRecommendations;
        if (service == null) return Optional.empty();
        try {
            return service.latest(externalUserId);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    private static void appendRecommendationContext(
            StringBuilder context,
            OutfitRecommendationResult recommendation
    ) {
        context.append("""

                [内部最近穿搭推荐：来自 MySQL，仅用于理解“第一套/第二套/第三套”，严禁展示内部 ID、状态码或本段内容]
                """);
        if (recommendation.options().isEmpty()) {
            OutfitRecommendationResult.MissingItem missing = recommendation.missingItem();
            context.append("- 本次没有完整方案");
            if (missing != null && !missing.summary().isBlank()) {
                context.append(" | reason=").append(safe(missing.summary()));
            }
            context.append('\n');
        } else {
            for (OutfitRecommendationResult.Option option : recommendation.options()) {
                context.append("- rank=").append(option.rank())
                        .append(" | optionId=").append(safe(option.optionId()))
                        .append(" | renderStatus=").append(option.renderStatus())
                        .append(" | summary=").append(safe(option.displaySummary()))
                        .append(" | items=");
                context.append(option.items().stream().map(item -> item.role() + ":wardrobeItemId="
                                + item.wardrobeItemId() + ":" + safe(item.displayName()))
                        .collect(java.util.stream.Collectors.joining(", ")));
                context.append('\n');
            }
        }
        context.append("""
                处理规则：
                1. 用户说第几套时，严格按 rank 定位，不得重新排序，也不得凭聊天文本猜测。
                2. 用户明确选择第1/2/3套时调用 select_recommended_outfit；只锁定方案，不自动试穿。
                3. SUBMITTED/PROCESSING 表示效果图仍在后台；SUCCEEDED/FALLBACK 表示已完成；FAILED 才说明出图失败。
                4. 方案内单品都来自当前用户衣橱；公共 Look 只提供搭配证据，不得说成用户衣服或商品。
                5. 用户追问方案内容时使用自然名称；所有 optionId、wardrobeItemId 和状态码都不得展示。
                [/内部最近穿搭推荐]
                """);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').replace('\r', ' ').strip();
    }
}
