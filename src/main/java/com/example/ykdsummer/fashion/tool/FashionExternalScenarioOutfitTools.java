package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionReferenceImportService;
import com.example.ykdsummer.fashion.application.FashionRecommendationActionStore;
import com.example.ykdsummer.fashion.application.FashionReferenceSemanticSearchService;
import com.example.ykdsummer.fashion.application.FashionReferenceService;
import com.example.ykdsummer.fashion.application.FashionSearchScopeResolver;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.fashion.domain.SemanticReferenceMatch;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.Set;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import com.example.ykdsummer.weather.WeatherObservationStore;

/** Per-slot qualified external retrieval and bounded cross-Look composition from real cutout images. */
@Component
@ConditionalOnBean(FashionReferenceSemanticSearchService.class)
public class FashionExternalScenarioOutfitTools implements AiTool {
    private final FashionReferenceSemanticSearchService semantic;
    private final FashionReferenceService references;
    private final FashionSearchScopeResolver scopes;
    private final FashionSelectedOutfitStore selections;
    private final FashionSelectedOutfitService boards;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    @Autowired(required=false)
    private com.example.ykdsummer.fashion.application.FashionRecommendationPreferences colorPreferences;
    @Autowired
    private com.example.ykdsummer.fashion.application.FashionOutfitRetrievalService outfitRetrieval;
    private volatile WeatherObservationStore weatherObservations;
    private volatile FashionRecommendationActionStore recommendationActions;
    @Autowired
    private com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore outfitPages;

    public FashionExternalScenarioOutfitTools(
            FashionReferenceSemanticSearchService semantic,
            FashionReferenceService references,
            FashionSearchScopeResolver scopes,
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitService boards,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.semantic = semantic;
        this.references = references;
        this.scopes = scopes;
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
    void setRecommendationActions(FashionRecommendationActionStore recommendationActions) {
        this.recommendationActions = recommendationActions;
    }

    @Tool(name = "find_external_outfits", description =
            "当用户明确要求用外部候选衣服按场景、城市、天气、季节或风格推荐完整一套时调用。"
            + "必须传 sourceScope=EXTERNAL_CANDIDATE，规划必须提供constraints.garments分部位条件。"
            + "工具复用单件的向量与结构化检索，严格检查每个部位的具体品类和属性，允许跨Look组合真实单品并生成拼接板。"
            + "明确牛仔裤时每套下装必须是JEANS；数量不足就少返回，不以其他裤子凑数。"
            + "返回的不是个人衣柜，也不是实时电商商品；不得改用 search_fashion_products 后由 LLM 自行拼衣服，"
            + "不得调用 generate_image 生成概念服装。天气摘要必须来自天气工具。")
    public String recommendExternalOutfitsForScenario(
            @ToolParam(description = "用户完整原始场景需求，例如 明天去杭州玩，想要清爽休闲穿搭。")
            String query,
            @ToolParam(required = false, description = "城市，例如 杭州。") String city,
            @ToolParam(required = false, description = "时间，例如 明天。") String targetTime,
            @ToolParam(required = false, description = "天气工具返回的事实摘要。") String weatherSummary,
            @ToolParam(required = false, description = "场景，例如 出游、通勤、约会。") String occasionTag,
            @ToolParam(required = false, description = "季节，例如 夏季、春秋。") String seasonTag,
            @ToolParam(required = false, description = "风格，例如 休闲、简约、工装。") String styleTag,
            @ToolParam(required = false, description = "返回 1 到 10 套，默认 3；库存不足则返回实际数量。") Integer limit,
            @ToolParam(description = "固定传 EXTERNAL_CANDIDATE。") String sourceScope
    ) {
        String scopeError = scopes.require(FashionSearchScope.EXTERNAL_CANDIDATE, sourceScope);
        if (!scopeError.isBlank()) return scopeError;
        var routePlan = AgentSessionContext.currentRoutePlan();
        if (routePlan != null && "PERSONAL_WARDROBE".equalsIgnoreCase(routePlan.source())) {
            String result = "你明确要找个人衣柜里的衣服，本轮不会查询外部候选。请改用个人衣柜搭配工具。";
            trace.toolResult("find_external_outfits", "SOURCE_BOUNDARY_REJECTED_PERSONAL_REQUEST");
            return result;
        }
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能检索外部完整穿搭。";
        FashionRecommendationActionStore actions = recommendationActions;
        if (!FashionRoutePlanSemantics.externalSearch(routePlan)
                || (actions != null && !actions.authorizeExternalSearch(userId, routePlan))) {
            trace.toolResult("find_external_outfits", "EXTERNAL_SEARCH_NOT_AUTHORIZED_BY_ROUTE_PLAN");
            return "我还没有确认本轮可以使用外部候选。请告诉我是否同意继续查找外部搭配。";
        }
        int bounded = FashionRequestedResultCount.capReplacement(
                FashionRoutePlanSemantics.requestsReplacement(routePlan), limit,
                FashionRequestedResultCount.DEFAULT_LIMIT,
                FashionRequestedResultCount.MAX_LIMIT, selections.currentOptionCount(userId));
        Set<String> exclusions = FashionRoutePlanSemantics.requestsReplacement(routePlan)
                ? selections.currentOptionIdentityKeys(userId) : Set.of();
        String trustedWeather = trustedWeather(userId, city, weatherSummary);
        String semanticQuery = semanticQuery(query, city, targetTime, trustedWeather,
                occasionTag, seasonTag, styleTag);
        trace.toolCall("find_external_outfits",
                "query=" + semanticQuery + ", limit=" + bounded);
        try {
            String raw=AgentSessionContext.currentPolicyRequest();
            if(raw==null||raw.isBlank())raw=AgentSessionContext.currentRequest();
            var requirements=routePlan.constraints().garments();
            com.example.ykdsummer.fashion.domain.FashionGarmentRequirement.validateContract(raw,requirements,routePlan.constraints().hard(),routePlan.constraints().colors(),
                    com.example.ykdsummer.fashion.application.SearchEvidenceContext::category,com.example.ykdsummer.fashion.application.SearchEvidenceContext::predicate);
            if(outfitRetrieval==null)throw new IllegalStateException("分部位检索暂时不可用");
            List<FashionSelectedOutfitStore.Option> options=outfitRetrieval.retrieve(userId,requirements,semanticQuery,bounded,exclusions);
            if (options.isEmpty()) {
                if (!exclusions.isEmpty()) selections.closeCurrent(userId);
                clearExternalPermission(userId);
                String message = "这次没有找到各部位都符合要求的完整搭配，未用其他品类补足。你可以告诉我愿意调整哪个部位的条件。";
                if(com.example.ykdsummer.fashion.application.SearchFilterDiagnostics.count("COLOR_EVIDENCE_INCOMPLETE")>0)
                    message="目前商品颜色资料不足，无法确认符合这次的严格颜色条件。条件已保留，暂不展示无法确认的款式。";
                artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted("find_external_outfits","QUALIFIED_SLOT_RETRIEVAL",0));
                trace.toolResult("find_external_outfits", "options=0, excluded=" + exclusions.size());
                return message;
            }
            String recommendationId = UUID.randomUUID().toString();
            List<FashionSelectedOutfitService.TransientBoard> composed = boards.composeTransientAll(options);
            outfitPages.save(userId, recommendationId, options);
            selections.open(userId, recommendationId, "EXTERNAL_SCENARIO", options);
            for (int index = 0; index < composed.size(); index++) {
                FashionSelectedOutfitStore.Option option = options.get(index);
                artifacts.add(AiArtifact.selectableImage(composed.get(index).bytes(),
                        option.summary(), "", 0, option.rank(),
                        AiArtifact.SelectionAction.externalOutfit(recommendationId,
                                com.example.ykdsummer.fashion.application.FashionExternalOutfitPageStore.optionKey(option), option.rank())));
            }
            selections.markBoardsComposed(userId, options);
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("OUTFIT_SELECTIONS_ATTACHED",
                    java.util.Map.of("recommendationId", recommendationId, "options", options.size(),
                            "images", composed.size(), "selectionType", "EXTERNAL_OUTFIT"));
            int boardCount = composed.size();
            clearExternalPermission(userId);
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "find_external_outfits",
                    "QUALIFIED_SLOT_RETRIEVAL", options.size()));
            String message = describe(options, boardCount, trustedWeather);
            trace.toolResult("find_external_outfits",
                    "options=" + options.size() + ", perSlotQualified=true, images=" + boardCount);
            return message;
        } catch (com.example.ykdsummer.fashion.application.FashionOutfitRetrievalService.IncompleteSearchException incomplete) {
            trace.toolResult("find_external_outfits","PARTIAL_SCAN");return incomplete.getMessage();
        } catch (IllegalArgumentException invalid) {
            trace.toolFailure("find_external_outfits",invalid);
            return "各部位的找款条件还不完整，请分别说明上衣和下装的要求；不会改成其他品类替代。";
        } catch (RuntimeException failure) {
            trace.toolFailure("find_external_outfits", failure);
            return "外部候选暂时没能打开，请稍后再试。";
        }
    }

    private static FashionSelectedOutfitStore.Garment garment(FashionReferenceGarment garment) {
        return new FashionSelectedOutfitStore.Garment(
                "EXTERNAL_CANDIDATE", 0,
                garment.referenceLookId() + ":" + garment.itemIndex(),
                safe(garment.displayName()).isBlank() ? garment.subCategoryCode() : garment.displayName(),
                role(garment.categoryCode()), garment.subCategoryCode(), garment.colorPrimary(),
                FashionReferenceImportService.PUBLIC_ASSET_OWNER,
                garment.cutoutAssetId(), garment.cutoutAssetVersion());
    }

    private static boolean isReady(FashionReferenceGarment garment) {
        return garment != null && "READY".equalsIgnoreCase(garment.cutoutStatus())
                && !safe(garment.cutoutAssetId()).isBlank() && garment.cutoutAssetVersion() > 0;
    }

    private static String describe(
            List<FashionSelectedOutfitStore.Option> options, int boardCount,
            String trustedWeather
    ) {
        StringBuilder text = new StringBuilder("按各部位条件找到 ")
                .append(options.size()).append(" 套搭配：\n");
        for (FashionSelectedOutfitStore.Option option : options) {
            text.append("第").append(option.rank()).append("套：").append(option.summary()).append('\n');
        }
        if (boardCount > 0) text.append("真实单品拼接图已经一起发给你，每套下方可点击“选这套”继续试穿或调整。");
        else text.append("搭配已经找到，但这次没有拿到可发送的拼接图。");
        text.append("这些衣服来自外部候选，不是你的个人衣柜。");
        text.append("各套可由不同原始Look的单品组合；标为替代色的衣物不是原目标色的准确命中。");
        options.stream().flatMap(o->o.evidence().stream()).filter(s->s.startsWith("天气提醒：")).distinct().forEach(s->text.append(' ').append(s));
        if (!safe(trustedWeather).isBlank()) {
            text.append(" 我参考了刚查到的当前天气：").append(trustedWeather).append("。");
        }
        return text.toString().strip();
    }

    private String trustedWeather(String userId, String city, String untrustedSummary) {
        WeatherObservationStore store = weatherObservations;
        if (store == null || safe(untrustedSummary).isBlank()) return "";
        return store.summaryFor(userId, city).orElse("");
    }

    private void clearExternalPermission(String userId) {
        FashionRecommendationActionStore actions = recommendationActions;
        if (actions != null) actions.clear(userId);
    }

    private static String semanticQuery(
            String query, String city, String targetTime, String weather,
            String occasion, String season, String style
    ) {
        List<String> parts = new ArrayList<>();
        add(parts, query);
        add(parts, city);
        add(parts, targetTime);
        add(parts, weather);
        add(parts, occasion);
        add(parts, season);
        add(parts, style);
        return parts.isEmpty() ? "日常完整穿搭" : String.join("，", parts);
    }

    private static String role(String value) {
        String token = safe(value).toUpperCase(Locale.ROOT);
        if (token.contains("BOTTOM") || token.contains("PANTS") || token.contains("JEANS")
                || token.contains("SKIRT") || token.contains("SHORTS")) return "BOTTOM";
        if (token.contains("OUTER") || token.contains("JACKET") || token.contains("COAT")) return "OUTERWEAR";
        if (token.contains("TOP") || token.contains("SHIRT") || token.contains("KNIT")
                || token.contains("POLO")) return "TOP";
        return "";
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? null : userId;
    }

    private static void add(List<String> values, String value) {
        String clean = safe(value);
        if (!clean.isBlank()) values.add(clean);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }
}
