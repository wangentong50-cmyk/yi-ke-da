package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCrossSourceCompanionService;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics;
import java.util.List;
import java.util.Set;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import com.example.ykdsummer.weather.WeatherObservationStore;

/** Agent boundary for pairing one real garment with the other source boundary. */
@Component
@ConditionalOnBean(FashionCrossSourceCompanionService.class)
public class FashionCrossSourceCompanionTools implements AiTool {
    private final FashionCrossSourceCompanionService recommendations;
    private final FashionSelectedOutfitStore selections;
    private final FashionSelectedOutfitService boards;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private volatile WeatherObservationStore weatherObservations;
    private volatile FashionQuoteReferenceStore quoteReferences;

    public FashionCrossSourceCompanionTools(
            FashionCrossSourceCompanionService recommendations,
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitService boards,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.recommendations = recommendations;
        this.selections = selections;
        this.boards = boards;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @Autowired(required = false)
    void setWeatherObservations(WeatherObservationStore weatherObservations) {
        this.weatherObservations = weatherObservations;
    }

    @Autowired(required = false)
    void setQuoteReferences(FashionQuoteReferenceStore quoteReferences) {
        this.quoteReferences = quoteReferences;
    }

    @Tool(name = "recommend_cross_source_companion", description =
            "当用户已经选中一件真实衣服，并明确要求从另一来源找搭配另一半时调用。"
            + "支持 PERSONAL_WARDROBE→EXTERNAL_CANDIDATE 和 EXTERNAL_CANDIDATE→PERSONAL_WARDROBE。"
            + "个人锚点必须传 search_wardrobe 得到的 wardrobeItemId；外部锚点必须来自用户刚引用或选中的真实外部图片。"
            + "目标类别是硬条件，上衣/外套只找下装，下装只找上衣。服务端会执行来源隔离的 Qdrant 语义检索、重排，"
            + "并直接附上真实单品拼接板；不得用 search_fashion_products 与 search_wardrobe 的文字结果自行拼对。")
    public String recommendCrossSourceCompanion(
            @ToolParam(required = true, description = "锚点来源：PERSONAL_WARDROBE 或 EXTERNAL_CANDIDATE。")
            String anchorScope,
            @ToolParam(required = true, description = "另一半来源：PERSONAL_WARDROBE 或 EXTERNAL_CANDIDATE，必须与锚点不同。")
            String targetScope,
            @ToolParam(required = false, description = "个人衣柜锚点编号；仅 anchorScope=PERSONAL_WARDROBE 时必填。")
            Long wardrobeItemId,
            @ToolParam(required = false, description = "目标类别，例如 上衣、下装；留空由服务端从锚点推断。")
            String targetCategoryCode,
            @ToolParam(required = false, description = "明确城市，例如 杭州。")
            String city,
            @ToolParam(required = false, description = "目标时间，例如 明天。")
            String targetTime,
            @ToolParam(required = false, description = "天气工具返回的事实摘要；没有调用天气工具时留空。")
            String weatherSummary,
            @ToolParam(required = false, description = "场景，例如 出游、通勤、约会。")
            String occasionTag,
            @ToolParam(required = false, description = "季节，例如 夏季、春秋。")
            String seasonTag,
            @ToolParam(required = false, description = "风格，例如 休闲、简约。")
            String styleTag,
            @ToolParam(required = false, description = "版型，例如 宽松、直筒。")
            String fitCode,
            @ToolParam(required = false, description = "最多返回 10 套，默认 3；目标来源候选不足时返回实际数量。")
            Integer limit
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能执行跨来源搭配。";
        FashionQuoteReferenceStore pendingQuote = quoteReferences;
        if (pendingQuote != null && pendingQuote.isBlocked(userId)) {
            trace.toolResult("recommend_cross_source_companion", "QUOTE_IDENTITY_REQUIRED");
            return pendingQuote.userMessage(userId);
        }
        var routePlan = AgentSessionContext.currentRoutePlan();
        int bounded = FashionRequestedResultCount.capReplacement(
                FashionRoutePlanSemantics.requestsReplacement(routePlan), limit,
                FashionRequestedResultCount.DEFAULT_LIMIT,
                FashionRequestedResultCount.MAX_LIMIT, selections.currentOptionCount(userId));
        Set<String> exclusions = FashionRoutePlanSemantics.requestsReplacement(routePlan)
                ? selections.currentOptionIdentityKeys(userId) : Set.of();
        FashionExternalScenarioContext scenario = new FashionExternalScenarioContext(
                city, targetTime, trustedWeather(userId, city, weatherSummary),
                list(occasionTag), list(seasonTag), list(styleTag), fitCode);
        trace.toolCall("recommend_cross_source_companion",
                "from=" + safe(anchorScope) + ", to=" + safe(targetScope) + ", limit=" + bounded);
        try {
            FashionCrossSourceCompanionService.Result result = exclusions.isEmpty()
                    ? recommendations.recommend(
                            userId, anchorScope, targetScope, wardrobeItemId, targetCategoryCode, scenario, bounded)
                    : recommendations.recommend(
                            userId, anchorScope, targetScope, wardrobeItemId, targetCategoryCode,
                            scenario, bounded, exclusions);
            if (result.options().isEmpty()) {
                if (!exclusions.isEmpty()) selections.closeCurrent(userId);
                String message = "已执行跨来源检索，但另一来源中没有找到类别正确且图片可用的搭配候选。"
                        + "没有跨类别补位，也没有生成虚构衣服。";
                trace.toolResult("recommend_cross_source_companion", message);
                return message;
            }
            selections.open(userId, result.recommendationId(), result.mode(), result.options());
            int images = attachBoards(userId, result.options());
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "recommend_cross_source_companion",
                    result.semanticAvailable() ? "SEMANTIC_VECTOR" : "STRUCTURED_FALLBACK",
                    result.options().size()));
            String message = describe(result, images);
            trace.toolResult("recommend_cross_source_companion",
                    "mode=" + result.mode() + ", options=" + result.options().size()
                            + ", vectorHits=" + result.vectorHits() + ", hardMatched=" + result.hardMatched()
                            + ", images=" + images + ", identities=" + identitySummary(result.options()));
            return message;
        } catch (IllegalArgumentException failure) {
            trace.toolFailure("recommend_cross_source_companion", failure);
            return "跨来源搭配的锚点或来源不完整：请先明确选中个人衣柜单品或引用一张外部候选图片。";
        } catch (RuntimeException failure) {
            trace.toolFailure("recommend_cross_source_companion", failure);
            return "跨来源搭配检索暂时不可用，没有编造候选或概念图，请稍后重试。";
        }
    }

    private int attachBoards(String userId, List<FashionSelectedOutfitStore.Option> options) {
        List<FashionSelectedOutfitService.TransientBoard> composed = boards.composeTransientAll(options);
        for (int index = 0; index < composed.size(); index++) {
            FashionSelectedOutfitStore.Option option = options.get(index);
            artifacts.add(AiArtifact.image(composed.get(index).bytes(),
                    sourceLabel(option) + "真实单品拼接第" + option.rank() + "套", "", 0));
        }
        selections.markBoardsComposed(userId, options);
        return composed.size();
    }

    private static String describe(FashionCrossSourceCompanionService.Result result, int images) {
        StringBuilder text = new StringBuilder("我按你指定的来源找到 ")
                .append(result.options().size()).append(" 套搭配：\n");
        for (FashionSelectedOutfitStore.Option option : result.options()) {
            text.append("第").append(option.rank()).append("套：").append(option.summary()).append('\n');
        }
        if (images > 0) text.append("真实单品拼接图已经一起发给你。");
        else text.append("搭配已经找到，但这次没有拿到可发送的拼接图。");
        text.append("每件衣服仍保留原来的个人衣柜或外部候选来源。");
        return text.toString().strip();
    }

    private static String sourceLabel(FashionSelectedOutfitStore.Option option) {
        boolean personal = option.garments().stream()
                .anyMatch(garment -> "PERSONAL_WARDROBE".equals(garment.scope()));
        boolean external = option.garments().stream()
                .anyMatch(garment -> "EXTERNAL_CANDIDATE".equals(garment.scope()));
        return personal && external ? "个人衣柜+外部候选" : personal ? "个人衣柜" : "外部候选";
    }

    private static String identitySummary(List<FashionSelectedOutfitStore.Option> options) {
        return options.stream()
                .map(option -> option.rank() + "=" + option.garments().stream()
                        .map(garment -> {
                            String id = garment.wardrobeItemId() > 0
                                    ? "wardrobe:" + garment.wardrobeItemId()
                                    : "candidate:" + safe(garment.candidateCode());
                            return safe(garment.scope()) + "/" + id + "/asset:"
                                    + safe(garment.assetId()) + ":" + garment.assetVersion();
                        })
                        .reduce((left, right) -> left + "+" + right).orElse(""))
                .reduce((left, right) -> left + ";" + right).orElse("");
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? null : userId;
    }

    private String trustedWeather(String userId, String city, String untrustedSummary) {
        WeatherObservationStore store = weatherObservations;
        if (store == null || safe(untrustedSummary).isBlank()) return "";
        return store.summaryFor(userId, city).orElse("");
    }

    private static List<String> list(String value) {
        return value == null || value.isBlank() ? List.of() : List.of(value.strip());
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
