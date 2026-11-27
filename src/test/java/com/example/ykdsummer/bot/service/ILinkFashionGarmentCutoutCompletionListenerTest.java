package com.example.ykdsummer.bot.service;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.fashion.application.FashionWardrobeIngestionService;
import com.example.ykdsummer.fashion.domain.FashionImageAsset;
import com.example.ykdsummer.fashion.domain.GarmentDraftVersion;
import com.example.ykdsummer.fashion.runtime.FashionGarmentCutoutCompletedEvent;
import com.example.ykdsummer.fashion.runtime.FashionGarmentCutoutFailedEvent;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class ILinkFashionGarmentCutoutCompletionListenerTest {

    @Test
    void pushesCompletedCutoutAndTheFinalConfirmationInstruction() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("wechat-user", "context-1");
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(bot, contexts);

        listener.pushCompletedCutout(new FashionGarmentCutoutCompletedEvent(
                "wechat-user", "task-1", "candidate-1", 1, 2,
                new byte[] {1, 2, 3}, "img_cutout", 1));

        verify(bot).sendImage(eq("wechat-user"), eq("context-1"),
                argThat(bytes -> java.util.Arrays.equals(bytes, new byte[] {1, 2, 3})));
        verify(bot).sendText(eq("wechat-user"), eq("context-1"),
                argThat(text -> text.contains("第2版") && text.contains("确认第2版加入衣橱")
                        && !text.contains("candidate-1")));
    }

    @Test
    void doesNotSendWithoutARecentWechatReplyContext() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(
                bot, new ILinkReplyContextStore());

        listener.pushCompletedCutout(new FashionGarmentCutoutCompletedEvent(
                "wechat-user", "task-1", "candidate-1", 0, 1,
                new byte[] {1}, "img_cutout", 1));

        verifyNoInteractions(bot);
    }

    @Test
    void pushesFailureWithoutClaimingThatTheGarmentWasSaved() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("wechat-user", "context-1");
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(bot, contexts);

        listener.pushFailedCutout(new FashionGarmentCutoutFailedEvent(
                "wechat-user", "task-1", "candidate-1", "图片编辑暂时没有响应，请稍后重试"));

        verify(bot).sendText(eq("wechat-user"), eq("context-1"),
                argThat(text -> text.contains("没有生成成功")
                        && text.contains("没有加入衣橱")
                        && text.contains("重新抠图")));
    }

    @Test
    void sendsTheSameFailureTaskOnlyOnce() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("wechat-user", "context-1");
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(bot, contexts);
        FashionGarmentCutoutFailedEvent event = new FashionGarmentCutoutFailedEvent(
                "wechat-user", "task-1", "candidate-1", "provider failed");

        listener.pushFailedCutout(event);
        listener.pushFailedCutout(event);

        verify(bot, times(1)).sendText(eq("wechat-user"), eq("context-1"), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void sendsTheSameCompletionTaskOnlyOnce() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("wechat-user", "context-1");
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(bot, contexts);
        FashionGarmentCutoutCompletedEvent event = new FashionGarmentCutoutCompletedEvent(
                "wechat-user", "task-1", "candidate-1", 1, 2,
                new byte[] {1, 2, 3}, "img_cutout", 1);

        listener.pushCompletedCutout(event);
        listener.pushCompletedCutout(event);

        verify(bot, times(1)).sendImage(eq("wechat-user"), eq("context-1"),
                argThat(bytes -> java.util.Arrays.equals(bytes, new byte[] {1, 2, 3})));
        verify(bot, times(1)).sendText(eq("wechat-user"), eq("context-1"), org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void ignoresACompletionThatIsNoLongerTheCurrentDraft() {
        ILinkBotService bot = mock(ILinkBotService.class);
        ILinkReplyContextStore contexts = new ILinkReplyContextStore();
        contexts.remember("wechat-user", "context-1");
        FashionWardrobeIngestionService ingestion = mock(FashionWardrobeIngestionService.class);
        ObjectProvider<FashionWardrobeIngestionService> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(ingestion);
        when(ingestion.draftVersions("wechat-user", "candidate-1")).thenReturn(List.of(
                new GarmentDraftVersion(1, "task-old", "", new FashionImageAsset(10L, "old", 1, "image/png"),
                        Instant.now(), false),
                new GarmentDraftVersion(2, "task-new", "", new FashionImageAsset(11L, "new", 1, "image/png"),
                        Instant.now(), true)));
        ILinkFashionGarmentCutoutCompletionListener listener = new ILinkFashionGarmentCutoutCompletionListener(
                bot, contexts, null, provider);

        listener.pushCompletedCutout(new FashionGarmentCutoutCompletedEvent(
                "wechat-user", "task-old", "candidate-1", 0, 1,
                new byte[] {1}, "old", 1));

        verifyNoInteractions(bot);
    }
}
