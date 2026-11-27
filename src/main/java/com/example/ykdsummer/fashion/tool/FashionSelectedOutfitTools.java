package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.AiTool;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import java.util.List;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** Selection and real-board display shared by personal, external, and mixed outfits. */
@Component
public class FashionSelectedOutfitTools implements AiTool {
    private final FashionSelectedOutfitStore selections;
    private final FashionSelectedOutfitService boards;
    private final ToolArtifactCollector artifacts;
    private final AiTraceLogger trace;
    private volatile TemporaryGarmentReferenceStore temporaryGarmentReferences;
    private volatile LocalImageAssetStore imageStore;

    public FashionSelectedOutfitTools(
            FashionSelectedOutfitStore selections,
            FashionSelectedOutfitService boards,
            ToolArtifactCollector artifacts,
            AiTraceLogger trace
    ) {
        this.selections = selections;
        this.boards = boards;
        this.artifacts = artifacts;
        this.trace = trace;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTemporaryGarmentReferences(TemporaryGarmentReferenceStore references) {
        this.temporaryGarmentReferences = references;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setImageStore(LocalImageAssetStore imageStore) {
        this.imageStore = imageStore;
    }

    @Tool(name = "select_current_outfit", description =
            "用户明确选择最近一次个人、外部或跨来源推荐中的第1/2/3套时优先调用。"
            + "它只锁定服务端已有的真实方案和固定图片版本，不重新检索、不替换衣服、不自动换装。"
            + "如果内部上下文显示正在选上一轮临时衣物候选，必须原样传入对应 selectionSessionId。")
    public String selectCurrentOutfit(
            @ToolParam(required = true, description = "用户选择的方案序号，1 到 10。") int optionRank,
            @ToolParam(required = false, description = "临时候选选择会话 ID，只能逐字取自内部上下文。")
            String selectionSessionId
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        if (temporaryCandidateSelectionPending(userId)
                && !explicitPersonalOutfitRequest()) {
            TemporaryGarmentReferenceStore references = temporaryGarmentReferences;
            LocalImageAssetStore images = imageStore;
            if (selectionSessionId == null || selectionSessionId.isBlank()) {
                return "上一轮临时候选会话标识已失效，请重新展示候选图片后再选择。";
            }
            if (references != null && images != null) {
                var temporary = references.selectPending(userId, optionRank, images, selectionSessionId);
                if (temporary.isPresent()) {
                    String corrected = "已记住你选择的第" + optionRank + "个临时衣物候选："
                            + temporary.get().description()
                            + "。它不属于个人衣橱；接下来可以继续说“把刚才的上衣和它放一起看看”。";
                    trace.toolCall("select_temporary_garment_candidate", "rank=" + optionRank
                            + ",autoCorrectedFrom=select_current_outfit");
                    artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                            "select_temporary_garment_candidate", "SELECTED", 1));
                    trace.toolResult("select_temporary_garment_candidate", corrected);
                    return corrected;
                }
                var external = references.selectExternalCandidate(
                        userId, optionRank, images, selectionSessionId);
                if (external.isPresent()) {
                    String corrected = "已记住你选择的第" + optionRank + "个外部候选："
                            + external.get().displayName()
                            + "。它不属于个人衣橱；接下来可以继续说“把刚才的上衣和它放一起看看”。";
                    trace.toolCall("select_temporary_garment_candidate", "rank=" + optionRank
                            + ",autoCorrectedFrom=select_current_outfit");
                    artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                            "select_temporary_garment_candidate", "SELECTED", 1));
                    trace.toolResult("select_temporary_garment_candidate", corrected);
                    return corrected;
                }
            }
            String expired = "上一轮临时候选已经过期或找不到了，请重新发送图片并重新检索。";
            trace.toolResult("select_temporary_garment_candidate", expired);
            return expired;
        }
        trace.toolCall("select_current_outfit", "rank=" + optionRank);
        String result = selections.select(userId, optionRank)
                .map(selection -> {
                    artifacts.recordEvidence(ToolExecutionEvidence.stateChanged(
                            "select_current_outfit", "SELECTED", 1));
                    recordSourceEvidence(artifacts,"select_current_outfit",List.of(selection.option()));
                    com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("OUTFIT_SELECTION_VERIFIED",java.util.Map.of(
                        "recommendationId",selection.recommendationId(),"rank",selection.option().rank(),
                        "identity",FashionSelectedOutfitStore.identityKey(selection.option()),"garments",selection.option().garments()));
                    return "已选中第" + selection.option().rank() + "套："
                            + selection.option().summary()
                            + "。想再看拼图就说“放一起看看”，想试穿就说“穿到我身上看看”。";
                })
                .orElse("我还没有找到这套方案。先让我推荐一组，再告诉我选第几套。");
        trace.toolResult("select_current_outfit", result);
        return result;
    }

    static void recordSourceEvidence(com.example.ykdsummer.ai.tool.ToolArtifactCollector artifacts,String tool,List<FashionSelectedOutfitStore.Option> options){
        options.stream().flatMap(option->option.garments().stream()).collect(java.util.stream.Collectors.groupingBy(
            FashionSelectedOutfitStore.Garment::scope,java.util.stream.Collectors.counting()))
            .forEach((source,count)->{if(java.util.Set.of("PERSONAL_WARDROBE","EXTERNAL_CANDIDATE","PUBLIC_REFERENCE").contains(source))
                artifacts.recordEvidence(ToolExecutionEvidence.sourceVerified(tool,source,count.intValue()));});
    }

    /** Source-compatible helper for tests and non-LLM callers; routed tool calls must carry the session ID. */
    public String selectCurrentOutfit(int optionRank) {
        TemporaryGarmentReferenceStore references = temporaryGarmentReferences;
        String sessionId = references == null ? ""
                : references.currentSessionId(currentUser()).orElse("");
        return selectCurrentOutfit(optionRank, sessionId);
    }

    @Tool(name = "show_selected_outfit_board", description =
            "用户要求把最近真实推荐‘放一起看看、发拼图、看看这套’时调用。"
            + "只读取已保存的真实单品及固定图片版本并排版，不调用 Kitty、不改变服装细节。"
            + "可指定第几套；未指定且已有选择时只发已选方案，否则发当前已返回的全部方案（最多10套）。")
    public String showSelectedOutfitBoard(
            @ToolParam(required = false, description = "可选方案序号；留空按当前选择或展示全部。") Integer optionRank
    ) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        if (temporaryMixedStateActive(userId)
                && !explicitPersonalOutfitRequest()) {
            String blocked = "当前上下文是临时上传衣物和外部候选，请调用临时搭配板工具，不能发送旧的个人衣橱方案。";
            trace.toolResult("show_selected_outfit_board", blocked);
            return blocked;
        }
        FashionSelectedOutfitStore.Recommendation current = selections.current(userId).orElse(null);
        if (current == null) return "当前没有可展示的真实穿搭方案，请先完成一次个人或外部推荐。";
        List<FashionSelectedOutfitStore.Option> options = options(current, optionRank);
        if (options.isEmpty()) return "当前没有这个序号的真实穿搭方案。";
        trace.toolCall("show_selected_outfit_board", "count=" + options.size());
        try {
            List<FashionSelectedOutfitService.TransientBoard> composed = boards.composeTransientAll(options);
            for (int index = 0; index < composed.size(); index++) {
                FashionSelectedOutfitStore.Option option = options.get(index);
                artifacts.add(AiArtifact.image(composed.get(index).bytes(),
                        "真实单品拼接第" + option.rank() + "套；来源=" + sources(option),
                        "", 0));
            }
            selections.markBoardsComposed(userId, options);
            recordSourceEvidence(artifacts,"show_selected_outfit_board",options);
            String result = "我把 " + composed.size() + " 张真实单品拼接图发给你了，来源是 "
                    + options.stream().map(FashionSelectedOutfitTools::sources).distinct()
                    .reduce((left, right) -> left + "、" + right).orElse("已确认来源") + "。";
            trace.toolResult("show_selected_outfit_board", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("show_selected_outfit_board", failure);
            return "这次没能读取搭配图，稍后再试一次。";
        }
    }

    /** Board-only cross-option slot swap used for phrases such as “把第4套上衣换到第2套”。 */
    public String showSwappedOutfitBoard(int targetRank, int sourceRank, String garmentRole) {
        String userId = currentUser();
        if (userId == null) return unavailable();
        String role = normalizedRole(garmentRole);
        if (role.isBlank()) return "我没有识别出要替换的衣物部位，请说明是上衣、下装还是外套。";
        FashionSelectedOutfitStore.Replacement replacement = selections
                .replaceOptionGarmentFromOption(userId, targetRank, sourceRank, role)
                .orElse(null);
        if (replacement == null) {
            return "我没有找到可在第" + targetRank + "套和第" + sourceRank
                    + "套之间替换的" + roleLabel(role) + "，暂时没有改动原方案。";
        }
        FashionSelectedOutfitStore.Option updated = replacement.option();
        trace.toolCall("show_selected_outfit_board",
                "target=" + targetRank + ",source=" + sourceRank + ",role=" + role + ",count=1");
        try {
            List<FashionSelectedOutfitService.TransientBoard> composed = boards
                    .composeTransientAll(List.of(updated));
            if (composed.isEmpty()) return "搭配已经更新，但暂时没有生成新的组图。";
            artifacts.add(AiArtifact.image(composed.getFirst().bytes(),
                    "局部替换后的真实单品拼接图，第" + targetRank + "套；替换"
                            + roleLabel(role) + "，来源=" + sources(updated), "", 0));
            String result = "已把第" + sourceRank + "套的" + roleLabel(role) + "替换到第"
                    + targetRank + "套，其他衣物保持不变；新的真实组图已经发给你。";
            trace.toolResult("show_selected_outfit_board", result);
            return result;
        } catch (RuntimeException failure) {
            trace.toolFailure("show_selected_outfit_board", failure);
            return "搭配已经更新，但新的组图暂时生成失败，没有生成真人换装图。";
        }
    }

    private static List<FashionSelectedOutfitStore.Option> options(
            FashionSelectedOutfitStore.Recommendation current, Integer requested
    ) {
        if (requested != null && requested > 0) {
            return current.options().stream().filter(option -> option.rank() == requested).toList();
        }
        if (current.selectedRank() != null) {
            return current.options().stream()
                    .filter(option -> option.rank() == current.selectedRank()).toList();
        }
        return current.options();
    }

    private static String sources(FashionSelectedOutfitStore.Option option) {
        return option.garments().stream().map(garment -> switch (garment.scope()) {
            case "PERSONAL_WARDROBE" -> "个人衣柜";
            case "EXTERNAL_CANDIDATE" -> "外部候选";
            default -> garment.scope();
        }).distinct().reduce((left, right) -> left + "+" + right).orElse("未知");
    }

    private static String normalizedRole(String value) {
        String safe = value == null ? "" : value.strip().toUpperCase(java.util.Locale.ROOT);
        return switch (safe) {
            case "上衣", "TOP", "T_SHIRT", "SHIRT", "KNITWEAR" -> "TOP";
            case "下装", "下衣", "裤子", "BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT" -> "BOTTOM";
            case "外套", "OUTERWEAR", "JACKET" -> "OUTERWEAR";
            default -> safe;
        };
    }

    private static String roleLabel(String role) {
        return switch (normalizedRole(role)) {
            case "TOP" -> "上衣";
            case "BOTTOM" -> "下装";
            case "OUTERWEAR" -> "外套";
            default -> role;
        };
    }

    private boolean temporaryCandidateSelectionPending(String userId) {
        TemporaryGarmentReferenceStore references = temporaryGarmentReferences;
        LocalImageAssetStore images = imageStore;
        return references != null && images != null
                && references.hasPendingSelection(userId, images);
    }

    private boolean temporaryMixedStateActive(String userId) {
        TemporaryGarmentReferenceStore references = temporaryGarmentReferences;
        LocalImageAssetStore images = imageStore;
        return references != null && images != null
                && references.selectionState(userId, images)
                != TemporaryGarmentReferenceStore.SelectionState.NONE;
    }

    private static boolean explicitPersonalOutfitRequest() {
        var routePlan = AgentSessionContext.currentRoutePlan();
        return routePlan != null && "PERSONAL_WARDROBE".equalsIgnoreCase(routePlan.source());
    }

    private String currentUser() {
        String userId = artifacts.userId();
        return userId == null || userId.isBlank() || "unknown".equalsIgnoreCase(userId) ? null : userId;
    }

    private static String unavailable() {
        return "当前会话身份不可用，暂时不能操作穿搭方案。";
    }
}
