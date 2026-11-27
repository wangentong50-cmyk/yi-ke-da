package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.config.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.ai.port.RemoteMediaPort;
import com.example.ykdsummer.common.security.SafeRemoteMediaClient;
import com.openai.client.OpenAIClient;
import com.openai.models.images.ImageGenerateParams;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.*;
import org.springframework.stereotype.Service;
import org.slf4j.*;

/** One logical image job, at most one TT submission and one Kitty submission, with durable task polling. */
@Service
public class RecoverableImageChannelService {
    private static final Logger log=LoggerFactory.getLogger(RecoverableImageChannelService.class);
    private final ImageFallbackProperties settings;
    private final AiProperties options;
    private final ImageOpenAiClientProperties primary;
    private final TtMediaImageClient tt;
    private final AsyncImageEditGateway kitty;
    private final OpenAIClient generation;
    private final ImageChannelJournal journal;
    private final ImageCandidateReviewService review;
    private final LocalImageAssetStore assets;
    private final RemoteMediaPort media;
    private final ExecutorService workers=Executors.newVirtualThreadPerTaskExecutor();
    private final ScheduledExecutorService leases=Executors.newSingleThreadScheduledExecutor(r->{var t=new Thread(r,"image-receipt-lease");t.setDaemon(true);return t;});
    private final Set<String> active=ConcurrentHashMap.newKeySet();
    private final Set<String> settling=ConcurrentHashMap.newKeySet();
    private final Semaphore settlementSlots=new Semaphore(2);
    private ProviderCostAccounting cost;
    private com.example.ykdsummer.localchat.LocalChatEventStore events;
    private org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.storefront.StorefrontAsyncResultGuard> guards;
    private org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.fashion.application.FashionPersonTemplateService> templates;
    @Autowired(required=false) void setEvents(com.example.ykdsummer.localchat.LocalChatEventStore value){events=value;}
    @Autowired(required=false) void setGuards(org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.storefront.StorefrontAsyncResultGuard> guards,
            org.springframework.beans.factory.ObjectProvider<com.example.ykdsummer.fashion.application.FashionPersonTemplateService> templates){this.guards=guards;this.templates=templates;}
    @Autowired(required=false) void setCost(ProviderCostAccounting value){cost=value;}
    @Autowired public RecoverableImageChannelService(ImageFallbackProperties settings,AiProperties options,ImageOpenAiClientProperties primary,
            TtMediaImageClient tt,OpenAiImageEditGateway kitty,@Qualifier("imageOpenAIClient") OpenAIClient generation,
            ImageChannelJournal journal,ImageCandidateReviewService review,LocalImageAssetStore assets){
        this(settings,options,primary,tt,kitty,generation,journal,review,assets,SafeRemoteMediaClient.production(HttpClient.newHttpClient()));
    }
    RecoverableImageChannelService(ImageFallbackProperties settings,AiProperties options,ImageOpenAiClientProperties primary,
            TtMediaImageClient tt,AsyncImageEditGateway kitty,OpenAIClient generation,ImageChannelJournal journal,
            ImageCandidateReviewService review,LocalImageAssetStore assets,RemoteMediaPort media){
        this.settings=settings;this.options=options;this.primary=primary;this.tt=tt;this.kitty=kitty;this.generation=generation;
        this.journal=journal;this.review=review;this.assets=assets;this.media=media;
    }
    public boolean enabled(){
        if(!settings.isNativeAsync()||!settings.isPreferred()||!settings.configured())return false;
        if(!settings.isSecondaryEnabled())return true;
        try{return Set.of("kittyapi.xyz","cdn.kittyapi.xyz").contains(URI.create(primary.getBaseUrl()).getHost())
            ||"127.0.0.1".equals(URI.create(primary.getBaseUrl()).getHost());}catch(RuntimeException invalid){return false;}
    }
    public boolean isActive(String id){return active.contains(id);}
    @jakarta.annotation.PostConstruct
    void describeProtocol(){log.info("Image channel protocol configured, nativeAsync={}, available={}, ttModel={}, secondaryEnabled={}, mediaSize={}, failoverAfterMs={}, secondaryTimeoutMs={}, recoveryWindowMs={}",settings.isNativeAsync(),enabled(),settings.getModel(),settings.isSecondaryEnabled(),settings.getMediaSize(),settings.getTimeout().toMillis(),settings.getSecondaryTimeout().toMillis(),settings.getRecoveryWindow().toMillis());}
    /** A late TT result is reconciled as a receipt only after Kitty won; it cannot create another chat image. */
    @org.springframework.scheduling.annotation.Scheduled(initialDelay=25000,fixedDelay=10000)
    public void reconcileLosingReceipts(){
        if(!enabled())return;
        try{for(var e:journal.losingTtReceipts(System.currentTimeMillis(),5)){
            if(!profile().equals(e.data().profile)||!settling.add(e.id()))continue;
            if(!settlementSlots.tryAcquire()){settling.remove(e.id());continue;}
            workers.submit(()->{try{var status=tt.poll(e.data().tt.taskId,settings.getQueryTimeout());
                journal.update(e.user(),e.id(),j->{j.tt.httpStatus=status.httpStatus();j.tt.code=status.code();j.tt.elapsedMs=System.currentTimeMillis()-j.tt.submittedAt;
                    if(status.state().equals("SUCCEEDED")||status.state().equals("FAILED")){j.tt.state=status.state();j.tt.summary="原TT任务已结束，本次采用已审核的Kitty结果";}});
            }catch(RuntimeException deferred){log.warn("Losing image receipt query deferred, localJob={}",e.id().substring(0,12));}
            finally{settlementSlots.release();settling.remove(e.id());}});
        }}catch(RuntimeException deferred){log.warn("Image receipt reconciliation deferred, type={}",deferred.getClass().getSimpleName());}
    }
    public Outcome edit(String user,String prompt,List<String> refs,Duration timeout,boolean frame){return start(user,"EDIT",prompt,refs,timeout,frame);}
    public Outcome generate(String user,String prompt,Duration timeout){return start(user,"GENERATE",prompt,List.of(),timeout,false);}
    private Outcome start(String user,String kind,String prompt,List<String> refs,Duration timeout,boolean frame){
        if(Thread.currentThread().isInterrupted())return pending("图片任务已暂停，选款和照片已保留");
        if(refs==null||kind.equals("EDIT")&&refs.isEmpty()||refs.size()>(SeedreamImageParameters.supports(settings.getModel())?10:14)||prompt==null||prompt.length()>32000)return failed("图片输入不完整或超过模型限制");
        Duration budget=timeout==null?options.getImageTimeout():timeout;
        if(budget==null||!budget.isPositive())return pending("图片任务等待时间已用完");
        long started=System.nanoTime();
        try {
            String size;
            try{size=frame?tt.frameSize(refs.getFirst(),budget):options.getImageSize();}
            catch(java.io.IOException|IllegalArgumentException invalid){return failed("参考图片暂时无法读取，照片和选款已保留，请稍后再试");}
            var work=ImageWorkContext.current();var scope=RecommendationPreferenceContext.current();
            String parent=work!=null&&work.user().equals(user)?work.task():"";
            String request=scope!=null&&scope.userId().equals(user)?scope.requestId():"";
            String identity=kind+"|"+prompt+"|"+size+"|"+refs.stream().map(ProviderCostAccounting::referenceIdentity).collect(java.util.stream.Collectors.joining("|"));
            String key=ProviderCostAccounting.fingerprint(user+"|"+(!parent.isBlank()?parent:!request.isBlank()?request:UUID.randomUUID())+"|"+identity);
            var data=new ImageChannelJournal.Job();data.kind=kind;data.prompt=prompt;data.size=size;data.preserveFrame=frame;
            data.createdAt=System.currentTimeMillis();data.expiresAt=data.createdAt+settings.getRecoveryWindow().toMillis();data.parentTask=parent;
            data.journey=scope!=null&&scope.userId().equals(user)?scope.journeyId():"";data.request=request;
            data.inputHash=ProviderCostAccounting.fingerprint(identity);data.profile=profile();data.tt.model=settings.getModel();data.kitty.model=options.getImageModel();
            data.references=ImageRenderScope.current();if(data.references!=null&&!user.equals(data.references.user()))return failed("试穿参考所有者不匹配");
            var entry=journal.create(user,key,data);
            return drive(entry,List.copyOf(refs),budget.minusNanos(Math.max(0,System.nanoTime()-started)),true);
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();return pending("图片任务已暂停，选款和照片已保留");}
        catch(Exception failure){log.warn("Image channel job deferred, type={}",failure.getClass().getSimpleName());return pending("图片任务结果还在核实，照片和选款已保留");}
    }
    /** Recovery never repeats a submitted channel. Only pinned try-on references are reconstructible after restart. */
    public Outcome resume(ImageChannelJournal.Entry entry,Duration budget){
        var data=entry.data();if(!profile().equals(data.profile))return pending("图片渠道配置已变化，原任务需要查单");
        List<String> refs=List.of();
        if(data.references!=null){
            var r=data.references;var p=assets.find(entry.user(),r.personAsset(),r.personVersion());var g=assets.find(entry.user(),r.garmentAsset(),r.garmentVersion());
            if(p.isEmpty()||g.isEmpty())return failed("原试穿参考已不可用");
            refs=List.of(assets.imageEditReference(p.get()),assets.imageEditReference(g.get()));
        }
        return drive(entry,refs,budget,data.kind.equals("GENERATE")||!refs.isEmpty());
    }
    private Outcome drive(ImageChannelJournal.Entry initial,List<String> refs,Duration budget,boolean maySubmit){
        String user=initial.user(),id=initial.id(),lease=UUID.randomUUID().toString();
        if(initial.state().equals("SUCCEEDED"))return saved(initial);
        if(initial.state().equals("FAILED"))return failed(summary(initial.data()));
        if(!budget.isPositive()||!active.add(id))return pending("这张图正在处理中，完成后会自动发回");
        Future<?> secondary=null;ScheduledFuture<?> heartbeat=null;
        long end=System.nanoTime()+budget.toNanos(),nextPoll=0,nextGuard=0;
        try {
            if(!journal.claim(user,id,lease,System.currentTimeMillis()))return pending("这张图正在恢复处理中");
            heartbeat=leases.scheduleWithFixedDelay(()->{try{journal.claim(user,id,lease,System.currentTimeMillis());}catch(RuntimeException unavailable){log.warn("Image receipt lease renewal deferred, localJob={}",id.substring(0,12));}},10,10,TimeUnit.SECONDS);
            // An interrupted POST with no persisted task number is UNKNOWN, never a reason to resubmit TT.
            journal.update(user,id,j->{if(j.tt.state.equals("SUBMITTING")){j.tt.state="UNKNOWN";j.tt.summary="TT提交回执尚未核实";}
                if(j.kitty.state.equals("SUBMITTING")){j.kitty.state="UNKNOWN";j.kitty.summary="Kitty提交回执尚未核实";}});
            var job=journal.find(user,id).orElseThrow().data();
            if(!valid(user,job)){journal.update(user,id,"STALE",j->{});return failed("选款或照片已变化，旧试穿已停止");}
            if(job.tt.state.equals("NEW")&&maySubmit){
                journal.update(user,id,j->{j.tt.state="SUBMITTING";j.tt.submittedAt=System.currentTimeMillis();});
                log.info("Native image task submission, localJob={}, channel=TT, model={}, references={}, size={}",id.substring(0,12),job.tt.model,refs.size(),job.size);
                var receipt=tt.submit(job,refs,left(end));
                journal.update(user,id,j->{j.tt.state=receipt.state();j.tt.taskId=receipt.taskId();j.tt.receipt=receipt.receipt();j.tt.httpStatus=receipt.httpStatus();j.tt.code=receipt.code();j.tt.summary=receipt.summary();j.tt.elapsedMs=System.currentTimeMillis()-j.tt.submittedAt;});
                log.info("Native image task receipt, localJob={}, channel=TT, supplierTask={}, state={}, httpStatus={}",id.substring(0,12),receipt.taskId(),receipt.state(),receipt.httpStatus());
            }
            while(left(end).isPositive()&&!Thread.currentThread().isInterrupted()){
                if(!journal.claim(user,id,lease,System.currentTimeMillis()))return pending("图片任务已由恢复流程接管");
                var entry=journal.find(user,id).orElseThrow();job=entry.data();if(entry.state().equals("STALE"))return failed("选款或照片已更新，旧试穿已停止");
                if(entry.state().equals("SUCCEEDED"))return saved(entry);
                if(System.nanoTime()>=nextGuard){if(!valid(user,job)){journal.update(user,id,"STALE",j->{});return failed("选款或照片已变化，旧试穿已停止");}nextGuard=System.nanoTime()+Duration.ofSeconds(2).toNanos();}
                String candidate=candidate(job,System.currentTimeMillis());
                if(!candidate.isBlank()){
                    var attempt=candidate.equals("TT")?job.tt:job.kitty;
                    var output=assets.find(user,attempt.resultAsset,attempt.resultVersion);
                    if(output.isEmpty()){final String c=candidate;journal.update(user,id,j->{var a=attempt(j,c);a.state="UNKNOWN";a.summary="生成结果暂时无法读取";});continue;}
                    var verdict=review.review(user,job.references,output.get(),left(end));
                    final String selectedChannel=candidate;
                    if(verdict.accepted()){
                        if(!valid(user,job)){journal.update(user,id,"STALE",j->{});return failed("选款或照片已变化，旧结果未回传");}
                        journal.update(user,id,"SUCCEEDED",j->{j.winner=selectedChannel;j.resultAsset=output.get().assetId();j.resultVersion=output.get().version();j.review=verdict.evidence();var a=attempt(j,selectedChannel);a.state="SUCCEEDED";a.review=verdict.evidence();});
                        log.info("Image channel winner selected, localJob={}, channel={}, reviewed={}",id.substring(0,12),candidate,job.references!=null);
                        return saved(journal.find(user,id).orElseThrow());
                    }
                    journal.update(user,id,j->{var a=attempt(j,selectedChannel);a.state=verdict.pending()?"REVIEW_PENDING":"AUDIT_REJECTED";a.review=verdict.evidence();a.summary=verdict.pending()?"视觉审核等待恢复":"结果未通过衣物与人物一致性审核";a.nextReviewAt=System.currentTimeMillis()+15000;});
                    log.info("Image candidate reviewed, localJob={}, channel={}, accepted=false, pending={}",id.substring(0,12),candidate,verdict.pending());
                    if(events!=null&&!job.parentTask.isBlank())events.progress(user,job.parentTask,verdict.pending()
                        ?"图片已生成，正在恢复效果检查。无需重新上传照片。"
                        :"图片已生成，但效果检查未通过，正在核实另一渠道。无需重新上传照片。");
                    job=journal.find(user,id).orElseThrow().data();
                }
                job=journal.find(user,id).orElseThrow().data();
                if((job.tt.state.equals("RUNNING")||job.tt.state.equals("UNKNOWN"))&&!job.tt.taskId.isBlank()&&System.nanoTime()>=nextPoll){
                    var status=tt.poll(job.tt.taskId,left(end));nextPoll=System.nanoTime()+settings.getPollInterval().toNanos();
                    if(Set.of("SUCCEEDED","FAILED").contains(status.state()))log.info("Native image task terminal, localJob={}, channel=TT, supplierTask={}, state={}, elapsedMs={}",id.substring(0,12),job.tt.taskId,status.state(),System.currentTimeMillis()-job.tt.submittedAt);
                    journal.update(user,id,j->{j.tt.httpStatus=status.httpStatus();j.tt.code=status.code();j.tt.elapsedMs=System.currentTimeMillis()-j.tt.submittedAt;
                        if(status.state().equals("FAILED")){j.tt.state="FAILED";j.tt.summary="TT已确认生成失败";}
                        else if(status.state().equals("UNKNOWN")){j.tt.state="UNKNOWN";j.tt.summary="TT结果等待核实";}});
                    if(status.state().equals("SUCCEEDED"))try{stage(user,id,"TT",tt.download(status.url(),left(end)));}
                    catch(TtMediaImageClient.InvalidImage invalid){journal.update(user,id,j->{j.tt.state="FAILED";j.tt.summary="TT返回的内容不是有效图片";j.tt.code="INVALID_IMAGE";});}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                    catch(Exception unavailable){journal.update(user,id,j->{j.tt.state="RUNNING";j.tt.summary="TT已完成，正在恢复结果下载";j.tt.code="RESULT_DOWNLOAD_PENDING";});}
                    continue;
                }
                job=journal.find(user,id).orElseThrow().data();
                boolean switchDue=job.tt.terminal()||job.tt.state.equals("UNKNOWN")&&job.tt.taskId.isBlank()
                    ||System.currentTimeMillis()-job.createdAt>=settings.getTimeout().toMillis();
                boolean permitted=job.tt.state.equals("FAILED")||job.tt.state.equals("AUDIT_REJECTED")||settings.isFailoverOnUncertain();
                if(settings.isSecondaryEnabled()&&job.kitty.state.equals("NEW")&&maySubmit&&switchDue&&permitted){
                    if(!valid(user,job)){journal.update(user,id,"STALE",j->{});return failed("选款或照片已变化，旧试穿已停止");}
                    journal.update(user,id,j->{j.kitty.state="SUBMITTING";j.kitty.submittedAt=System.currentTimeMillis();j.kitty.summary="已切换图片渠道，原任务仍在查询";});
                    final ImageChannelJournal.Job pinned=journal.find(user,id).orElseThrow().data();final Duration limit=min(settings.getSecondaryTimeout(),left(end));
                    secondary=workers.submit(RecommendationPreferenceContext.wrapRunnable(()->runKitty(user,id,pinned,refs,limit)));
                    log.info("Image channel failover started once, localJob={}, first=TT, next=Kitty, originalTaskKnown={}",id.substring(0,12),!job.tt.taskId.isBlank());
                    if(events!=null&&!job.parentTask.isBlank())events.progress(user,job.parentTask,"正在切换图片渠道，原任务也会继续查询。完成后会自动发图。");
                }
                if(job.tt.terminal()&&(!settings.isSecondaryEnabled()||job.kitty.terminal())){
                    journal.update(user,id,"FAILED",j->{});return failed(summary(job));
                }
                if((job.tt.state.equals("UNKNOWN")&&job.tt.taskId.isBlank()||job.tt.terminal())
                        &&(!settings.isSecondaryEnabled()||job.kitty.state.equals("UNKNOWN")||job.kitty.terminal()))break;
                Thread.sleep(Math.min(100,Math.max(1,left(end).toMillis())));
            }
            journal.update(user,id,"UNKNOWN",j->{});
            var waiting=journal.find(user,id).orElseThrow().data();
            boolean queryable=!waiting.tt.taskId.isBlank()&&!waiting.tt.terminal()||waiting.tt.state.equals("REVIEW_PENDING")||waiting.kitty.state.equals("REVIEW_PENDING");
            boolean rejected=waiting.tt.state.equals("AUDIT_REJECTED")||waiting.kitty.state.equals("AUDIT_REJECTED");
            return pending(rejected?"已生成的图片未通过效果检查；另一渠道结果待核实。照片和选款已保留，无需重新上传。"
                :queryable?"图片任务结果还在核实，照片和选款已保留；完成后会自动发回":"图片渠道尚未提供可查询的完成结果，照片和选款已保留，原任务需要查单核实");
        }catch(InterruptedException interrupted){Thread.currentThread().interrupt();journal.update(user,id,"UNKNOWN",j->{});return pending("图片仍在后台处理，照片和选款已保留");}
        catch(RuntimeException failure){log.warn("Image job recovery deferred, localJob={}, type={}",id.substring(0,12),failure.getClass().getSimpleName());journal.update(user,id,"UNKNOWN",j->{});return pending("图片结果正在恢复，照片和选款已保留");}
        finally{
            if(heartbeat!=null)heartbeat.cancel(false);
            if(secondary!=null&&!secondary.isDone()&&Thread.currentThread().isInterrupted())secondary.cancel(true);
            try{journal.release(user,id,lease);}finally{active.remove(id);}
        }
    }
    private void runKitty(String user,String id,ImageChannelJournal.Job job,List<String> refs,Duration timeout){
        try(var observer=ImageReceiptObserver.open(r->journal.update(user,id,j->{j.kitty.httpStatus=r.status();j.kitty.receipt=r.receipt();j.kitty.taskId=r.task();j.kitty.code=r.code();}))){
            AiImageGenerationService.Result result;
            if(job.kind.equals("EDIT")){
                var edited=job.preserveFrame?kitty.editPreservingFrame(job.prompt,refs,timeout):kitty.edit(job.prompt,refs,timeout);
                result=edited.hasImage()?AiImageGenerationService.Result.image(edited.imageBytes()):edited.explicitlyRejected()?AiImageGenerationService.Result.confirmedFailure(edited.errorMessage()):AiImageGenerationService.Result.pending(edited.errorMessage());
            }else result=generateKitty(job,timeout);
            if(result.hasImage())stage(user,id,"KITTY",result.imageBytes());
            else journal.update(user,id,j->{j.kitty.state=result.confirmedFailure()?"FAILED":"UNKNOWN";j.kitty.summary=result.confirmedFailure()?"Kitty已确认未能出图":"Kitty提交结果待核实，未重复提交";j.kitty.elapsedMs=System.currentTimeMillis()-j.kitty.submittedAt;});
        }catch(Exception failure){if(failure instanceof InterruptedException)Thread.currentThread().interrupt();journal.update(user,id,j->{j.kitty.state="UNKNOWN";j.kitty.summary="Kitty回执等待核实";j.kitty.elapsedMs=System.currentTimeMillis()-j.kitty.submittedAt;});}
    }
    private AiImageGenerationService.Result generateKitty(ImageChannelJournal.Job job,Duration timeout)throws Exception{
        long started=System.nanoTime();
        try(var attempt=cost==null?null:cost.begin(ProviderCostAccounting.Capability.IMAGE_GENERATION,job.kitty.model,URI.create(primary.getBaseUrl()),job.inputHash)){
            if(attempt!=null)attempt.submitted();
            try(var raw=generation.images().withOptions(o->{o.timeout(timeout).maxRetries(0);ImageSubmissionFailure.preserveOutcome(o);}).withRawResponse().generate(ImageGenerateParams.builder().model(job.kitty.model).prompt(job.prompt).n(1).size(job.size).quality(ImageGenerateParams.Quality.of(options.getImageQuality())).responseFormat(ImageGenerateParams.ResponseFormat.B64_JSON).build())){
                var response=raw.parse();var outcome=AiImageGenerationService.generationOutcome(response);
                if(attempt!=null)attempt.jsonReceipt(raw.statusCode(),outcome.toString());
                ImageReceiptObserver.observe(raw.statusCode(),"",new ObjectMapper().writeValueAsString(outcome));
                if(ImageProviderOutcome.uncertain(raw.statusCode(),outcome))return AiImageGenerationService.Result.pending("Kitty结果待核实");
                var image=response.data().orElse(List.of()).stream().findFirst().orElse(null);
                if(image!=null){
                    if(image.b64Json().isPresent())try{return AiImageGenerationService.Result.image(Base64.getDecoder().decode(image.b64Json().orElseThrow()));}catch(IllegalArgumentException invalid){/* URL fallback below. */}
                    if(image.url().isPresent()){
                        Duration remaining=timeout.minusNanos(Math.max(0,System.nanoTime()-started));
                        if(!remaining.isPositive())return AiImageGenerationService.Result.pending("Kitty结果下载等待核实");
                        return AiImageGenerationService.Result.image(media.downloadImage(image.url().orElseThrow(),remaining,15*1024*1024,Set.of()).bytes());
                    }
                }
                return ImageProviderOutcome.completedSynchronously(raw.statusCode(),outcome)||ImageProviderOutcome.confirmedFailure(raw.statusCode(),outcome)?AiImageGenerationService.Result.confirmedFailure("Kitty未返回有效图片"):AiImageGenerationService.Result.pending("Kitty结果待核实");
            }catch(ImageSubmissionFailure failure){ImageReceiptObserver.observe(failure.status(),"",failure.responseBody()==null?"":failure.responseBody().toString());return failure.responseBody()!=null&&ImageProviderOutcome.confirmedFailure(failure.status(),failure.responseBody())?AiImageGenerationService.Result.confirmedFailure("Kitty已确认失败"):AiImageGenerationService.Result.pending("Kitty结果待核实");}
        }
    }
    private void stage(String user,String id,String channel,byte[] bytes){
        var entry=journal.find(user,id).orElseThrow();
        if(Set.of("SUCCEEDED","STALE").contains(entry.state())){journal.update(user,id,j->{var a=attempt(j,channel);a.state="SUCCEEDED";a.summary="已收到另一渠道结果，本次仅保留已选结果";a.elapsedMs=System.currentTimeMillis()-a.submittedAt;});return;}
        try{
            var image=review.stage(user,id,channel,bytes);
            journal.update(user,id,j->{var a=attempt(j,channel);a.state="REVIEW_PENDING";a.resultAsset=image.assetId();a.resultVersion=image.version();a.receivedAt=System.currentTimeMillis();a.elapsedMs=a.receivedAt-a.submittedAt;a.summary="图片已返回，正在核验";});
        }catch(IllegalArgumentException invalid){journal.update(user,id,j->{var a=attempt(j,channel);a.state="FAILED";a.summary="渠道返回的内容不是有效图片";a.code="INVALID_IMAGE";});}
    }
    private Outcome saved(ImageChannelJournal.Entry entry){var job=entry.data();return assets.find(entry.user(),job.resultAsset,job.resultVersion)
        .map(a->new Outcome(AiImageGenerationService.Result.reviewed(assets.readBytes(a),job.review),job.winner.equals("TT")?job.tt.model:job.kitty.model))
        .orElseGet(()->pending("图片已完成，正在恢复结果读取"));}
    private String candidate(ImageChannelJournal.Job job,long now){
        return List.of("TT","KITTY").stream().filter(c->attempt(job,c).state.equals("REVIEW_PENDING")&&attempt(job,c).nextReviewAt<=now)
            .min(Comparator.comparingLong(c->attempt(job,c).receivedAt)).orElse("");
    }
    private static ImageChannelJournal.Attempt attempt(ImageChannelJournal.Job job,String channel){return channel.equals("TT")?job.tt:job.kitty;}
    private String summary(ImageChannelJournal.Job job){return !settings.isSecondaryEnabled()
        ?"本次图片未完成："+job.tt.summary+"。照片和选款已保留。"
        :"本次图片未完成。TT："+job.tt.summary+"；Kitty："+job.kitty.summary+"。照片和选款已保留。";}
    private String profile(){String identity=settings.getBaseUrl()+"|"+settings.getApiKey()+"|"+settings.getModel()+"|"+primary.getBaseUrl()+"|"+primary.getApiKey()+"|"+options.getImageModel();
        if(!settings.isSecondaryEnabled()||SeedreamImageParameters.supports(settings.getModel()))identity+="|"+settings.isSecondaryEnabled()+"|"+settings.getMediaSize()+"|"+settings.getOutputFormat();
        return ProviderCostAccounting.fingerprint(identity);}
    private boolean valid(String user,ImageChannelJournal.Job job){
        if(job.parentTask.isBlank()||!user.startsWith("storefront:"))return true;
        var guard=guards==null?null:guards.getIfAvailable();if(guard!=null&&!guard.allowInFlight(user,job.parentTask))return false;
        if(job.references!=null){var r=job.references;return user.equals(r.user())
            &&assets.find(user,r.personAsset(),r.personVersion()).isPresent()
            &&assets.find(user,r.garmentAsset(),r.garmentVersion()).isPresent();}
        return true;
    }
    private static Duration left(long deadline){return Duration.ofNanos(Math.max(0,deadline-System.nanoTime()));}
    private static Duration min(Duration a,Duration b){return a.compareTo(b)<0?a:b;}
    private static Outcome pending(String text){return new Outcome(AiImageGenerationService.Result.pending(text),"");}
    private static Outcome failed(String text){return new Outcome(AiImageGenerationService.Result.confirmedFailure(text),"");}
    @PreDestroy void stop(){leases.shutdownNow();workers.shutdownNow();}
    public record Outcome(AiImageGenerationService.Result result,String model) { }
}
