package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.application.FashionDatasetCandidateService;
import com.example.ykdsummer.fashion.application.FashionExternalCompanionRecommendationService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionSearchContext;
import com.example.ykdsummer.fashion.application.FashionSearchContextStore;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.fashion.domain.FashionCandidateSnapshot;
import com.example.ykdsummer.fashion.domain.FashionExternalScenarioContext;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Explicit storefront browsing controls. Free text continues through the LLM planner. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontBrowseService {
    private com.example.ykdsummer.fashion.application.FashionRecommendationPreferences preferenceInputs;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPreferenceInputs(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences value) {
        preferenceInputs = value;
    }
    private final StorefrontTurnStore turns;
    private final FashionDatasetCandidateService candidates;
    private final FashionExternalCompanionRecommendationService companions;
    private final FashionExternalSelectionStore selections;
    private final FashionSearchContextStore searchContexts;

    public StorefrontBrowseService(StorefrontTurnStore turns, FashionDatasetCandidateService candidates,
            FashionExternalCompanionRecommendationService companions, FashionExternalSelectionStore selections,
            FashionSearchContextStore searchContexts) {
        this.turns = turns;
        this.candidates = candidates;
        this.companions = companions;
        this.selections = selections;
        this.searchContexts = searchContexts;
    }

    public boolean handles(String actionId) {
        return "MORE_OPTIONS".equals(actionId) || "PREVIOUS_BATCH".equals(actionId) || "NEXT_BATCH".equals(actionId);
    }

    public Result browse(String journeyId, String userId, String actionId) {
        List<Batch> history = history(journeyId);
        if (history.isEmpty()) return new Result("先找一批衣服，再继续浏览。", null);
        Batch active = history.getLast();
        int activeIndex = history.size() - 1;
        // The last candidate-bearing message can be a restored older batch.
        List<JsonNode> timeline = turns.timeline(journeyId);
        String lastId = selections.currentRecommendation(userId).map(FashionExternalSelectionStore.Recommendation::recommendationId)
            .orElseGet(()->lastBatchId(timeline));
        for (int index = 0; index < history.size(); index++) {
            if (history.get(index).id().equals(lastId)) activeIndex = index;
        }
        active = history.get(activeIndex);
        if ("PREVIOUS_BATCH".equals(actionId)) {
            if (activeIndex == 0) return new Result("已经是第一批了，可以继续看当前衣服。", null);
            return render(userId, history.get(activeIndex - 1), "已返回上一批，点击图片可放大，点下方圆形按钮才会选中。", true);
        }
        if ("NEXT_BATCH".equals(actionId)) {
            if (activeIndex >= history.size() - 1) return new Result("已经是最后一批了，可以换一批寻找新衣服。", null);
            return render(userId, history.get(activeIndex + 1), "已回到下一批看过的衣服。", true);
        }
        Set<String> shown = new HashSet<>();
        for (Batch batch : history) for (Choice choice : batch.choices()) shown.add(choice.code());
        FashionExternalCandidate first = candidates.findByCandidateCode(active.choices().getFirst().code()).orElse(null);
        if (first == null) return new Result("这批衣服的数据已不可用，请重新检索。", null);
        String category = first.categoryCode();
        List<FashionExternalCandidate> next;
        if ("EXTERNAL_COMPANION".equals(active.type())) {
            // The companion service retains the verified anchor and target category.
            var result = companions.recommend(userId, category,
                    new FashionExternalScenarioContext(null, null, null, List.of(), List.of(), List.of(), null),
                    6, shown);
            next = result.options().stream().map(option -> option.candidate()).toList();
        } else {
            FashionSearchContext context = searchContexts.last(userId).orElse(null);
            boolean sameCategory = context != null && (category.equalsIgnoreCase(context.categoryCode())
                    || ("TOP".equalsIgnoreCase(category) && "TOPS".equalsIgnoreCase(context.categoryCode()))
                    || ("BOTTOM".equalsIgnoreCase(category) && "BOTTOMS".equalsIgnoreCase(context.categoryCode())));
            FashionProductSearch request = new FashionProductSearch(
                    sameCategory ? context.keyword() : "", category,
                    sameCategory ? context.color() : null,
                    sameCategory && !context.styleTags().isEmpty() ? context.styleTags().getFirst() : null,
                    sameCategory && !context.seasonTags().isEmpty() ? context.seasonTags().getFirst() : null,
                    sameCategory && !context.occasionTags().isEmpty() ? context.occasionTags().getFirst() : null,
                    sameCategory ? context.fitCode() : null, null, null, 20);
            next = (preferenceInputs == null ? candidates.search(request)
                    : candidates.searchWithSemanticQuery(request, null, preferenceInputs.forUser(userId)).candidates()).stream()
                    .filter(candidate -> category.equalsIgnoreCase(candidate.categoryCode()))
                    .filter(candidate -> !shown.contains(candidate.candidateCode()))
                    .limit(6).toList();
        }
        if (next.isEmpty()) return new Result("本次检索暂未找到符合条件且未展示的可用图片候选。可以返回上一批，或调整颜色、版型、风格继续查找。", null);
        Batch newBatch = new Batch(UUID.randomUUID().toString(), active.type(), next.stream()
                .map(candidate -> new Choice(candidate.candidateCode(),FashionCandidateSnapshot.of(candidate, "browse"))).toList());
        return render(userId, newBatch, "这是一批不同的" + ("TOP".equalsIgnoreCase(category) ? "上衣" : "BOTTOM".equalsIgnoreCase(category) ? "下装" : "衣服")
                + "，已避开之前展示过的候选。点击图片可看细节，点圆形按钮可选中。", false);
    }

    /** Reopens only a recommendation actually shown in this journey, including after a process restart. */
    public boolean reactivate(String journeyId, String userId, String recommendationId) {
        if (recommendationId == null || recommendationId.isBlank()) return false;
        for (Batch batch : history(journeyId)) {
            if (batch.id().equals(recommendationId)) {
                var rejected=preferenceInputs==null?Set.<String>of():preferenceInputs.excludedForUser(userId);
                var prefs=preferenceInputs==null?List.<com.example.ykdsummer.fashion.domain.FashionUserPreference>of():preferenceInputs.forUser(userId);
                var eligible=options(batch).stream().filter(o->!rejected.contains(o.candidateCode())).filter(o->{
                    var choice=batch.choices().stream().filter(v->v.code().equals(o.candidateCode())).findFirst().orElseThrow();
                    var c=StorefrontCandidatePresentation.restore(candidates.findByCandidateCode(o.candidateCode()).orElse(null),choice.snapshot());
                    return c!=null && prefs.stream().noneMatch(p->"NEGATIVE".equals(p.polarity())&&!com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.isSoftNegative(p)&&com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.matches(c,p));
                }).toList();
                if(eligible.isEmpty())return false;
                selections.openRecommendation(userId,batch.id(),anchorFor(userId,batch),eligible);
                return true;
            }
        }
        return false;
    }

    private String anchorFor(String user,Batch batch) {
        return "EXTERNAL_COMPANION".equals(batch.type())?selections.currentAnchor(user).map(a->a.candidateCode()).orElse(""):"";
    }
    private Result render(String userId, Batch batch, String text, boolean restore) {
        List<byte[]> images = new ArrayList<>();
        List<String> descriptions = new ArrayList<>();
        List<Integer> ranks = new ArrayList<>();
        List<SelectionAction> actions = new ArrayList<>();
        List<FashionExternalSelectionStore.RecommendationOption> available = new ArrayList<>();
        int rank = 0;
        var rejected=preferenceInputs==null?Set.<String>of():preferenceInputs.excludedForUser(userId);
        var preferences=preferenceInputs==null?List.<com.example.ykdsummer.fashion.domain.FashionUserPreference>of():preferenceInputs.forUser(userId);
        for (Choice choice : batch.choices()) {
            if(rejected.contains(choice.code()))continue;
            FashionExternalCandidate candidate = candidates.findByCandidateCode(choice.code()).orElse(null);
            candidate=StorefrontCandidatePresentation.restore(candidate,choice.snapshot());
            if (candidate == null) continue;
            var checked=candidate;
            if(preferences.stream().anyMatch(p->"NEGATIVE".equals(p.polarity())&&!com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.isSoftNegative(p)
                &&com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.matches(checked,p)))continue;
            byte[] bytes = candidates.image(candidate).orElse(null);
            if (bytes == null) continue;
            rank++;
            images.add(bytes);
            descriptions.add(candidate.displayLabel());
            ranks.add(rank);
            actions.add("EXTERNAL_COMPANION".equals(batch.type())
                    ? SelectionAction.externalCompanion(batch.id(), candidate.candidateCode(), rank)
                    : SelectionAction.catalogCandidate(batch.id(), candidate.candidateCode(), rank));
            available.add(new FashionExternalSelectionStore.RecommendationOption(rank, candidate.candidateCode(),candidate.colorMatch()));
        }
        if (images.isEmpty()) return new Result("这批衣服已被你的反馈排除，或图片暂时不可用。可以换一批，或撤回之前的反馈再查看。", null);
        selections.openRecommendation(userId,batch.id(),anchorFor(userId,batch),available);
        return new Result(restore ? "已切换到看过的衣服。" : "已换一批。",
                new ILinkReply.ImageBatch(images, text, descriptions, ranks, actions));
    }

    private List<Batch> history(String journeyId) {
        LinkedHashMap<String, Batch> batches = new LinkedHashMap<>();
        for (JsonNode turn : turns.timeline(journeyId)) {
            if (!"assistant".equals(turn.path("role").asText())) continue;
            JsonNode attachments = turn.path("attachments");
            if (!attachments.isArray()) continue;
            String id = "";
            String type = "";
            List<Choice> choices = new ArrayList<>();
            for (JsonNode attachment : attachments) {
                JsonNode action = attachment.path("selectionAction");
                String candidateId = action.path("candidateId").asText("");
                String recommendationId = action.path("recommendationId").asText("");
                String actionType = action.path("type").asText("");
                if (!("CATALOG_CANDIDATE".equals(actionType) || "EXTERNAL_COMPANION".equals(actionType))
                        || recommendationId.isBlank() || candidateId.isBlank()) continue;
                if (id.isBlank()) { id = recommendationId; type = actionType; }
                if (id.equals(recommendationId) && type.equals(actionType)) choices.add(new Choice(candidateId,StorefrontCandidatePresentation.snapshot(attachment)));
            }
            if (!id.isBlank() && !choices.isEmpty()) batches.putIfAbsent(id, new Batch(id, type, List.copyOf(choices)));
        }
        return List.copyOf(batches.values());
    }

    private String lastBatchId(List<JsonNode> timeline) {
        for (int index = timeline.size() - 1; index >= 0; index--) {
            JsonNode attachments = timeline.get(index).path("attachments");
            if (!attachments.isArray()) continue;
            for (JsonNode attachment : attachments) {
                String id = attachment.path("selectionAction").path("recommendationId").asText("");
                if (!id.isBlank()) return id;
            }
        }
        return "";
    }

    private List<FashionExternalSelectionStore.RecommendationOption> options(Batch batch) {
        List<FashionExternalSelectionStore.RecommendationOption> values = new ArrayList<>();
        for (int index = 0; index < batch.choices().size(); index++) {
            values.add(new FashionExternalSelectionStore.RecommendationOption(index + 1, batch.choices().get(index).code(),batch.choices().get(index).snapshot()==null?null:batch.choices().get(index).snapshot().colorMatch()));
        }
        return values;
    }

    public record Result(String message, ILinkReply reply) { }
    private record Choice(String code,FashionCandidateSnapshot snapshot) { }
    private record Batch(String id, String type, List<Choice> choices) { }
}
