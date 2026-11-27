package com.example.ykdsummer.bot.service;

import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.admin.ilink.ManagedBotInstanceManager;
import com.example.ykdsummer.bot.runtime.ILinkReplyContextStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.persistence.ConversationHistoryStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** 将已保存的后台图片任务自动发送给对应微信用户。 */
@Component
public class ILinkImageTaskCompletionListener {
    private static final Logger log = LoggerFactory.getLogger(ILinkImageTaskCompletionListener.class);

    private final ILinkBotService botService;
    private final ILinkReplyContextStore replyContexts;
    private final ObjectProvider<ManagedBotInstanceManager> managedInstances;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile ConversationHistoryStore conversationHistory = ConversationHistoryStore.disabled();

    public ILinkImageTaskCompletionListener(ILinkBotService botService, ILinkReplyContextStore replyContexts) {
        this(botService, replyContexts, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ILinkImageTaskCompletionListener(ILinkBotService botService, ILinkReplyContextStore replyContexts,
                                            ObjectProvider<ManagedBotInstanceManager> managedInstances) {
        this.botService = botService;
        this.replyContexts = replyContexts;
        this.managedInstances = managedInstances;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConversationHistory(ConversationHistoryStore conversationHistory) {
        this.conversationHistory = conversationHistory == null
                ? ConversationHistoryStore.disabled() : conversationHistory;
    }

    @EventListener
    public void sendCompletedImage(ImageTaskCompletionEvent event) {
        if (event == null) return;
        if(event.userId()!=null&&(event.userId().startsWith("storefront:")||event.userId().startsWith("web:")))return;
        if(event.pending())return;
        if (event.failed()) {
            sendFailure(event);
            return;
        }
        if (event.imageBytes().length == 0) return;
        FashionSelectedOutfitStore outfits = selectedOutfits;
        if (outfits != null && outfits.isKnownTryOnTask(event.userId(), event.taskId())
                && !outfits.isCurrentTryOnTask(event.userId(), event.taskId())) {
            log.info("Skip stale selected-outfit image task {}, user={}",
                    event.taskId(), anonymize(event.userId()));
            return;
        }
        ManagedBotInstanceManager manager = managedInstances == null ? null : managedInstances.getIfAvailable();
        if (manager != null && manager.sendCompletedImage(event)) {
            recordDelivered(event);
            return;
        }
        replyContexts.find(event.userId()).ifPresentOrElse(contextToken -> {
            try {
                botService.sendGeneratedImage(event.userId(), contextToken, event.taskId(), event.imageBytes());
                recordDelivered(event);
            } catch (RuntimeException exception) {
                log.warn("Could not auto-send completed image task {}, user={}", event.taskId(),
                        anonymize(event.userId()), exception);
            }
        }, () -> log.warn("No active iLink reply context for completed image task {}, user={}", event.taskId(),
                anonymize(event.userId())));
    }

    private void recordDelivered(ImageTaskCompletionEvent event) {
        conversationHistory.appendAssistantImage(
                event.userId(), "基于当前人物模板和已选真实衣服生成的AI换装图",
                event.taskId(), event.assetId(), event.assetVersion());
    }

    private void sendFailure(ImageTaskCompletionEvent event) {
        String message = "这次换装没有生成成功：" + event.failureSummary()
                + "。你可以稍后再试，我不会把概念生图当成试衣结果发给你。";
        FashionSelectedOutfitStore outfits = selectedOutfits;
        if (outfits != null && outfits.isKnownTryOnTask(event.userId(), event.taskId())
                && !outfits.isCurrentTryOnTask(event.userId(), event.taskId())) {
            log.info("Skip stale selected-outfit failure task {}, user={}",
                    event.taskId(), anonymize(event.userId()));
            return;
        }
        replyContexts.find(event.userId()).ifPresentOrElse(contextToken -> {
            try {
                ManagedBotInstanceManager manager = managedInstances == null ? null : managedInstances.getIfAvailable();
                if (manager != null && manager.sendText(event.userId(), contextToken, message)) return;
                botService.sendText(event.userId(), contextToken, message);
            } catch (RuntimeException exception) {
                log.warn("Could not auto-send failed image task {}, user={}", event.taskId(),
                        anonymize(event.userId()), exception);
            }
        }, () -> log.warn("No active iLink reply context for failed image task {}, user={}",
                event.taskId(), anonymize(event.userId())));
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }
}
