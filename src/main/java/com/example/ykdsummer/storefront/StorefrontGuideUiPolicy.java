package com.example.ykdsummer.storefront;

import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.util.List;

/** Choices for a verified workflow stage. Free text continues to use semantic planning. */
final class StorefrontGuideUiPolicy {
    private StorefrontGuideUiPolicy() { }
    static List<QuickAction> afterBoard(boolean hasPersonPhoto) {
        return (hasPersonPhoto ? List.of("TRY_ON", "CANCEL_TRY_ON",
                "BACK_TO_CANDIDATES", "PREVIOUS_BATCH", "MORE_OPTIONS", "DISLIKE")
                : List.of("TRY_ON_PHOTO", "CANCEL_TRY_ON",
                "BACK_TO_CANDIDATES", "PREVIOUS_BATCH", "MORE_OPTIONS", "DISLIKE")).stream()
                .map(id -> new QuickAction(id, "TRY_ON".equals(id) ? "试穿这套"
                        : "TRY_ON_PHOTO".equals(id) ? (hasPersonPhoto ? "换张照片" : "拍照试穿这套")
                        : "BACK_TO_CANDIDATES".equals(id) ? "回到选款"
                        : "PREVIOUS_BATCH".equals(id) ? "回看上一批"
                        : "MORE_OPTIONS".equals(id) ? "推荐新一批"
                        : "CANCEL_TRY_ON".equals(id) ? "暂不试穿，继续选"
                        : "DISLIKE".equals(id) ? "搭配不合适"
                        : LocalChatWorkflowActionService.displayLabel(id))).toList();
    }
    static String afterBoardPrompt(boolean hasPersonPhoto) {
        return hasPersonPhoto
                ? "点击“试穿这套”，会直接使用本次照片。"
                : "要不要看看这套穿在你身上的效果？拍一张清晰全身照，或上传已有照片，我会接着试穿这套搭配。";
    }
    static List<QuickAction> afterBoard(boolean hasPersonPhoto,String selectedCategory) {
        return afterBoard(hasPersonPhoto,selectedCategory,true);
    }
    static List<QuickAction> afterBoard(boolean hasPersonPhoto,String selectedCategory,boolean offerSingleTrial) {
        String label=switch(selectedCategory==null?"":selectedCategory) {
            case "BOTTOM"->"只试这件下装";
            case "TOP"->"只试这件上衣";
            case "OUTERWEAR"->"只试这件外套";
            default->"";
        };
        if(label.isBlank())return afterBoard(hasPersonPhoto);
        String item="BOTTOM".equals(selectedCategory)?"下装":"TOP".equals(selectedCategory)?"上衣":"外套";
        var actions=new java.util.ArrayList<>(afterBoard(hasPersonPhoto).stream().map(a->new QuickAction(a.id(),
            "BACK_TO_CANDIDATES".equals(a.id())?"换件"+item:
            "MORE_OPTIONS".equals(a.id())?"再推荐一批"+item:a.label())).toList());
        if(offerSingleTrial)actions.add(new QuickAction(StorefrontSingleTryOnService.ACTION,label));
        return List.copyOf(actions);
    }
    static String readyBoardMessage(boolean hasPersonPhoto) {
        return "搭配图已经做好了，先看看这两件放在一起的效果。\n\n" + afterBoardPrompt(hasPersonPhoto);
    }
}
