package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.service.AiChatService.AssistantAnswer;
import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.fashion.domain.FashionFollowUpIntent;
import com.example.ykdsummer.fashion.domain.FashionRequestIntent;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;

/** Guarantees a visual response for an explicit request to view the current whole wardrobe. */
@ConditionalOnBean(FashionVisualPreviewTools.class)
public class FashionWardrobeVisualCommandHandler {
    private static final Pattern WARDROBE_WORD = Pattern.compile("(?is).*(衣橱|衣柜).*");
    private static final Pattern VISUAL_WORD = Pattern.compile("(?is).*(图片|照片|展示|显示|发我看|给我看|看一下).*");
    private static final Pattern GENERIC_VISUAL_REQUEST = Pattern.compile(
            "(?is)^(?:帮我|请|麻烦)?(?:展示|显示|发我看|给我看|看一下)(?:下)?[。！？!?]*$");
    private static final Pattern NEGATED_WARDROBE = Pattern.compile(
            "(?is).*(?:不要|不用|不看|别看|排除).{0,8}(?:衣橱|衣柜).*");
    private static final Pattern OUTFIT_TASK = Pattern.compile(
            "(?is).*(?:搭一套|配一套|搭配|穿搭|推荐一套|真实拼图|"
                    + "(?:搭|配|推荐|找|选|来|看)\\s*(?:10|[1-9]|一|二|两|三|四|五|六|七|八|九|十)\\s*套).*");
    private static final Pattern FILTERED_ITEM_REQUEST = Pattern.compile(
            "(?is).*(?:找|搜|筛选|有没有).*(?:上衣|下装|裤|裙|外套|鞋|帽|包|衣服).*");
    private static final Pattern PREVIEW_ITEM_REQUEST = Pattern.compile(
            "(?is).*(?:刚才|上一轮|结果|图片|那张).*(?:第?二条|第二件|第2条|第2件).*(?:发我看|给我看|看看|显示|编号).*");
    private final FashionVisualPreviewTools previews;
    private final AiTraceLogger trace;

    @Autowired
    public FashionWardrobeVisualCommandHandler(FashionVisualPreviewTools previews, AiTraceLogger trace) {
        this.previews = previews;
        this.trace = trace;
    }

    FashionWardrobeVisualCommandHandler(FashionVisualPreviewTools previews) {
        this(previews, AiTraceLogger.disabled());
    }

    /** Leaves filtered or ambiguous clothing queries to the normal Agent and its full filter tool schema. */
    public Optional<AssistantAnswer> handle(String externalUserId, String message) {
        return handle(externalUserId, message, List.of());
    }

    /** A short follow-up such as “帮我展示下” is safe only after the immediately preceding context mentioned wardrobe. */
    public Optional<AssistantAnswer> handle(
            String externalUserId, String message, List<ConversationMessage> recentConversation
    ) {
        String text = message == null ? "" : message.strip();
        boolean delegatedFashionTask = FashionRequestIntent.parse(text).wardrobeIntake()
                || FashionFollowUpIntent.requestsExternal(text)
                || NEGATED_WARDROBE.matcher(text).matches()
                || OUTFIT_TASK.matcher(text).matches()
                || FILTERED_ITEM_REQUEST.matcher(text).matches();
        boolean explicitWardrobeRequest = !delegatedFashionTask
                && WARDROBE_WORD.matcher(text).matches()
                && VISUAL_WORD.matcher(text).matches();
        boolean currentRecommendationRequest = FashionVisualPreviewTools.referencesCurrentRecommendation(text);
        boolean previewItemRequest = PREVIEW_ITEM_REQUEST.matcher(text).matches();
        boolean contextualFollowUp = GENERIC_VISUAL_REQUEST.matcher(text).matches()
                && mentionsWardrobe(recentConversation);
        if (externalUserId == null || externalUserId.isBlank()
                || (!explicitWardrobeRequest && !contextualFollowUp && !currentRecommendationRequest
                && !previewItemRequest)) {
            return Optional.empty();
        }
        if (previewItemRequest) {
            FashionVisualPreviewTools.WardrobeDisplay display = previews.prepareSelectedWardrobePreview(
                    externalUserId, 1, "右上");
            return Optional.of(new AssistantAnswer(display.message(), display.artifacts()));
        }
        if (currentRecommendationRequest) {
            trace.toolCall("show_current_recommended_wardrobe_items", "deterministic=true, pinned=true");
            try {
                FashionVisualPreviewTools.WardrobeDisplay display = previews.prepareCurrentRecommendationDisplay(
                        externalUserId);
                trace.toolResult("show_current_recommended_wardrobe_items", display.message());
                return Optional.of(new AssistantAnswer(display.message(), display.artifacts()));
            } catch (RuntimeException failure) {
                trace.toolFailure("show_current_recommended_wardrobe_items", failure);
                throw failure;
            }
        }
        boolean replacement = FashionFollowUpIntent.requestsReplacement(text);
        trace.toolCall("show_wardrobe_items", "deterministic=true, criteria=全部单品, limit=20, replacement=" + replacement);
        try {
            FashionVisualPreviewTools.WardrobeDisplay display = previews.prepareWardrobeDisplay(
                    externalUserId, WardrobeSearchCriteria.from(null, null, null, null, null, null, null, null), 20,
                    replacement);
            trace.toolResult("show_wardrobe_items", display.message());
            return Optional.of(new AssistantAnswer(display.message(), display.artifacts()));
        } catch (RuntimeException failure) {
            trace.toolFailure("show_wardrobe_items", failure);
            throw failure;
        }
    }

    private static boolean mentionsWardrobe(List<ConversationMessage> values) {
        if (values == null || values.isEmpty()) return false;
        int start = Math.max(0, values.size() - 4);
        return values.subList(start, values.size()).stream()
                .map(ConversationMessage::text)
                .filter(value -> value != null)
                .anyMatch(value -> WARDROBE_WORD.matcher(value).matches());
    }
}
