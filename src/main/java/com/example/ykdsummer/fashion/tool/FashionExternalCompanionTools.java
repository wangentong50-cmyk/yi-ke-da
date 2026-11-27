package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionExternalCompanionRecommendationService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionCrossSourceCompanionService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.OutfitBoardComposer;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult;
import com.example.ykdsummer.fashion.domain.FashionExternalCompanionRecommendationResult.Option;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionRequestedResultCount;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import com.example.ykdsummer.weather.WeatherObservationStore;

/** Agent boundary for finding the other half of a quoted external garment. */
@Component
@ConditionalOnBean(FashionExternalCompanionRecommendationService.class)
public class FashionExternalCompanionTools implements AiTool {
    private final FashionExternalCompanionRecommendationService recommendations;
    private final FashionDatasetCandidateService candidates;
    private final FashionExternalSelectionStore selections;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile WeatherObservationStore weatherObservations;

    @Autowired
    public FashionExternalCompanionTools(
            FashionExternalCompanionRecommendationService recommendations,
            FashionDatasetCandidateService candidates,
            FashionExternalSelectionStore selections,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.recommendations = recommendations;
        this.candidates = candidates;
        this.selections = selections;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @Autowired(required = false)
    void setWeatherObservations(WeatherObservationStore weatherObservations) {
        this.weatherObservations = weatherObservations;
    }

    @Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    public String recommendExternalCompanionGarments(String targetCategoryCode,String city,String targetTime,String weatherSummary,
            String occasionTag,String seasonTag,String styleTag,String fitCode,Integer limit) {
        return recommendFilteredExternalCompanionGarments(targetCategoryCode,city,targetTime,weatherSummary,occasionTag,seasonTag,styleTag,fitCode,limit,null);
    }

    @Tool(name = "recommend_external_companion_garments", description = "以用户刚引用或选中的外部真实单品为锚点，寻找另一类外部真实候选。"
            + "必须先有已解析的外部图片锚点；没有锚点时不得自行猜衣服。"
            + "目标类别是硬条件：锚点为上衣/外套时默认只找下装，锚点为下装时默认只找上衣；"
            + "工具服务端会把锚点属性、场景、季节和天气组成联合语义检索，并优先使用同一公共 Look 的已验证搭配关系。"
            + "返回的是已导入纯净数据集中的真实图片候选，不是实时电商商品，不含价格库存。"
            + "filters中的颜色、版型、风格、图案、面料观感、shape及excluded是用户明确条件，后端严格校验；不可核实的成分和手感不能填写。"
            + "天气摘要必须来自天气工具，不能自行编造；本工具只负责召回，不调用通用生图。")
    public String recommendFilteredExternalCompanionGarments(
            @ToolParam(required = false, description = "目标类别，例如 下装、裤子、上衣；留空由服务端根据引用单品推断另一类。")
            String targetCategoryCode,
            @ToolParam(required = false, description = "明确城市，例如 杭州；仅作为场景检索事实。")
            String city,
            @ToolParam(required = false, description = "目标时间，例如 明天。")
            String targetTime,
            @ToolParam(required = false, description = "天气工具返回的事实摘要，例如 杭州，31°C，多云，湿度68%；不得自行编造。")
            String weatherSummary,
            @ToolParam(required = false, description = "场景，例如 出游、通勤、约会。")
            String occasionTag,
            @ToolParam(required = false, description = "季节，例如 夏季、春秋。")
            String seasonTag,
            @ToolParam(required = false, description = "用户要求的风格，例如 休闲、简约、工装。")
            String styleTag,
            @ToolParam(required = false, description = "用户明确要求的版型，例如 宽松、直筒。")
            String fitCode,
            @ToolParam(required = false, description = "返回候选数量，网页默认 6，最多 10；候选不足则返回实际数量。")
            Integer limit,
            @ToolParam(required=false,description="用户明确的可见特征硬条件：color、fit、style、pattern、appearance、excluded（维度到属性列表）、shape（版型维度到值）；无条件留空，不编造。")
            com.example.ykdsummer.fashion.domain.FashionCompanionFilters filters
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能执行外部搭配检索。";
        // The semantic planner supplies the count. Internal text about selecting one anchor
        // must never override it through a regex that mistakes that anchor for the result count.
        int bounded = FashionRequestedResultCount.capReplacement(
                com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics.requestsReplacement(AgentSessionContext.currentRoutePlan()),
                limit, userId.startsWith("storefront:") ? 6 : FashionRequestedResultCount.DEFAULT_LIMIT,
                FashionRequestedResultCount.MAX_LIMIT, selections.currentRecommendation(userId)
                        .map(value->value.options().size()).orElse(0));
        FashionExternalScenarioContext scenario = new FashionExternalScenarioContext(
                city, targetTime, trustedWeather(userId, city, weatherSummary),
                list(occasionTag), list(seasonTag), list(styleTag), fitCode);
        trace.toolCall("recommend_external_companion_garments",
                "target=" + safe(targetCategoryCode) + ", city=" + safe(city) + ", limit=" + bounded);
        try {
            var hard=filters==null?new com.example.ykdsummer.fashion.domain.FashionCompanionFilters("",fitCode,styleTag,"","",java.util.Map.of(),java.util.Map.of()):filters;
            boolean replacement=com.example.ykdsummer.fashion.application.FashionRoutePlanSemantics.requestsReplacement(AgentSessionContext.currentRoutePlan());
            var excluded=replacement?selections.currentRecommendation(userId).map(r->r.options().stream()
                .map(FashionExternalSelectionStore.RecommendationOption::candidateCode).collect(java.util.stream.Collectors.toSet())).orElse(java.util.Set.of()):java.util.Set.<String>of();
            FashionExternalCompanionRecommendationResult result = hard.equals(com.example.ykdsummer.fashion.domain.FashionCompanionFilters.empty())&&!replacement
                ? recommendations.recommend(userId,targetCategoryCode,scenario,bounded)
                : recommendations.recommend(userId,targetCategoryCode,scenario,bounded,excluded,hard);
            if (result.anchor() == null) {
                String response = "当前没有解析到你引用的外部真实衣物，不能根据文字猜测锚点。请先引用我刚发出的那张外部衣服图片，再说要搭配上衣或下装。";
                trace.toolResult("recommend_external_companion_garments", response);
                return response;
            }
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "recommend_external_companion_garments", "EXTERNAL_CANDIDATE", result.options().size()));
            if (!result.hasOptions()) {
                String response = "已识别你引用的真实外部单品，但在目标类别为 "
                        + safe(result.targetCategoryCode()) + " 的硬条件下没有找到可靠候选。没有用其他类别或概念图凑数；可以明确允许放宽场景或版型后再检索。";
                trace.toolResult("recommend_external_companion_garments", response);
                return response;
            }
            selections.openRecommendation(userId, result.recommendationId(), result.anchor().candidateCode(),
                    result.options().stream().map(option -> new FashionExternalSelectionStore.RecommendationOption(
                            option.rank(), option.candidate().candidateCode())).toList());
            int imageCount = addImages(result);
            String response = describe(result, imageCount);
            trace.toolResult("recommend_external_companion_garments", response);
            return response;
        } catch (RuntimeException failure) {
            trace.toolFailure("recommend_external_companion_garments", failure);
            return "外部搭配检索暂时不可用，没有创建虚假的搭配或生成任务，请稍后再试。";
        }
    }

    @Tool(name = "select_external_companion_garment", description = "锁定最近一次外部锚点搭配检索中的某一套方案。"
            + "只选择服务端已经返回的真实候选，不重新检索、不重新编造衣服；锁定后若要试穿，仍必须由用户明确提出。")
    public String selectExternalCompanionGarment(
            @ToolParam(required = true, description = "方案序号，只能是最近一次结果中的 1 到 10。") int optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能锁定外部搭配方案。";
        trace.toolCall("select_external_companion_garment", "rank=" + optionRank);
        String response = selections.selectOption(userId, optionRank)
                .map(selection -> {
                    artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                            "select_external_companion_garment", "SELECTED", 1));
                    return "已锁定外部搭配第" + selection.rank()
                            + "套真实候选。接下来如果要看无人物搭配图，请说‘把这套放一起看看’；"
                            + "如果要穿到人物模板上，请明确说‘穿到我身上看看’。";
                })
                .orElse("当前没有可按这个序号锁定的外部搭配方案，请先引用一件外部衣物并重新检索另一半。");
        trace.toolResult("select_external_companion_garment", response);
        return response;
    }

    @Tool(name = "compose_external_outfit_board", description = "把当前外部锚点和已检索到的真实搭配候选放在一起展示。"
            + "这是无人物的真实单品拼图，必须优先于通用生图；不会调用 Kitty，也不会改变衣服细节。"
            + "如果用户说‘这三个都要’，且没有指定序号，就为当前候选逐套生成真实拼图；如果已锁定某套则只生成该套。"
            + "只有用户明确要求穿到人物身上时，才进入人物试衣工具。")
    public String composeExternalOutfitBoard(
            @ToolParam(required = false, description = "可选方案序号；为空表示使用已锁定方案，未锁定时展示当前所有方案。")
            Integer optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return "当前会话身份不可用，暂时不能生成真实搭配板。";
        FashionExternalSelectionStore.Recommendation recommendation = selections.currentRecommendation(userId).orElse(null);
        FashionExternalSelectionRepository.Anchor anchorState = selections.currentAnchor(userId).orElse(null);
        if (recommendation == null || anchorState == null) {
            return "当前没有可生成的外部真实搭配方案，请先引用一件外部衣物并完成搭配检索。";
        }
        if (!recommendation.anchorCandidateCode().equals(anchorState.candidateCode())) {
            return "搭配锚点已变化，请重新选择互补单品后再生成搭配图。";
        }
        List<FashionExternalSelectionStore.RecommendationOption> selected = optionsToRender(recommendation, optionRank);
        if (selected.isEmpty()) return "没有找到对应的外部搭配方案，请先选择有效的方案序号。";
        trace.toolCall("compose_external_outfit_board", "count=" + selected.size());
        try {
            FashionExternalCandidate anchor = candidates.findByCandidateCode(anchorState.candidateCode()).orElse(null);
            if (anchor == null) return "当前引用的外部锚点已过期，不能生成虚假的搭配图，请重新引用衣物。";
            int rendered = 0;
            List<FashionSelectedOutfitStore.Option> composedOptions = new java.util.ArrayList<>();
            for (FashionExternalSelectionStore.RecommendationOption selectedOption : selected) {
                FashionExternalCandidate companion = candidates.findByCandidateCode(selectedOption.candidateCode()).orElse(null);
                if (companion == null) continue;
                Optional<byte[]> anchorBytes = candidates.image(anchor);
                Optional<byte[]> companionBytes = candidates.image(companion);
                if (anchorBytes.isEmpty() || companionBytes.isEmpty()) continue;
                byte[] board = OutfitBoardComposer.compose(List.of(
                        new OutfitBoardComposer.Source(anchor.categoryCode(), anchorBytes.get()),
                        new OutfitBoardComposer.Source(companion.categoryCode(), companionBytes.get())),
                        selectedOption.rank());
                artifacts.add(AiArtifact.transientImage(board,
                        "外部真实单品搭配板第" + selectedOption.rank() + "套；未调用生图"));
                composedOptions.add(new FashionSelectedOutfitStore.Option(selectedOption.rank(), List.of(
                        FashionCrossSourceCompanionService.externalGarment(anchor),
                        FashionCrossSourceCompanionService.externalGarment(companion)),
                        anchor.displayName() + " + " + companion.displayName(),
                        "EXTERNAL_CANDIDATE_PAIR", List.of("外部真实图片候选已生成并排搭配板")));
                rendered++;
            }
            FashionSelectedOutfitStore outfitStore = selectedOutfits;
            if (outfitStore != null && !composedOptions.isEmpty()) {
                outfitStore.open(userId, recommendation.recommendationId(), "EXTERNAL_CANDIDATE_PAIR",
                        composedOptions);
                outfitStore.markBoardsComposed(userId, composedOptions);
            }
            artifacts.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                    "compose_external_outfit_board", "EXTERNAL_CANDIDATE", rendered));
            String response = rendered == 0
                    ? "当前候选的真实图片暂时不可用，未生成概念图冒充结果。"
                    : "已生成 " + rendered + " 张外部真实单品搭配板：保留原始衣服图片，只做上下装并排展示，未调用 Kitty。实际衣物："
                        + composedOptions.stream().map(FashionSelectedOutfitStore.Option::summary).collect(java.util.stream.Collectors.joining("；"));
            trace.toolResult("compose_external_outfit_board", response);
            return response;
        } catch (RuntimeException failure) {
            trace.toolFailure("compose_external_outfit_board", failure);
            return "真实单品搭配板生成失败，没有退化为概念生图，请稍后再试。";
        }
    }

    private static List<FashionExternalSelectionStore.RecommendationOption> optionsToRender(
            FashionExternalSelectionStore.Recommendation recommendation, Integer optionRank) {
        if (optionRank != null && optionRank > 0) {
            return recommendation.options().stream()
                    .filter(option -> option.rank() == optionRank).toList();
        }
        if (recommendation.selectedRank() != null) {
            return recommendation.options().stream()
                    .filter(option -> option.rank() == recommendation.selectedRank()).toList();
        }
        return recommendation.options();
    }

    private int addImages(FashionExternalCompanionRecommendationResult result) {
        int count = 0;
        for (Option option : result.options()) {
            FashionExternalCandidate candidate = option.candidate();
            Optional<byte[]> bytes = candidates.image(candidate);
            if (bytes.isPresent()) {
                artifacts.add(AiArtifact.selectableImage(bytes.get(),
                        candidate.displayLabel()+"；外部真实候选搭配第" + option.rank() + "套；未生成人物效果",
                        candidate.imageAssetId(), candidate.imageAssetVersion(), option.rank(),
                        AiArtifact.SelectionAction.externalCompanion(
                                result.recommendationId(), candidate.candidateCode(), option.rank())));
                count++;
            }
        }
        return count;
    }

    private static String describe(FashionExternalCompanionRecommendationResult result, int imageCount) {
        String target = safe(result.targetCategoryCode());
        StringBuilder text = new StringBuilder("已根据你引用的真实外部单品，服务端只检索了 ")
                .append(target).append("，返回 ").append(result.options().size()).append(" 个搭配候选：\n");
        for (Option option : result.options()) {
            FashionExternalCandidate candidate = option.candidate();
            text.append("第").append(option.rank()).append("套：")
                    .append(safe(candidate.displayLabel())).append("，类目 ")
                    .append(safe(candidate.subCategoryCode()));
            if (!candidate.colorPrimary().isBlank()) text.append("，颜色 ").append(candidate.colorPrimary());
            if (!option.evidence().isEmpty()) text.append("；依据 ").append(String.join("、", option.evidence()));
            text.append('\n');
        }
        text.append("以上均为外部纯净数据集的真实外部单品图片，不是实时商品，也没有调用 Kitty 生图；本轮已附带 ")
                .append(imageCount).append(" 张真实候选图。请先选择方案，再决定是否做无人物拼图或人物试穿。");
        return text.toString();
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
