package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.*;
import com.example.ykdsummer.fashion.application.*;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.*;

/** Resumes owned supplier receipts after a deadline/restart; never submits an existing TT task again. */
@Service
@ConditionalOnProperty(name={"app.persistence.enabled","app.storefront.enabled","app.ai.image-fallback.native-async"},havingValue="true")
public class StorefrontImageChannelRecovery {
    private static final Logger log=LoggerFactory.getLogger(StorefrontImageChannelRecovery.class);
    private final ImageChannelJournal journal;
    private final RecoverableImageChannelService channels;
    private final ImageTaskStatusStore tasks;
    private final FashionPersonTemplateService templates;
    private final StorefrontAsyncResultGuard guard;
    private final LocalImageAssetStore assets;
    private final ImageTaskCompletionPublisher completion;
    private final ImageTaskRunner runner;
    private final Set<String> queued=ConcurrentHashMap.newKeySet();
    public StorefrontImageChannelRecovery(ImageChannelJournal journal,RecoverableImageChannelService channels,ImageTaskStatusStore tasks,
            FashionPersonTemplateService templates,StorefrontAsyncResultGuard guard,LocalImageAssetStore assets,ImageTaskCompletionPublisher completion,ImageTaskRunner runner){
        this.journal=journal;this.channels=channels;this.tasks=tasks;this.templates=templates;this.guard=guard;this.assets=assets;this.completion=completion;this.runner=runner;
    }
    @Scheduled(initialDelay=15000,fixedDelay=5000)
    public void reconcile(){
        if(!channels.enabled())return;
        try{
            for(var entry:journal.expired(System.currentTimeMillis(),20)){
                if(channels.isActive(entry.id()))continue;
                journal.update(entry.user(),entry.id(),"STALE",j->{});
                if(!entry.data().parentTask.isBlank()&&guard.allowInFlight(entry.user(),entry.data().parentTask)){
                    tasks.unknown(entry.user(),entry.data().parentTask,"自动查询时间已到，原渠道结果尚待核实；照片和选款已保留");
                    boolean rejected=entry.data().tt.state.equals("AUDIT_REJECTED")||entry.data().kitty.state.equals("AUDIT_REJECTED");
                    completion.publish(ImageTaskCompletionEvent.pending(entry.user(),entry.data().parentTask,rejected
                        ?"本次图片未通过效果检查，另一渠道结果仍待核实。自动查询已结束，照片和选款已保留。"
                        :"本次自动查询已结束，尚未取得可用结果。照片和选款已保留，原任务需要查单核实。"));
                }
            }
            for(var entry:journal.recoverable(System.currentTimeMillis(),20)){
                if(channels.isActive(entry.id())||!entry.user().startsWith("storefront:")||!eligibleKind(entry)||!queued.add(entry.id()))continue;
                if(!runner.submit(ImageWorkContext.wrap(entry.user(),entry.data().parentTask,()->{try{recover(entry);}finally{queued.remove(entry.id());}})))queued.remove(entry.id());
            }
        }catch(RuntimeException unavailable){log.warn("Image channel recovery deferred, type={}",unavailable.getClass().getSimpleName());}
    }
    private boolean eligibleKind(ImageChannelJournal.Entry entry){return entry.data().references!=null||entry.data().kind.equals("GENERATE");}
    void recover(ImageChannelJournal.Entry entry){
        String user=entry.user(),task=entry.data().parentTask;
        try(var scope=RecommendationPreferenceContext.open(user,entry.data().journey,entry.data().request)){
            var existing=tasks.find(user,task).orElse(null);
            if(existing==null||existing.status()==ImageTaskStatusStore.Status.SUCCEEDED||existing.status()==ImageTaskStatusStore.Status.FAILED)return;
            if(!current(entry)){journal.update(user,entry.id(),"STALE",j->{});tasks.fail(user,task,"原任务已取消、会话已结束或原始图片不可用");return;}
            if(!tasks.resume(user,task))return;
            var outcome=channels.resume(entry,Duration.ofSeconds(90));
            if(!outcome.result().hasImage()){
                if(outcome.result().pendingOutcome())tasks.unknown(user,task,outcome.result().errorMessage());
                else{tasks.fail(user,task,outcome.result().errorMessage());completion.publish(new ImageTaskCompletionEvent(user,task,new byte[0],"",0,outcome.result().errorMessage()));}
                return;
            }
            var saved=journal.find(user,entry.id()).orElseThrow().data();
            if(!current(entry)){journal.update(user,entry.id(),"STALE",j->{});tasks.fail(user,task,"原任务已取消、会话已结束或原始图片不可用");return;}
            tasks.withOwnedTask(user,task,()->{
                if(!current(entry))return null;
                var refs=entry.data().references;
                boolean currentPhoto=refs==null||templates.active(user).filter(p->p.sourceAssetId().equals(refs.personAsset())&&p.sourceAssetVersion()==refs.personVersion()).isPresent();
                if(currentPhoto&&guard.allow(user,task))tasks.withCurrentTask(user,task,()->assets.selectCurrent(user,saved.resultAsset,saved.resultVersion));
                tasks.succeed(user,task,saved.resultAsset,saved.resultVersion);
                completion.publish(new ImageTaskCompletionEvent(user,task,outcome.result().imageBytes(),saved.resultAsset,saved.resultVersion));return true;
            });
        }catch(RuntimeException unavailable){log.warn("Original image task recovery postponed, task={}, type={}",task,unavailable.getClass().getSimpleName());}
    }
    private boolean current(ImageChannelJournal.Entry entry){
        if(!guard.allowInFlight(entry.user(),entry.data().parentTask))return false;
        var refs=entry.data().references;
        if(refs==null)return true;
        return entry.user().equals(refs.user())
            &&assets.find(entry.user(),refs.personAsset(),refs.personVersion()).isPresent()&&assets.find(entry.user(),refs.garmentAsset(),refs.garmentVersion()).isPresent();
    }
}
