package com.example.ykdsummer.localchat;

import com.example.ykdsummer.bot.service.ILinkReply;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/** Executes explicit UI workflow transitions; free-form user language still goes through the LLM planner. */
@Service
public class LocalChatWorkflowActionService {
    /** Revisit exact candidates without invalidating a selected photo-based outfit. */
    public Result continueBrowsing(String userId) {
        var reply=candidates.restoreTemporaryCandidates(userId,true).orElse(null);
        return reply==null?Result.rejected("刚才的候选暂时不可用，搭配仍保留。",409)
            :new Result(true,"回到选款",reply,200);
    }
    private static final Map<String, Action> ACTIONS = Map.of(
            "MAKE_BOARD", new Action("看搭配效果", "请根据当前已选中的服装候选和会话里的搭配锚点，执行可用的搭配板工作流并展示真实图片。若必要衣物或图片引用已经失效，请先说明并追问补充。"),
            "TRY_ON", new Action("看我穿上的效果", "用户在查看搭配图后明确点击试穿。只对当前已锁定的这一套执行试穿；优先使用当前会话已授权的人物模板，不得更换衣物或人物。"),
            "TRY_ON_PHOTO", new Action("上传全身照试穿", "顾客确认试穿当前搭配。请上传一张清晰的全身照，收到后会自动试穿当前这套搭配。侧身也可接受，不要求正脸或脚下留白。"),
            "CANCEL_TRY_ON", new Action("暂不试穿", "顾客暂时不需要试穿，结束当前等待照片的试穿流程，保留搭配结果。"),
            "MORE_OPTIONS", new Action("换一批", "请保持用户当前已选中的搭配锚点和本轮明确表达的喜好，重新检索六件不同候选，候选不足则按实际数量返回；避免再次发送本轮已展示或已明确不喜欢的完全相同单品；如果锚点已经过期或无法确定，请先说明。"),
            "BACK_TO_CANDIDATES", new Action("重新选一件", "返回当前搭配对应的原始候选页，不要重新搜索或替换图片。"),
            "PREVIOUS_BATCH", new Action("上一批", "返回用户上一页看过的原始候选，不要重新搜索或更改搭配锚点。"),
            "FIND_COMPANION", new Action("找互补单品", "用户已通过网页结构化操作选中一件已核验的外部服装候选。请使用当前 RoutePlan 上下文中的确切候选作为锚点，从可用图片/描述候选集中检索另一类别的互补单品；若锚点为上衣则找下装，若锚点为下装则找上衣。优先直接提供六件有差异的真实候选及可选图片，候选不足则按实际数量返回，不要追问可选风格或预算，也不要声称候选有价格、库存或购买链接；只有锚点类别缺失或目标确有歧义时才追问。"),
            "LIKE", new Action("喜欢这类风格", "用户明确对刚选中的搭配表达喜欢。服务端可能已依据候选的已验证目录属性沉淀低权重偏好；只确认本次反馈，并告知用户可继续生成搭配图、试穿或调整。不要猜测未提供的偏好属性。"),
            "DISLIKE", new Action("这套不适合我", "用户明确对刚选中的搭配表达不喜欢。只确认本次会话反馈，并告知用户可返回候选或换一批；不要猜测用户不喜欢的具体颜色或款式，也不要写入长期偏好。"));

    private final LocalChatCandidateActionService candidates;
    private final LocalChatIngressService ingress;
    private final LocalChatPreferenceCaptureService preferenceCapture;
    private volatile com.example.ykdsummer.storefront.StorefrontTemporaryBoardService temporaryBoards;
    private volatile com.example.ykdsummer.storefront.StorefrontCatalogBoardService catalogBoards;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setCatalogBoards(com.example.ykdsummer.storefront.StorefrontCatalogBoardService boards){catalogBoards=boards;}

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTemporaryBoards(com.example.ykdsummer.storefront.StorefrontTemporaryBoardService boards) {
        temporaryBoards = boards;
    }

    public LocalChatWorkflowActionService(LocalChatCandidateActionService candidates, LocalChatIngressService ingress) {
        this(candidates, ingress, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public LocalChatWorkflowActionService(LocalChatCandidateActionService candidates, LocalChatIngressService ingress,
                                          LocalChatPreferenceCaptureService preferenceCapture) {
        this.candidates = candidates;
        this.ingress = ingress;
        this.preferenceCapture = preferenceCapture;
    }

    public Result execute(String userId, String actionId) {
        return execute(userId, actionId, null);
    }

    /** Human-readable text for the storefront timeline; never expose protocol action IDs there. */
    public static String displayLabel(String actionId) {
        if (actionId == null || actionId.isBlank()) return "继续";
        if (actionId.startsWith("RESTORE_OUTFIT|")) return "恢复以前的搭配";
        if (actionId.startsWith("MESSAGE_RETRY|")) return "按原要求重试";
        if (actionId.startsWith("QUOTE_CHOOSE|")) return "使用这件引用衣物";
        if ("NEXT_BATCH".equals(actionId)) return "下一批看过的衣服";
        String normalized = actionId.strip();
        Action action = ACTIONS.get(normalized);
        if (action != null) return action.label();
        return ACTIONS.values().stream().map(Action::label).anyMatch(normalized::equals)
                ? normalized : "继续";
    }

    public Result execute(String userId, String actionId, String requestId) {
        return execute(userId, actionId, requestId, "");
    }

    public Result execute(String userId, String actionId, String requestId, String sessionContext) {
        String normalizedActionId = actionId == null ? "" : actionId.strip();
        Action action = "NEXT_BATCH".equals(normalizedActionId) ? new Action("下一批看过的衣服", "返回已展示的下一批候选") : ACTIONS.get(normalizedActionId);
        if (action == null) return Result.rejected("这个操作暂不支持，请重新选择候选。", 400);
        // Refreshing a verified photo candidate page is valid before the customer picks a
        // complementary item. Its owned, unexpired anchor is checked by the batch store.
        boolean pendingTemporaryRefresh = "MORE_OPTIONS".equals(normalizedActionId)
                && candidates.hasCurrentTemporaryBatch(userId);
        if (!candidates.hasSelectedCandidate(userId) && !pendingTemporaryRefresh
                && !List.of("PREVIOUS_BATCH","NEXT_BATCH").contains(normalizedActionId)) {
            return Result.rejected("当前没有仍有效的已选候选，请重新获取并选择一件。", 409);
        }
        if ("TRY_ON".equals(normalizedActionId) && candidates.selectedTemporaryOutfit(userId)
                && !candidates.selectedTemporaryBoardReady(userId)) {
            return Result.rejected("先生成并查看当前这套搭配图，再开始试穿。", 409);
        }
        // The customer has already selected both exact items. A structured button does not
        // need another LLM decision about whether to compose this verified pair.
        if ("MAKE_BOARD".equals(normalizedActionId) && temporaryBoards != null
                && temporaryBoards.supports(userId)) {
            try { return temporaryBoards.compose(userId); }
            catch (RuntimeException unavailable) {
                return Result.failed("搭配图暂时没完成，你选中的衣服已保留，可以重试。", 503);
            }
        }
        if ("MAKE_BOARD".equals(normalizedActionId) && catalogBoards != null && catalogBoards.supports(userId)) {
            try{return catalogBoards.compose(userId);}
            catch(RuntimeException unavailable){return Result.failed("搭配图暂时没完成，你选中的衣服已保留，可以重试。",503);}
        }
        if ("BACK_TO_CANDIDATES".equals(normalizedActionId)
                || "PREVIOUS_BATCH".equals(normalizedActionId) || "NEXT_BATCH".equals(normalizedActionId)) {
            if ("BACK_TO_CANDIDATES".equals(normalizedActionId)) {
                var outfits = candidates.restoreExternalOutfitCandidates(userId);
                if (outfits.isPresent()) return new Result(true, action.label(), outfits.get(), 200);
            }
            ILinkReply previous = "NEXT_BATCH".equals(normalizedActionId)
                    ? candidates.restoreNextTemporaryCandidates(userId).orElse(null) : "PREVIOUS_BATCH".equals(normalizedActionId)
                    ? candidates.restorePreviousTemporaryCandidates(userId).orElse(null)
                    : candidates.restoreTemporaryCandidates(userId).orElse(null);
            if (previous != null) return new Result(true, action.label(), previous, 200);
            if (!"BACK_TO_CANDIDATES".equals(normalizedActionId) && candidates.hasCurrentTemporaryBatch(userId)) {
                String boundary = "NEXT_BATCH".equals(normalizedActionId)
                        ? "已经是最后一批看过的衣服了。想看新衣服，请点“换一批”。"
                        : "已经是第一批衣服了，当前候选仍保留；也可以点“换一批”。";
                return new Result(false, boundary, new ILinkReply.Text(boundary), 200);
            }
            return Result.rejected("刚才那批候选已过期，请换一批重新查看。", 409);
        }
        Action requestedAction = action;
        String outfitContext = "MORE_OPTIONS".equals(normalizedActionId) ? java.util.Objects.toString(candidates.externalOutfitSearchContext(userId),"") : "";
        if (!outfitContext.isBlank()) {
            requestedAction = new Action("换一批搭配", "用户要换一批外部完整穿搭，继续遵守既有分部位条件，调用find_external_outfits，"
                    + "不要改成给某一件找互补单品。" + outfitContext);
        }
        if (sessionContext != null && !sessionContext.isBlank()) {
            requestedAction = new Action(requestedAction.label(), requestedAction.agentInstruction() + "\n\n" + sessionContext.strip());
        }
        boolean temporaryDislike = "DISLIKE".equals(normalizedActionId)
                && candidates.selectedTemporaryOutfit(userId);
        if ("DISLIKE".equals(normalizedActionId)) {
            boolean recorded = !temporaryDislike || candidates.recordTemporarySessionDislike(userId);
            String message = temporaryDislike && !recorded
                    ? "我记下你不喜欢这套了；本轮临时反馈没有保存成功，也不会写入长期偏好。可以返回候选或换一批。"
                    : "记下了：你不喜欢当前这套。我只在本轮对话里参考这条反馈，不会写入长期偏好。你可以返回候选或换一批。";
            return new Result(true, action.label(), new ILinkReply.Text(message), 200);
        }
        if ("LIKE".equals(normalizedActionId) && userId != null && userId.startsWith("storefront:")) {
            candidates.recordTemporarySessionLike(userId);
            return new Result(true, action.label(), new ILinkReply.Text(
                    "好，我会在这次选衣服时参考你喜欢这类风格。你可以先看看搭配效果，也可以继续挑。"), 200);
        }
        if (preferenceCapture != null && "LIKE".equals(normalizedActionId)) {
            try {
                LocalChatPreferenceCaptureService.CaptureResult capture = preferenceCapture
                        .recordSelectedExternalCandidate(userId, "POSITIVE");
                String status = capture.recorded()
                        ? " 服务端已根据当前候选的目录属性记录了低权重长期偏好。"
                        : " 当前候选没有足够的持久目录属性，因此只记录本次反馈，不更新长期属性偏好。";
                requestedAction = new Action(action.label(), action.agentInstruction() + status
                        + "不得把未提供的字段推断为用户偏好。");
            } catch (RuntimeException failure) {
                return Result.failed("偏好反馈暂时没有保存，当前会话已保留；可以稍后重试。", 503);
            }
        }
        ILinkReply reply;
        try {
            reply = requestId == null
                    ? ingress.submit(userId, requestedAction.agentInstruction(), List.of())
                    : ingress.submit(userId, requestedAction.agentInstruction(), List.of(), requestId);
        } catch (RuntimeException failure) {
            return Result.failed("操作暂时没有完成。当前会话已保留，可以稍后重试。", 503);
        }
        return new Result(true, action.label(), reply, 200);
    }

    private record Action(String label, String agentInstruction) { }

    public record Result(boolean accepted, String message, ILinkReply reply, int statusCode) {
        private static Result rejected(String message, int status) { return new Result(false, message, null, status); }
        private static Result failed(String message, int status) { return new Result(false, message, null, status); }
    }
}
