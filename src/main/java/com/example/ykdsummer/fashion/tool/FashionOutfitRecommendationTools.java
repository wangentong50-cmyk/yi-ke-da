package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.OutfitRecommendationService;
import com.example.ykdsummer.fashion.application.FashionRecommendationActionStore;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.config.OutfitRecommendationProperties;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationRequest;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationConstraints;
import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.OutfitRenderStatus;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import com.example.ykdsummer.weather.WeatherObservationStore;

/** One Agent boundary for the complete evidence-based wardrobe recommendation pipeline. */
@Component
@ConditionalOnBean(OutfitRecommendationService.class)
public class FashionOutfitRecommendationTools implements AiTool {
    private final OutfitRecommendationService recommendations;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private final FashionRecommendationActionStore actions;
    private volatile LocalImageAssetStore imageStore;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile WeatherObservationStore weatherObservations;
    private volatile FashionSelectedOutfitService boards;
    private volatile OutfitRecommendationRepository recommendationRepository;
    private volatile OutfitRecommendationProperties recommendationProperties;
    private volatile FashionQuoteReferenceStore quoteReferences;

    public FashionOutfitRecommendationTools(
            OutfitRecommendationService recommendations,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this(recommendations, artifacts, trace, FashionRecommendationActionStore.disabled());
    }

    @Autowired
    public FashionOutfitRecommendationTools(
            OutfitRecommendationService recommendations,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace,
            FashionRecommendationActionStore actions
    ) {
        this.recommendations = recommendations;
        this.artifacts = artifacts;
        this.trace = trace;
        this.actions = actions == null ? FashionRecommendationActionStore.disabled() : actions;
    }

    @Autowired(required = false)
    void setImageStore(LocalImageAssetStore imageStore) {
        this.imageStore = imageStore;
    }

    @Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @Autowired(required = false)
    void setWeatherObservations(WeatherObservationStore weatherObservations) {
        this.weatherObservations = weatherObservations;
    }

    @Autowired(required = false)
    void setBoards(FashionSelectedOutfitService boards) {
        this.boards = boards;
    }

    @Autowired(required = false)
    void setRecommendationRepository(OutfitRecommendationRepository recommendationRepository) {
        this.recommendationRepository = recommendationRepository;
    }

    @Autowired(required = false)
    void setRecommendationProperties(OutfitRecommendationProperties recommendationProperties) {
        this.recommendationProperties = recommendationProperties;
    }

    @Autowired(required = false)
    void setQuoteReferences(FashionQuoteReferenceStore quoteReferences) {
        this.quoteReferences = quoteReferences;
    }

    @Tool(name = "recommend_outfits_from_wardrobe", description = "用户要求用自己的衣橱生成整套穿搭时调用。"
            + "如果用户已经选中一件衣服，调用前先用 search_wardrobe 定位内部 wardrobeItemId；"
            + "如果用户只描述场景而没有指定单品，将 wardrobeItemId 留空，服务端会从整个衣橱挑选。"
            + "用户在旧推荐之后新增或改变了出游、通勤、约会、季节、天气、城市等条件时也必须重新调用本工具，"
            + "不能直接从旧方案里凭文字挑一套。"
            + "工具会在服务端完成公共单品语义召回、博主 Look 证据反查、个人衣橱匹配、确定性评分、去重和后台效果图任务。"
            + "公共 Look 只作为搭配证据，返回的每件衣服都必须来自当前用户衣橱。不得用本工具推荐商品或编造缺失衣物。")
    public String recommendOutfits(
            @ToolParam(required = false, description = "可选：由个人衣橱查询结果得到的内部 wardrobeItemId；不得向用户展示。留空表示从整个衣橱推荐。")
            Long wardrobeItemId,
            @ToolParam(required = false, description = "用户明确的场景，例如 通勤、面试、约会；可为空。")
            List<String> occasionTags,
            @ToolParam(required = false, description = "明确季节，例如 夏季、春秋；有天气时可为空。")
            List<String> seasonTags,
            @ToolParam(required = false, description = "天气工具返回的简短事实，例如 武汉，30°C，有雨；不得自行编造。")
            String weatherSummary,
            @ToolParam(required = false, description = "用户明确要求的风格，例如 简约、休闲；可为空。")
            List<String> styleTags,
            @ToolParam(required = false, description = "目标时间的自然描述，例如 明天上午；可为空。")
            String targetTime,
            @ToolParam(required = false, description = "返回套数，默认 3，最多 10；用户明确指定时按指定数量返回，库存不足则返回实际数量。")
            Integer limit
    ) {
        var routePlan = AgentSessionContext.currentRoutePlan();
        if (routePlan != null && "EXTERNAL_CANDIDATE".equalsIgnoreCase(routePlan.source())) {
            String result = "你明确要找外部候选衣服，本轮不会查询个人衣柜。请改用外部候选搭配工具。";
            trace.toolResult("recommend_outfits_from_wardrobe", "SOURCE_BOUNDARY_REJECTED_EXTERNAL_REQUEST");
            return result;
        }
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能读取个人衣橱并生成搭配。";
        FashionQuoteReferenceStore pendingQuote = quoteReferences;
        boolean identifiedWardrobeReference = AgentSessionContext.currentRoutePlan() != null
                && AgentSessionContext.currentRoutePlan().references().stream()
                .anyMatch(reference -> Set.of("WARDROBE_ITEM", "CANDIDATE").contains(
                        reference.type().toUpperCase(java.util.Locale.ROOT)));
        if (pendingQuote != null && pendingQuote.isBlocked(userId)
                && ((wardrobeItemId != null && wardrobeItemId > 0) || identifiedWardrobeReference)) {
            trace.toolResult("recommend_outfits_from_wardrobe", "QUOTE_IDENTITY_REQUIRED");
            return pendingQuote.userMessage(userId);
        }
        int bounded = FashionRequestedResultCount.capReplacement(
                FashionRoutePlanSemantics.requestsReplacement(routePlan), limit,
                FashionRequestedResultCount.DEFAULT_LIMIT,
                FashionRequestedResultCount.MAX_LIMIT,
                selectedOutfits == null ? 0 : selectedOutfits.currentOptionCount(userId));
        Long resolvedWardrobeItemId = wardrobeItemId != null && wardrobeItemId > 0 ? wardrobeItemId : null;
        boolean replacement = FashionRoutePlanSemantics.requestsReplacement(routePlan);
        Set<String> exclusions = replacement && selectedOutfits != null
                ? selectedOutfits.currentPersonalOutfitKeys(userId) : Set.of();
        trace.toolCall("recommend_outfits_from_wardrobe",
                "wardrobeItem=" + (resolvedWardrobeItemId == null ? "WHOLE_WARDROBE" : resolvedWardrobeItemId)
                        + ", limit=" + bounded + ", excluded=" + exclusions.size());
        try {
            OutfitRecommendationConstraints inheritedConstraints = inheritedConstraints(
                    AgentSessionContext.currentPolicyRequest());
            OutfitRecommendationRequest request = new OutfitRecommendationRequest(
                    userId, resolvedWardrobeItemId == null ? 0L : resolvedWardrobeItemId,
                    occasionTags, seasonTags, trustedWeather(userId, weatherSummary),
                    styleTags, targetTime, bounded, inheritedConstraints);
            OutfitRecommendationResult result = exclusions.isEmpty()
                    ? recommendations.recommend(request) : recommendations.recommend(request, exclusions);
            actions.open(userId, result);
            List<FashionSelectedOutfitStore.Option> unifiedOptions = unifiedOptions(userId, result);
            openUnifiedSelection(userId, result, unifiedOptions);
            // Put per-outfit boards into the reply inbox before optional
            // single-garment evidence. iLink has a practical burst limit for
            // consecutive image messages; with a large wardrobe result,
            // sending all item photos first can cause every useful board to be
            // rejected by the transport. Boards are the primary result.
            BoardDelivery delivery = syncBoards(userId, result, unifiedOptions);
            int itemImages = attachPinnedPersonalItemImages(userId, result);
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "recommend_outfits_from_wardrobe", "SEMANTIC_VECTOR_AND_RERANK", result.options().size()));
            if (!result.options().isEmpty() && !delivery.synchronous()) {
                artifacts.recordEvidence(ToolExecutionEvidence.taskCreated(
                        "recommend_outfits_from_wardrobe", "SUBMITTED", result.options().size()));
            }
            String response = describe(result, delivery, itemImages, bounded);
            trace.toolResult("recommend_outfits_from_wardrobe", response);
            return response;
        } catch (IllegalArgumentException failure) {
            trace.toolFailure("recommend_outfits_from_wardrobe", failure);
            return wardrobeItemId == null
                    ? "当前衣橱没有足够的可用图片，暂时无法生成完整搭配。"
                    : "没有找到这件已入库且带有可用图片的个人衣服，请重新确认你指的是哪一件。";
        } catch (RuntimeException failure) {
            trace.toolFailure("recommend_outfits_from_wardrobe", failure);
            return "穿搭推荐服务暂时不可用，没有创建虚假的推荐结果，请稍后再试。";
        }
    }

    private static OutfitRecommendationConstraints inheritedConstraints(String policyRequest) {
        if (policyRequest == null || policyRequest.isBlank()) {
            return OutfitRecommendationConstraints.empty();
        }
        Set<String> topColors = new LinkedHashSet<>();
        String marker = "excludeTopColors=";
        int start = policyRequest.indexOf(marker);
        if (start >= 0) {
            int end = policyRequest.indexOf('；', start + marker.length());
            if (end < 0) end = policyRequest.indexOf(']', start + marker.length());
            if (end < 0) end = policyRequest.length();
            for (String value : policyRequest.substring(start + marker.length(), end).split(",")) {
                if (!value.isBlank()) topColors.add(value.strip());
            }
        }
        return new OutfitRecommendationConstraints(topColors, Set.of(), Set.of());
    }

    @Tool(name = "get_outfit_recommendation_status", description =
            "用户追问最近衣橱搭配的‘图片呢、看看效果、生成好了吗、还在生成吗、再发一次’时必须调用。"
            + "本工具只读取 MySQL 中最近一次真实推荐及拼图状态，不根据聊天文字猜测。"
            + "已完成时会把对应真实衣橱单品拼接图重新附到本轮回复；处理中或失败时返回真实状态。"
            + "不得用 generate_image 代替本工具，也不得在未调用本工具时声称搭配图正在生成或已经完成。")
    public String getOutfitRecommendationStatus() {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能查询最近的搭配图片。";
        trace.toolCall("get_outfit_recommendation_status", "latest=true");
        try {
            Optional<OutfitRecommendationResult> latest = recommendations.latest(userId);
            if (latest.isEmpty() || latest.orElseThrow().options().isEmpty()) {
                String result = "当前没有可查询的真实衣橱搭配方案。请先让我根据你的衣橱生成推荐。";
                trace.toolResult("get_outfit_recommendation_status", result);
                return result;
            }
            List<OutfitRecommendationResult.Option> options = latest.orElseThrow().options();
            int completed = 0;
            int attached = 0;
            int processing = 0;
            int failed = 0;
            LocalImageAssetStore store = imageStore;
            for (OutfitRecommendationResult.Option option : options) {
                if (option.renderStatus() == OutfitRenderStatus.SUCCEEDED
                        || option.renderStatus() == OutfitRenderStatus.FALLBACK) {
                    completed++;
                    if (store != null && !option.outputAssetId().isBlank() && option.outputAssetVersion() > 0) {
                        Optional<LocalImageAssetStore.StoredImage> image =
                                store.find(userId, option.outputAssetId(), option.outputAssetVersion());
                        if (image.isPresent()) {
                            byte[] bytes = store.readBytes(image.orElseThrow());
                            artifacts.add(AiArtifact.selectableImage(bytes,
                                    "个人衣橱真实单品拼接第" + option.rank() + "套",
                                    option.outputAssetId(), option.outputAssetVersion(), option.rank(),
                                    AiArtifact.SelectionAction.personalOutfit(
                                            latest.orElseThrow().recommendationId(), option.optionId())));
                            attached++;
                        }
                    }
                } else if (option.renderStatus() == OutfitRenderStatus.SUBMITTED
                        || option.renderStatus() == OutfitRenderStatus.PROCESSING) {
                    processing++;
                } else if (option.renderStatus() == OutfitRenderStatus.FAILED) {
                    failed++;
                }
            }
            artifacts.recordEvidence(ToolExecutionEvidence.taskStatusRead(
                    "get_outfit_recommendation_status", statusSummary(options), options.size()));
            String result = describeStatus(options, completed, attached, processing, failed);
            trace.toolResult("get_outfit_recommendation_status", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("get_outfit_recommendation_status", failure);
            return "最近搭配图片的真实状态暂时读取失败，我不会根据聊天记录猜测，请稍后再试。";
        }
    }

    @Tool(name = "explain_current_outfit_sources", description =
            "当用户追问刚才、当前或第几套推荐里的上衣/裤子/下装来自个人衣柜还是外部候选时必须调用。"
            + "本工具只读取服务端已经展示过的真实方案及固定单品身份，不重新搜索衣柜或外部候选，不改变方案。"
            + "不得用 show_wardrobe_items、search_wardrobe 或 search_fashion_products 猜测上一轮衣服来源。")
    public String explainCurrentOutfitSources(
            @ToolParam(required = false, description = "可选方案序号；留空时优先说明已选方案，否则说明当前全部方案。")
            Integer optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能核对刚才方案的衣服来源。";
        trace.toolCall("explain_current_outfit_sources",
                optionRank == null ? "rank=current" : "rank=" + optionRank);
        try {
            FashionSelectedOutfitStore unified = selectedOutfits;
            FashionSelectedOutfitStore.Recommendation current = unified == null
                    ? null : unified.current(userId).orElse(null);
            if (current != null) {
                List<FashionSelectedOutfitStore.Option> options = sourceOptions(current, optionRank);
                if (options.isEmpty()) return sourceOptionMissing(optionRank);
                artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                        "explain_current_outfit_sources", "CURRENT_RECOMMENDATION_STATE", options.size()));
                String result = describeUnifiedSources(options);
                trace.toolResult("explain_current_outfit_sources", result);
                return result;
            }

            Optional<OutfitRecommendationResult> latest = recommendations.latest(userId);
            if (latest.isEmpty() || latest.orElseThrow().options().isEmpty()) {
                String result = "当前没有可核对来源的真实穿搭方案，请先让我完成一次个人或外部推荐。";
                trace.toolResult("explain_current_outfit_sources", result);
                return result;
            }
            List<OutfitRecommendationResult.Option> options = latest.orElseThrow().options().stream()
                    .filter(option -> optionRank == null || option.rank() == optionRank)
                    .toList();
            if (options.isEmpty()) return sourceOptionMissing(optionRank);
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "explain_current_outfit_sources", "DURABLE_PERSONAL_RECOMMENDATION", options.size()));
            String result = describeDurablePersonalSources(options);
            trace.toolResult("explain_current_outfit_sources", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("explain_current_outfit_sources", failure);
            return "刚才方案的真实来源暂时读取失败，我不会通过重新搜索或猜测来回答。";
        }
    }

    @Tool(name = "show_current_recommended_wardrobe_items", description =
            "当用户要求查看刚才推荐的那套、对应的上衣和裤子、推荐衣服原图或确认推荐衣服是否在自己衣柜时调用。"
            + "只读取服务端最近一次已保存的真实推荐快照，不重新搜索、不按文字猜测，也不能用公共搭配图替代个人衣柜单品。"
            + "会直接发送推荐结果中固定的真实个人衣柜单品图片；用户说第几套时只展示该套。")
    public String showCurrentRecommendedWardrobeItems(
            @ToolParam(required = false, description = "可选方案序号；留空时展示当前选中方案，否则展示最近一次推荐的全部方案。")
            Integer optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能查看最近推荐的衣柜单品。";
        trace.toolCall("show_current_recommended_wardrobe_items",
                optionRank == null ? "rank=current" : "rank=" + optionRank);
        try {
            FashionSelectedOutfitStore unified = selectedOutfits;
            FashionSelectedOutfitStore.Recommendation current = unified == null
                    ? null : unified.current(userId).orElse(null);
            int records = 0;
            int attached = 0;
            String summary;
            if (current != null) {
                List<FashionSelectedOutfitStore.Option> options = sourceOptions(current, optionRank);
                if (options.isEmpty()) return sourceOptionMissing(optionRank);
                for (FashionSelectedOutfitStore.Option option : options) {
                    for (FashionSelectedOutfitStore.Garment garment : option.garments()) {
                        if (!"PERSONAL_WARDROBE".equalsIgnoreCase(garment.scope())
                                || garment.wardrobeItemId() <= 0) continue;
                        records++;
                        if (attachPinnedImage(userId, option.rank(), garment.role(), garment.displayName(),
                                garment.assetId(), garment.assetVersion())) attached++;
                    }
                }
                summary = currentItemSummary(options);
            } else {
                Optional<OutfitRecommendationResult> latest = recommendations.latest(userId);
                if (latest.isEmpty() || latest.orElseThrow().options().isEmpty()) {
                    String result = "当前没有可查看的最近衣柜推荐，请先让我根据你的衣柜生成一套搭配。";
                    trace.toolResult("show_current_recommended_wardrobe_items", result);
                    return result;
                }
                List<OutfitRecommendationResult.Option> options = latest.orElseThrow().options().stream()
                        .filter(option -> optionRank == null || option.rank() == optionRank).toList();
                if (options.isEmpty()) return sourceOptionMissing(optionRank);
                for (OutfitRecommendationResult.Option option : options) {
                    for (OutfitRecommendationResult.Item item : option.items()) {
                        records++;
                        if (attachPinnedImage(userId, option.rank(), item.role(), item.displayName(),
                                item.sourceAssetId(), item.sourceAssetVersion())) attached++;
                    }
                }
                summary = durableItemSummary(options);
            }
            if (records == 0) {
                String result = "最近推荐没有可核验的个人衣柜单品记录，我不会用其他衣服补充。";
                trace.toolResult("show_current_recommended_wardrobe_items", result);
                return result;
            }
            String result = "已按最近一次推荐的真实衣柜记录核对：" + summary + "。"
                    + (attached == records
                    ? "对应的真实单品图片也已经发给你了。"
                    : "其中只有 " + attached + "/" + records + " 件图片当前可读取，缺失部分没有用其他衣服替代。")
                    + "这些单品都来自个人衣柜，不是公共搭配参考图。";
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "show_current_recommended_wardrobe_items", "PINNED_RECOMMENDATION_ITEMS", records));
            trace.toolResult("show_current_recommended_wardrobe_items", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("show_current_recommended_wardrobe_items", failure);
            return "最近推荐的真实衣柜单品暂时读取失败，我不会用聊天文字猜测图片。";
        }
    }

    @Tool(name = "select_recommended_outfit", description = "当用户明确选择最近一次真实衣橱穿搭推荐中的第1到第10套时调用。"
            + "只锁定服务端已经保存的推荐方案，不重新排序、不重新编造衣服；选择后用户若要试穿，还必须明确提出试穿。")
    public String selectRecommendedOutfit(
            @ToolParam(required = true, description = "用户选择的方案序号，只能是 1 到 10。") int optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能锁定穿搭方案。";
        trace.toolCall("select_recommended_outfit", "rank=" + optionRank);
        return actions.select(userId, optionRank).map(selection -> {
            FashionSelectedOutfitStore unified = selectedOutfits;
            if (unified != null) unified.select(userId, selection.rank());
            artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                    "select_recommended_outfit", "SELECTED", 1));
            String result = "已锁定第 " + selection.rank() + " 套：" + selection.summary()
                    + "。这是基于真实衣橱单品的方案；如果要看上身效果，请再明确说“穿上看看”或“试穿”。";
            trace.toolResult("select_recommended_outfit", result);
            return result;
        }).orElseGet(() -> {
            String result = "当前没有可按这个序号锁定的推荐方案，请先让我生成或重新展示最近一次衣橱推荐。";
            trace.toolResult("select_recommended_outfit", result);
            return result;
        });
    }

    private static String describe(
            OutfitRecommendationResult result, BoardDelivery delivery, int itemImages, int requestedCount
    ) {
        if (result.options().isEmpty()) {
            OutfitRecommendationResult.MissingItem missing = result.missingItem();
            String reason = missing == null || missing.summary().isBlank()
                    ? "根据现有证据和个人衣橱，暂时无法形成可靠的完整搭配。"
                    : missing.summary() + "。这是基于现有搭配证据得出的缺口，不会用公共素材冒充你的衣服。";
            return reason + " 你要不要改从外部候选库找真实单品搭配？在你明确同意前不会查询外部候选。";
        }
        StringBuilder response = new StringBuilder("我从你的衣柜里找到 ")
                .append(result.options().size())
                .append(" 套搭配：\n");
        for (OutfitRecommendationResult.Option option : result.options()) {
            response.append("第 ").append(option.rank()).append(" 套：")
                    .append(option.displaySummary())
                    .append("。\n");
        }
        if (requestedCount > result.options().size()) {
            response.append("你要求 ").append(requestedCount).append(" 套，但在当前衣橱、场景和排除条件下，"
                    + "目前只能组成 ").append(result.options().size())
                    .append(" 套；我没有用不符合条件的衣服凑数。\n");
        }
        if (result.options().size() > 1) {
            response.append("以上已按真实单品证据、场景适配和风格匹配排序，第 1 套是当前最推荐方案。\n");
        }
        if (delivery.synchronous()) {
            if (delivery.attached() > 0) {
                response.append("真实单品拼接图已经一起发给你。回复“第一套”可以选中，"
                        + "也可以直接说“换一套”或“穿到我身上看看”。");
            } else {
                response.append("搭配已经选好，但这次没有拿到可发送的拼接图。你可以稍后让我再发一次。");
            }
            if (delivery.failed() > 0) response.append(" 其中有 ").append(delivery.failed()).append(" 张暂时无法拼接。");
        } else {
            response.append("搭配已经保存，图片暂时还没准备好。稍后可以问我“图片呢”。");
        }
        if (itemImages > 0) {
            response.append(" 本次推荐检索的是你的完整衣柜，不局限于刚才分页展示的 8 件；下面返回的 ")
                    .append(itemImages)
                    .append(" 件去重后的单品图就是这些搭配实际使用的真实衣柜单品，另有每套拼接预览。"
                            + "如果要再次单独查看这套衣服，直接说“看刚才推荐的衣服”。");
        }
        return response.toString();
    }

    private int attachPinnedPersonalItemImages(String userId, OutfitRecommendationResult result) {
        if (imageStore == null || result == null) return 0;
        int attached = 0;
        Set<String> attachedImages = new LinkedHashSet<>();
        for (OutfitRecommendationResult.Option option : result.options()) {
            for (OutfitRecommendationResult.Item item : option.items()) {
                String imageKey = safe(item.sourceAssetId()) + ":" + item.sourceAssetVersion();
                if (!attachedImages.add(imageKey)) continue;
                if (attachPinnedImage(userId, option.rank(), item.role(), item.displayName(),
                        item.sourceAssetId(), item.sourceAssetVersion())) attached++;
            }
        }
        return attached;
    }

    private boolean attachPinnedImage(
            String userId, int rank, String role, String itemName, String assetId, int version
    ) {
        LocalImageAssetStore store = imageStore;
        if (store == null || assetId == null || assetId.isBlank() || version <= 0) return false;
        Optional<LocalImageAssetStore.StoredImage> image = store.find(userId, assetId, version);
        if (image.isEmpty()) return false;
        LocalImageAssetStore.StoredImage stored = image.orElseThrow();
        artifacts.add(AiArtifact.image(store.readBytes(stored),
                "第" + rank + "套真实衣柜" + roleLabel(role) + "：" + displayName(itemName, "单品"),
                stored.assetId(), stored.version()));
        return true;
    }

    private static String currentItemSummary(List<FashionSelectedOutfitStore.Option> options) {
        return options.stream().map(option -> "第" + option.rank() + "套："
                + option.garments().stream().map(garment -> roleLabel(garment.role()) + " "
                + displayName(garment.displayName(), garment.categoryCode())).collect(Collectors.joining(" + ")))
                .collect(Collectors.joining("；"));
    }

    private static String durableItemSummary(List<OutfitRecommendationResult.Option> options) {
        return options.stream().map(option -> "第" + option.rank() + "套："
                + option.items().stream().map(item -> roleLabel(item.role()) + " "
                + displayName(item.displayName(), item.categoryCode())).collect(Collectors.joining(" + ")))
                .collect(Collectors.joining("；"));
    }

    private static String reasons(Map<String, Double> breakdown) {
        if (breakdown == null || breakdown.isEmpty()) return "个人衣橱可用性";
        List<Map.Entry<String, Double>> ranked = breakdown.entrySet().stream()
                .filter(entry -> entry.getValue() != null && Double.isFinite(entry.getValue()))
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(3).toList();
        List<String> labels = new ArrayList<>();
        for (Map.Entry<String, Double> entry : ranked) {
            String label = switch (entry.getKey()) {
                case "evidence" -> "真实搭配证据";
                case "occasion" -> "场景适配";
                case "seasonWeather" -> "季节与天气";
                case "color" -> "颜色协调";
                case "style" -> "风格一致";
                case "fitFormality" -> "版型与正式度";
                case "preference" -> "个人偏好";
                case "novelty" -> "减少近期重复";
                default -> "";
            };
            if (!label.isBlank() && !labels.contains(label)) labels.add(label);
        }
        return labels.isEmpty() ? "个人衣橱可用性" : String.join("、", labels);
    }

    private void openUnifiedSelection(
            String userId,
            OutfitRecommendationResult result,
            List<FashionSelectedOutfitStore.Option> options
    ) {
        FashionSelectedOutfitStore unified = selectedOutfits;
        if (unified == null || result == null) return;
        if (result.options().isEmpty()) {
            unified.closeCurrent(userId);
            return;
        }
        unified.open(userId, result.recommendationId(), "PERSONAL_WARDROBE", options);
    }

    private static List<FashionSelectedOutfitStore.Option> unifiedOptions(
            String userId, OutfitRecommendationResult result
    ) {
        if (result == null || result.options().isEmpty()) return List.of();
        return result.options().stream().map(option ->
                new FashionSelectedOutfitStore.Option(
                        option.rank(),
                        option.items().stream().map(item -> new FashionSelectedOutfitStore.Garment(
                                "PERSONAL_WARDROBE", item.wardrobeItemId(), "", item.displayName(),
                                item.role(), item.categoryCode(), item.colorPrimary(), userId,
                                item.sourceAssetId(), item.sourceAssetVersion())).toList(),
                        option.displaySummary(), "PUBLIC_LOOK_VECTOR_TO_PERSONAL_RERANK",
                        List.of("公共 Look 向量只提供搭配证据", "最终单品全部来自个人衣柜"))
        ).toList();
    }

    private BoardDelivery syncBoards(
            String userId,
            OutfitRecommendationResult result,
            List<FashionSelectedOutfitStore.Option> options
    ) {
        OutfitRecommendationProperties properties = recommendationProperties;
        FashionSelectedOutfitService composer = boards;
        OutfitRecommendationRepository repository = recommendationRepository;
        if (properties == null || !properties.isSyncRealBoard() || composer == null || repository == null
                || options.isEmpty()) {
            return new BoardDelivery(false, 0, 0);
        }
        int attached = 0;
        int failed = 0;
        Map<Integer, OutfitRecommendationResult.Option> byRank = result.options().stream()
                .collect(Collectors.toMap(OutfitRecommendationResult.Option::rank, value -> value));
        for (FashionSelectedOutfitService.Composition composition : composer.composeAllSafely(userId, options)) {
            OutfitRecommendationResult.Option option = byRank.get(composition.rank());
            if (option == null) continue;
            if (composition.succeeded()) {
                FashionSelectedOutfitService.Board board = composition.board();
                artifacts.add(AiArtifact.selectableImage(board.bytes(),
                        "个人衣柜真实单品拼接第" + composition.rank() + "套",
                        board.image().assetId(), board.image().version(), composition.rank(),
                        AiArtifact.SelectionAction.personalOutfit(
                                result.recommendationId(), option.optionId())));
                repository.completeRender(option.optionId(), board.image().assetId(), board.image().version(),
                        OutfitRenderStatus.FALLBACK, Instant.now());
                attached++;
            } else {
                repository.failRender(option.optionId(), "同步真实单品拼接失败", Instant.now());
                failed++;
            }
        }
        return new BoardDelivery(true, attached, failed);
    }

    private static String describeStatus(
            List<OutfitRecommendationResult.Option> options,
            int completed,
            int attached,
            int processing,
            int failed
    ) {
        String summaries = options.stream()
                .map(option -> "第" + option.rank() + "套：" + option.displaySummary())
                .collect(Collectors.joining("；"));
        StringBuilder result = new StringBuilder();
        if (completed > 0) {
            result.append("最近推荐中已有 ").append(completed).append(" 套真实单品拼接图完成");
            if (attached > 0) {
                result.append("，本轮已重新附上 ").append(attached).append(" 张");
            } else {
                result.append("，但图片文件当前不可读取，没有谎称已经发送");
            }
            result.append("。");
        }
        if (processing > 0) {
            result.append("另有 ").append(processing).append(" 套仍处于真实任务队列或处理中。");
        }
        if (failed > 0) {
            result.append("另有 ").append(failed).append(" 套处理失败。");
        }
        if (result.isEmpty()) result.append("最近推荐没有可展示的拼接图。");
        result.append(" ").append(summaries)
                .append("。这些都是个人衣橱真实单品拼接，不是概念生图。");
        return result.toString();
    }

    private static String statusSummary(List<OutfitRecommendationResult.Option> options) {
        return options.stream().map(option -> option.renderStatus().name()).distinct()
                .sorted().collect(Collectors.joining("+"));
    }

    private static List<FashionSelectedOutfitStore.Option> sourceOptions(
            FashionSelectedOutfitStore.Recommendation current, Integer requestedRank
    ) {
        if (requestedRank != null && requestedRank > 0) {
            return current.options().stream().filter(option -> option.rank() == requestedRank).toList();
        }
        if (current.selectedRank() != null) {
            return current.options().stream()
                    .filter(option -> option.rank() == current.selectedRank()).toList();
        }
        return current.options();
    }

    private static String describeUnifiedSources(List<FashionSelectedOutfitStore.Option> options) {
        StringBuilder result = new StringBuilder("我按刚才实际展示的方案核对了来源：\n");
        for (FashionSelectedOutfitStore.Option option : options) {
            result.append("第").append(option.rank()).append("套：");
            for (FashionSelectedOutfitStore.Garment garment : option.garments()) {
                result.append("\n- ").append(roleLabel(garment.role())).append(' ')
                        .append(displayName(garment.displayName(), garment.categoryCode()))
                        .append("：").append(sourceLabel(garment.scope()));
            }
            result.append('\n');
        }
        return result.append("这些来源来自已保存的真实单品记录，没有重新搜索或猜测。").toString().strip();
    }

    private static String describeDurablePersonalSources(List<OutfitRecommendationResult.Option> options) {
        StringBuilder result = new StringBuilder("我按最近保存的真实衣柜方案核对了来源：\n");
        for (OutfitRecommendationResult.Option option : options) {
            result.append("第").append(option.rank()).append("套：");
            for (OutfitRecommendationResult.Item item : option.items()) {
                result.append("\n- ").append(roleLabel(item.role())).append(' ')
                        .append(displayName(item.displayName(), item.categoryCode()))
                        .append("：个人衣柜");
            }
            result.append('\n');
        }
        return result.append("公共搭配数据只提供匹配证据，不是这套衣服的来源。").toString().strip();
    }

    private static String sourceOptionMissing(Integer optionRank) {
        return optionRank == null
                ? "当前没有可核对来源的真实穿搭方案。"
                : "刚才的真实推荐里没有第 " + optionRank + " 套，请确认方案序号。";
    }

    private static String sourceLabel(String scope) {
        return switch (scope == null ? "" : scope.strip().toUpperCase(java.util.Locale.ROOT)) {
            case "PERSONAL_WARDROBE" -> "个人衣柜";
            case "EXTERNAL_CANDIDATE" -> "外部候选";
            case "PUBLIC_REFERENCE" -> "公共搭配参考";
            default -> "来源未确认";
        };
    }

    private static String roleLabel(String role) {
        return switch (role == null ? "" : role.strip().toUpperCase(java.util.Locale.ROOT)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "OUTERWEAR" -> "外套";
            case "SHOES" -> "鞋履";
            default -> "单品";
        };
    }

    private static String displayName(String displayName, String categoryCode) {
        if (displayName != null && !displayName.isBlank()) return displayName.strip();
        if (categoryCode != null && !categoryCode.isBlank()) return categoryCode.strip();
        return "未命名单品";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equals(userId) ? null : userId;
    }

    private String trustedWeather(String userId, String untrustedSummary) {
        WeatherObservationStore store = weatherObservations;
        if (store == null || untrustedSummary == null || untrustedSummary.isBlank()) return "";
        return store.latest(userId).map(WeatherObservationStore.Observation::summary).orElse("");
    }

    private record BoardDelivery(boolean synchronous, int attached, int failed) { }
}
