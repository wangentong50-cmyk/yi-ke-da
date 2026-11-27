package com.example.ykdsummer.bot.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.persistence.ConversationHistoryStore;
import java.util.List;
import org.junit.jupiter.api.Test;

class ILinkImageTaskCompletionListenerTest {

    @Test
    void sendsCompletedImageWithTheUsersRecentReplyContext() {
        ILinkBotService botService = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("user-1", "context-1");
        ILinkImageTaskCompletionListener listener = new ILinkImageTaskCompletionListener(botService, contexts);

        listener.sendCompletedImage(new ImageTaskCompletionEvent(
                "user-1", "imgtask_1", new byte[]{1, 2, 3}, "img_1", 1));

        verify(botService).sendGeneratedImage(eq("user-1"), eq("context-1"), eq("imgtask_1"), any(byte[].class));
    }

    @Test
    void doesNotAttemptDeliveryWithoutARecentReplyContext() {
        ILinkBotService botService = mock(ILinkBotService.class);
        ILinkImageTaskCompletionListener listener = new ILinkImageTaskCompletionListener(
                botService, new ILinkReplyContextStore());

        listener.sendCompletedImage(new ImageTaskCompletionEvent(
                "user-1", "imgtask_1", new byte[]{1}, "img_1", 1));

        verifyNoInteractions(botService);
    }

    @Test
    void doesNotSendACompletedTryOnAfterTheUserChangedOutfits() {
        ILinkBotService botService = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("user-1", "context-1");
        FashionSelectedOutfitStore selections = new FashionSelectedOutfitStore();
        selections.open("user-1", "rec-1", "PERSONAL_WARDROBE", List.of(option(1), option(2)));
        selections.select("user-1", 1);
        selections.markTryOnTask("user-1", "rec-1", "imgtask_old");
        selections.select("user-1", 2);
        ILinkImageTaskCompletionListener listener = new ILinkImageTaskCompletionListener(botService, contexts);
        listener.setSelectedOutfits(selections);

        listener.sendCompletedImage(new ImageTaskCompletionEvent(
                "user-1", "imgtask_old", new byte[]{1}, "img_old", 1));

        verifyNoInteractions(botService);
    }

    @Test
    void recordsTheImageOnlyAfterSuccessfulDelivery() {
        ILinkBotService botService = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("user-1", "context-1");
        ConversationHistoryStore history = mock(ConversationHistoryStore.class);
        ILinkImageTaskCompletionListener listener = new ILinkImageTaskCompletionListener(botService, contexts);
        listener.setConversationHistory(history);

        listener.sendCompletedImage(new ImageTaskCompletionEvent(
                "user-1", "imgtask_1", new byte[]{1}, "img_1", 2));

        verify(history).appendAssistantImage(
                "user-1", "基于当前人物模板和已选真实衣服生成的AI换装图",
                "imgtask_1", "img_1", 2);
    }

    @Test
    void sendsAUserFacingFailureWhenBackgroundImageTaskCannotRun() {
        ILinkBotService botService = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("user-1", "context-1");
        ILinkImageTaskCompletionListener listener = new ILinkImageTaskCompletionListener(botService, contexts);

        listener.sendCompletedImage(new ImageTaskCompletionEvent(
                "user-1", "imgtask_failed", new byte[0], "", 0,
                "图片服务暂时不可用，请稍后重试"));

        verify(botService).sendText(eq("user-1"), eq("context-1"),
                contains("这次换装没有生成成功"));
    }

    private static FashionSelectedOutfitStore.Option option(int rank) {
        return new FashionSelectedOutfitStore.Option(rank, List.of(
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", 10 + rank, "", "上衣", "TOP", "TOP",
                        "WHITE", "user-1", "top-" + rank, 1),
                new FashionSelectedOutfitStore.Garment(
                        "PERSONAL_WARDROBE", 20 + rank, "", "裤子", "BOTTOM", "BOTTOM",
                        "BLACK", "user-1", "bottom-" + rank, 1)
        ), "搭配" + rank, "SEMANTIC_VECTOR", List.of());
    }
}
