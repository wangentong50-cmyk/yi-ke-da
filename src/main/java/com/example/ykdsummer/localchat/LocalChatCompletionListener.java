package com.example.ykdsummer.localchat;

import com.example.ykdsummer.ai.tool.ImageTaskCompletionEvent;
import com.example.ykdsummer.fashion.runtime.FashionGarmentCutoutCompletedEvent;
import com.example.ykdsummer.fashion.runtime.FashionOutfitRecommendationCompletedEvent;
import com.example.ykdsummer.fashion.runtime.FashionTryOnCompletedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import com.example.ykdsummer.storefront.StorefrontAsyncResultGuard;

/** Mirrors durable background image completions into the active local browser session. */
@Component
public class LocalChatCompletionListener {
    private final LocalChatEventStore events;
    private StorefrontAsyncResultGuard storefrontGuard;
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}

    public LocalChatCompletionListener(LocalChatEventStore events) {
        this.events = events;
    }

    @Autowired(required = false)
    void setStorefrontGuard(StorefrontAsyncResultGuard guard) { this.storefrontGuard = guard; }

    private boolean allow(String userId, String taskId) {
        return storefrontGuard == null || storefrontGuard.allow(userId, taskId);
    }
    private void publish(String user,String task,Runnable action) {
        if(!allow(user,task))return;
        if(plans==null)action.run();else plans.publishIfCurrent(user,task,action);
    }

    @EventListener
    public void imageTaskCompleted(ImageTaskCompletionEvent event) {
        if(event.pending()||event.failed()) {
            if(storefrontGuard!=null&&!storefrontGuard.allowTaskStatus(event.userId(),event.taskId()))return;
            Runnable update=()->{if(event.pending())events.progress(event.userId(),event.taskId(),event.failureSummary());else events.failed(event.userId(),event.taskId(),event.failureSummary());};
            if(plans==null)update.run();else plans.publishTaskStatusIfOwned(event.userId(),event.taskId(),update);
            return;
        }
        if(!event.failed()) {
            if(storefrontGuard!=null&&!storefrontGuard.allowCompleted(event.userId(),event.taskId(),event.assetId(),event.assetVersion()))return;
            Runnable current=()->events.completedImage(event.userId(),event.taskId(),event.assetId(),event.assetVersion(),"图片生成已完成");
            Runnable earlier=()->events.completedImage(event.userId(),event.taskId(),event.assetId(),event.assetVersion(),"此前提交的图片任务已完成，图片对应提交时的选款。");
            if(plans==null)current.run();else plans.publishCompletedIfOwned(event.userId(),event.taskId(),event.assetId(),event.assetVersion(),current,earlier);
            return;
        }
        publish(event.userId(),event.taskId(),()->{
            if(event.failed())events.failed(event.userId(),event.taskId(),event.failureSummary());
            else events.completedImage(event.userId(),event.taskId(),event.assetId(),event.assetVersion(),"图片生成已完成");
        });
    }

    @EventListener
    public void tryOnCompleted(FashionTryOnCompletedEvent event) {
        publish(event.userId(),event.taskId(),()->events.completedImage(event.userId(),event.taskId(),event.assetId(),event.assetVersion(),"试穿图已完成"));
    }

    @EventListener
    public void garmentCutoutCompleted(FashionGarmentCutoutCompletedEvent event) {
        if (!allow(event.userId(), event.taskId())) return;
        events.completedImage(event.userId(), event.taskId(), event.assetId(), event.assetVersion(), "服装白底图已完成");
    }

    @EventListener
    public void outfitBoardCompleted(FashionOutfitRecommendationCompletedEvent event) {
        if (!allow(event.userId(), event.recommendationId())) return;
        if (event.imageBytes().length == 0) {
            events.failed(event.userId(), event.recommendationId(), event.displaySummary());
        } else {
            events.completedImage(event.userId(), event.optionId(), event.assetId(), event.assetVersion(),
                    "搭配图片已完成：" + event.displaySummary());
        }
    }
}
