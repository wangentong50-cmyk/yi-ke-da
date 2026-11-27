package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.ai.tool.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.config.FashionTryOnProperties;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Single-piece fitting uses the same provider, persistent task ledger and completion channel as outfit fitting. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontSingleTryOnService {
    private StorefrontAsyncResultGuard resultGuard;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setResultGuard(StorefrontAsyncResultGuard value){resultGuard=value;}
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    private StorefrontLearningStore learning;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setLearning(StorefrontLearningStore value){learning=value;}
    private FashionTryOnContractService tryOnContracts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setTryOnContracts(FashionTryOnContractService value){tryOnContracts=value;}
    public static final String ACTION="TRY_ON_SINGLE";
    private final FashionExternalSelectionStore selections;
    private final FashionDatasetCandidateService catalog;
    private final FashionPersonTemplateService templates;
    private final StorefrontPersonPhotoService photos;
    private final LocalImageAssetStore images;
    private final ImageAssetMetadataStore metadata;
    private final VirtualTryOnService renderer;
    private final ImageInspectionService inspection;
    private final ImageTaskStatusStore tasks;
    private final ImageTaskRunner runner;
    private final ImageTaskCompletionPublisher completion;
    private final FashionTryOnProperties properties;
    private final JdbcTemplate jdbc;

    public StorefrontSingleTryOnService(FashionExternalSelectionStore selections,FashionDatasetCandidateService catalog,
            FashionPersonTemplateService templates,StorefrontPersonPhotoService photos,LocalImageAssetStore images,
            ImageAssetMetadataStore metadata,VirtualTryOnService renderer,ImageInspectionService inspection,
            ImageTaskStatusStore tasks,ImageTaskRunner runner,ImageTaskCompletionPublisher completion,
            FashionTryOnProperties properties,JdbcTemplate jdbc) {
        this.selections=selections;this.catalog=catalog;this.templates=templates;this.photos=photos;
        this.images=images;this.metadata=metadata;this.renderer=renderer;this.inspection=inspection;
        this.tasks=tasks;this.runner=runner;this.completion=completion;this.properties=properties;this.jdbc=jdbc;
    }

    public FashionExternalCandidate selected(String user) {
        var anchor=selections.currentAnchor(user).orElseThrow(()->new IllegalArgumentException("请先选中一件上衣或下装"));
        var recommendation=selections.currentRecommendation(user).orElse(null);
        String code=recommendation==null||recommendation.selectedRank()==null?anchor.candidateCode():
            recommendation.options().stream().filter(o->o.rank()==recommendation.selectedRank()).map(FashionExternalSelectionStore.RecommendationOption::candidateCode).findFirst().orElse(anchor.candidateCode());
        var item=catalog.findByCandidateCode(code).orElseThrow(()->new IllegalArgumentException("这件衣服已不可用，请重新选款"));
        if(!Set.of("TOP","BOTTOM","OUTERWEAR").contains(item.categoryCode()))throw new IllegalArgumentException("请选择上衣或下装后再单件试穿");
        if(code.equals(anchor.candidateCode())&&(!item.imageAssetId().equals(anchor.imageAssetId())||item.imageAssetVersion()!=anchor.imageAssetVersion()))
            throw new IllegalArgumentException("选款图片版本已变化，请重新选款");
        return item;
    }

    public String identity(String user) {
        try { var c=selected(user);return LocalImageAssetStore.sha256((c.candidateCode()+":"+c.imageAssetId()+":"+c.imageAssetVersion()).getBytes(StandardCharsets.UTF_8)); }
        catch(IllegalArgumentException invalid){return "";}
    }

    public Outcome start(String journey,String user) {
        var candidate=selected(user);
        if(!photos.activate(journey,user)) {
            String guidance=photos.current(journey,user).map(p->p.guidance()).filter(g->g!=null&&!g.isBlank()).orElse("");
            String text=(guidance.isBlank()?"":guidance+"\n")+"这件已选好。请上传一张清晰的全身照，收到后只换这件，其他衣服保持原样。";
            return new Outcome(new LocalChatController.MessageView("TEXT",text,List.of()),
                List.of(new QuickAction("TRY_ON_PHOTO","拍照试穿这件"),new QuickAction("CANCEL_TRY_ON","先不试穿")),
                StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(ACTION,identity(user)));
        }
        var template=templates.active(user).orElseThrow(()->new IllegalArgumentException("人物照片未启用，请重新拍照"));
        var person=images.find(user,template.sourceAssetId(),template.sourceAssetVersion()).orElseThrow(()->new IllegalArgumentException("人物照片已失效，请重新拍照"));
        String binding="single-tryon:"+journey+":"+identity(user)+":"+person.assetId()+":v"+person.version();
        var existing=tasks.recent(user,500).stream().filter(t->binding.equals(t.retryPrompt())&&t.status()!=ImageTaskStatusStore.Status.FAILED).findFirst();
        if(existing.isPresent()) {
            var task=existing.get();
            var result=task.status()==ImageTaskStatusStore.Status.SUCCEEDED?images.find(user,task.resultAssetId(),task.resultVersion()):Optional.<LocalImageAssetStore.StoredImage>empty();
            var attachments=result.map(i->List.of(new LocalChatController.AttachmentView("单件试穿效果",i.mediaType(),
                "data:"+i.mediaType()+";base64,"+Base64.getEncoder().encodeToString(images.readBytes(i)),0,null))).orElse(List.of());
            String text=task.status()==ImageTaskStatusStore.Status.UNKNOWN?"上次试穿的结果还没核实，选款已保留。先查原任务结果，避免重复生成。":result.isPresent()?"这件的试穿效果已经好了，另一件衣服保持原样。要继续配一件吗？":"这件正在试穿中，完成后会自动发图，不会重复生成。";
            return new Outcome(new LocalChatController.MessageView("TEXT",text,attachments),afterSingle(candidate),StorefrontTurnStore.WorkflowTransition.clear());
        }
        byte[] garmentBytes=catalog.image(candidate).orElseThrow(()->new IllegalArgumentException("这件衣服的图片暂时无法读取"));
        var garment=images.saveIncomingIdempotent(user,"已选单品试穿参考",garmentBytes,candidate.imageMediaType(),"single-reference:"+identity(user));
        metadata.record(user,garment,images instanceof OssImageAssetStore?"oss":"local");
        if(plans!=null)plans.singleTryOn(user);
        var contract=tryOnContracts==null?com.example.ykdsummer.fashion.domain.FashionTryOnContract.empty():tryOnContracts.single(user,candidate);
        var task=tasks.start(user,ImageTaskStatusStore.Operation.REVISION,binding,garment.assetId(),garment.version());
        String identity=identity(user);
        if(!runner.submit(ImageWorkContext.wrap(user,task.taskId(),()->execute(journey,user,task,identity,person,garment,candidate,contract)))) {
            fail(user,task.taskId(),"试穿队列暂时繁忙，选款已保留，可以重试。",true);
            return new Outcome(new LocalChatController.MessageView("TEXT","试穿队列暂时繁忙，选款和照片都已保留。请稍后点击重试。",List.of()),
                List.of(new QuickAction(ACTION,"重新试穿这件")),StorefrontTurnStore.WorkflowTransition.clear());
        }
        if(learning!=null)try{learning.tryOnStarted(user,List.of(candidate.candidateCode()));}catch(RuntimeException unavailable){/* An accepted task must not be retried for a learning write. */}
        return new Outcome(new LocalChatController.MessageView("TEXT","正在把“"+candidate.displayName()+"”穿到你身上，其他衣服保持原样。完成后会自动发图。",List.of()),
            List.of(new QuickAction("FIND_COMPANION",companionLabel(candidate)),new QuickAction("BACK_TO_CANDIDATES","重新选一件")),
            StorefrontTurnStore.WorkflowTransition.clear());
    }

    /** Natural-language tools resolve the active journey on the server, never from a model supplied account id. */
    public Outcome startForActiveJourney(String user) {
        String journey=jdbc.query("SELECT id FROM storefront_journeys WHERE scoped_user_id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP ORDER BY started_at DESC LIMIT 1",
            rs->rs.next()?rs.getString(1):null,user);
        if(journey==null)throw new IllegalArgumentException("请在本次门店体验中选款后试穿");
        return start(journey,user);
    }

    public List<QuickAction> eventActions(String user,String taskId) {
        var t=tasks.find(user,taskId).orElse(null);
        if(t==null||!t.retryPrompt().startsWith("single-tryon:"))return List.of();
        String current=identity(user);
        if(current.isBlank()||!t.retryPrompt().contains(":"+current+":"))return List.of();
        try {return t.status()==ImageTaskStatusStore.Status.SUCCEEDED?afterSingle(selected(user)):
            List.of(new QuickAction(ACTION,"重新试穿这件"),new QuickAction("FIND_COMPANION",companionLabel(selected(user))),new QuickAction("BACK_TO_CANDIDATES","重新选一件"));}
        catch(IllegalArgumentException invalid){return List.of();}
    }

    public static String companionLabel(FashionExternalCandidate c){return "BOTTOM".equals(c.categoryCode())?"帮我搭一件上衣":"帮我搭一件下装";}
    public static List<QuickAction> afterSingle(FashionExternalCandidate c){return List.of(new QuickAction("FIND_COMPANION",companionLabel(c)),new QuickAction("BACK_TO_CANDIDATES","重新选一件"),new QuickAction("MORE_OPTIONS","换一批"));}

    private boolean current(String journey,String user,String expected,LocalImageAssetStore.StoredImage person) {
        return expected.equals(identity(user))&&photos.current(journey,user).filter(p->p.ready()).isPresent()
            &&templates.active(user).filter(p->p.sourceAssetId().equals(person.assetId())&&p.sourceAssetVersion()==person.version()).isPresent();
    }
    private boolean inFlight(String user,String task,LocalImageAssetStore.StoredImage person,LocalImageAssetStore.StoredImage garment) {
        return (resultGuard==null||resultGuard.allowInFlight(user,task))
            &&images.find(user,person.assetId(),person.version()).isPresent()
            &&images.find(user,garment.assetId(),garment.version()).isPresent();
    }
    private void execute(String journey,String user,ImageTaskStatusStore.ImageTask task,String expected,
            LocalImageAssetStore.StoredImage person,LocalImageAssetStore.StoredImage garment,FashionExternalCandidate c,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract) {
        Instant deadline=task.startedAt().plus(properties.getWorkflowTimeout());String correction="";
        try {
            for(int attempt=0;attempt<2;attempt++) {
                if(!inFlight(user,task.taskId(),person,garment)){fail(user,task.taskId(),"原试穿已取消、会话已结束或原图不可用。",false);return;}
                Duration remaining=Duration.between(Instant.now(),deadline);
                if(remaining.isNegative()||remaining.isZero())throw new IllegalStateException("试穿超时");
                Duration timeout=remaining.compareTo(properties.getProviderTimeout())<0?remaining:properties.getProviderTimeout();
                String fix=correction;
                VirtualTryOnService.TryOnResult result;
                try {
                    result=bounded(()->contract.present()?renderer.render(user,person,garment,c.categoryCode(),timeout,fix,contract):renderer.render(user,person,garment,c.categoryCode(),timeout,fix),timeout);
                } catch(RuntimeException providerFailure) {
                    if(Thread.currentThread().isInterrupted())throw providerFailure;
                    if(renderer.recoverableChannels()){
                        String message="图片结果正在后台核实，照片和选款已保留";tasks.unknown(user,task.taskId(),message);
                        completion.publish(ImageTaskCompletionEvent.pending(user,task.taskId(),message));return;
                    }
                    org.slf4j.LoggerFactory.getLogger(getClass()).warn("Single try-on provider attempt failed, task={}, attempt={}, type={}",task.taskId(),attempt+1,providerFailure.getClass().getSimpleName());
                    fail(user,task.taskId(),"图片提交结果待核实，暂未切换备用渠道，请勿重复提交。",true);
                    return;
                }
                if(!result.hasImage()){
                    if(result.pendingOutcome()){
                        tasks.unknown(user,task.taskId(),result.failureSummary());
                        completion.publish(ImageTaskCompletionEvent.pending(user,task.taskId(),result.failureSummary()));return;
                    }
                    fail(user,task.taskId(),result.failureSummary()==null||result.failureSummary().isBlank()
                        ?"图片服务没有返回结果，提交状态待核实，请勿重复提交。":result.failureSummary(),true);
                    return;
                }
                var output=images.saveGeneratedDetached(user,"single-tryon:"+c.displayName(),result.imageBytes(),result.remoteUrl());
                metadata.record(user,output,images instanceof OssImageAssetStore?"oss":"local");
                String audit=!result.reviewEvidence().isBlank()?result.reviewEvidence():bounded(()->audit(output,garment,person,c,contract),Duration.between(Instant.now(),deadline));
                images.annotate(user,output.assetId(),"单件换装审核："+audit);
                if(!passes(audit)){correction=audit.length()>400?audit.substring(0,400):audit;continue;}
                if(!inFlight(user,task.taskId(),person,garment)){fail(user,task.taskId(),"原试穿已取消、会话已结束或原图不可用。",false);return;}
                var completed=tasks.withOwnedTask(user,task.taskId(),()->{
                    if(current(journey,user,expected,person)&&(resultGuard==null||resultGuard.allow(user,task.taskId())))
                        tasks.withCurrentTask(user,task.taskId(),()->images.selectCurrent(user,output.assetId(),output.version()));
                    tasks.succeed(user,task.taskId(),output.assetId(),output.version());
                    try {completion.publish(new ImageTaskCompletionEvent(user,task.taskId(),result.imageBytes(),output.assetId(),output.version()));}
                    catch(RuntimeException deliveryFailure){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Single try-on result stored; delivery can be retried, task={}",task.taskId());}
                    return true;
                });
                if(completed.isEmpty())org.slf4j.LoggerFactory.getLogger(getClass()).info("Single try-on completion no longer eligible, task={}",task.taskId());
                return;
            }
            fail(user,task.taskId(),"这次单件试穿没有通过检查，已保留选款，可点击重新试穿。",true);
        }catch(RuntimeException failure){fail(user,task.taskId(),"单件试穿暂时没完成，选款和照片已保留，可以重试。",true);}
    }
    private String audit(LocalImageAssetStore.StoredImage output,LocalImageAssetStore.StoredImage garment,
            LocalImageAssetStore.StoredImage person,FashionExternalCandidate c,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract) {
        var target=CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->targetReview(List.of(output,garment),"第1张是单件试穿结果，第2张是唯一目标单品。只检查目标"+c.categoryCode()+
            "的类别、主要颜色、版型和图案相符；允许自然褶皱、透视和光照差异。可见结构有明确冲突应判FAIL，但被遮挡或不清晰的细节不得凭空判为相反结构，不能要求人物穿着时所有产品细节都无遮挡。"
            +"结果必须是人物穿衣效果而非拼贴。",ImageInspectionService.AuditScope.TARGET_GARMENT,contract)));
        var unchanged=CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->"OUTERWEAR".equals(c.categoryCode())
            ?inspection.inspectAuditReferences(List.of(output,person),preservationQuestion(c.categoryCode()),ImageInspectionService.AuditScope.PRESERVED_INNER_BOTTOM)
            :inspection.inspectAuditRegion(List.of(output,person),"BOTTOM".equals(c.categoryCode())?0:.58,
                "BOTTOM".equals(c.categoryCode())?.60:1,
                "第1张是换装结果局部，第2张是原人物同一局部；图片上方或下方截断是检查裁剪，不是生成缺陷。"
                    +replacementBoundary(c.categoryCode())+"裁剪内可能仍有被替换衣物的一部分，这些部分不属于保持检查。这里只检查未替换的另一半衣服，"
                    +("BOTTOM".equals(c.categoryCode())?"原上衣、外套和可见内搭必须保留。":"原下装和鞋必须保留。")
                    +"逐项比较实际可见的类别、主色、轮廓和图案；不得猜测裁剪外的衣物，不把自然褶皱、遮挡、光照或透视差异认成另一款。",
                    "BOTTOM".equals(c.categoryCode())?ImageInspectionService.AuditScope.PRESERVED_UPPER:ImageInspectionService.AuditScope.PRESERVED_BOTTOM)));
        var identity=CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(()->inspection.inspectAuditReferences(List.of(output,person,garment),personSceneQuestion(c.categoryCode())+ImageInspectionService.personAccessoryBoundary(),ImageInspectionService.AuditScope.PERSON_SCENE)));
        String clothes=target.join(),preserved=unchanged.join(),personScene=identity.join();
        var parts=List.of(Map.entry("衣物",clothes),Map.entry("保持",preserved),Map.entry("人物场景",personScene));
        String evidence=parts.stream().sorted(java.util.Comparator.comparing(p->passes(p.getValue())))
            .map(p->p.getKey()+"："+p.getValue()).collect(java.util.stream.Collectors.joining("；"));
        return (passes(clothes)&&passes(preserved)&&passes(personScene)?"PASS":"FAIL")+"\n"+evidence;
    }
    static String preservationQuestion(String category) {
        return "第1张是单件换装结果，第2张是原人物。"+replacementBoundary(category)+
            "另一半衣服、脸部可见特征、发型、姿势、身体比例、鞋、配饰和背景必须保持。允许新衣服产生自然褶皱、遮挡和轮廓差异。只审核未替换区域与人物场景；目标衣物是否匹配由另一项审核处理。";
    }
    private String targetReview(List<LocalImageAssetStore.StoredImage> images,String question,ImageInspectionService.AuditScope scope,com.example.ykdsummer.fashion.domain.FashionTryOnContract contract){
        return contract.present()?inspection.inspectAuditReferences(images,question,scope,contract):inspection.inspectAuditReferences(images,question,scope);
    }
    private static String replacementBoundary(String category) {
        return switch(category) {
            case "BOTTOM" -> "这次仅替换下装区域。原裤子或裙子的颜色、款式和轮廓应改变，不得因此判FAIL。原上身衣服（包括外套与可见内搭）必须保持。";
            case "OUTERWEAR" -> "这次仅替换外套层。原外套的颜色和款式应改变，不得因此判FAIL。原内搭和下装必须保持，白底参考图的空白不是白色内搭。";
            default -> "这次替换上衣区域。原上身衣着由目标上衣取代、覆盖属于允许的变化，不得因原上身外套或内搭颜色、款式消失或被覆盖判FAIL。原下装必须保持。";
        };
    }
    static String personSceneQuestion(String category) {
        return "第1张是单件换装结果，第2张是原人物；这里只检查人物与场景，不审核衣服，衣物保持由独立局部检查负责。"
            +replacementBoundary(category)
            +"同一人物的脸、发型、实际肢体姿势、身体比例、鞋、配饰、背景与镜头角度必须基本保持。"
            +"长裤换短裤或长袖换短袖引起的皮肤露出、衣物长度及遮挡变化属于允许的衣物变化，不等于腿长、臂长或姿势改变。"
            +"FAIL必须指出具体非衣物变化，例如脸部不同、手脚位置改变、身体拉伸、鞋或背景不同；不得仅以裤型、衣长、颜色或露肤变化为依据。"
            +"只按指定的人物与场景检查项说明可见依据。";
    }
    static boolean passes(String audit){return audit!=null&&!ImageInspectionService.isTemporaryUnavailableReply(audit)&&audit.strip().lines().findFirst().orElse("").equalsIgnoreCase("PASS");}
    private static <T>T bounded(Supplier<T> work,Duration timeout){
        if(timeout.isNegative()||timeout.isZero())throw new IllegalStateException("截止时间已到");
        var future=CompletableFuture.supplyAsync(RecommendationPreferenceContext.wrap(work));
        try{return future.get(Math.max(1,timeout.toMillis()),TimeUnit.MILLISECONDS);}
        catch(InterruptedException interrupted){future.cancel(true);Thread.currentThread().interrupt();throw new IllegalStateException("请求中断");}
        catch(ExecutionException|TimeoutException failed){future.cancel(true);throw new IllegalStateException("请求未完成");}
    }
    private void fail(String user,String task,String reason,boolean notify){tasks.fail(user,task,reason);if(notify)completion.publish(new ImageTaskCompletionEvent(user,task,new byte[0],"",0,reason));}
    public record Outcome(LocalChatController.MessageView reply,List<QuickAction> actions,StorefrontTurnStore.WorkflowTransition transition){}
}
