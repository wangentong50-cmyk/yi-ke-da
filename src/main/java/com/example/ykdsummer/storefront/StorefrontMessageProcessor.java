package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatIngressService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Persists web messages before putting them through the shared Agent ingress. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontMessageProcessor {
    private StorefrontPhotoObservationService observations;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setObservations(StorefrontPhotoObservationService value){observations=value;}
    private void observeOriginal(StorefrontTurnStore.Operation op,MessagePayload payload){
        if(observations==null||payload.images().size()!=1)return;
        var ref=payload.images().getFirst();
        try{observations.submit(op.journeyId(),op.scopedUserId(),op.requestId(),ref.assetId(),ref.version());}
        catch(RuntimeException failure){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Photo observation enqueue deferred, request={}, type={}",op.requestId(),failure.getClass().getSimpleName());}
    }
    private StorefrontCandidatePresentation candidatePresentation;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setCandidatePresentation(StorefrontCandidatePresentation value){candidatePresentation=value;}
    private final LocalChatIngressService ingress;
    private final LocalImageAssetStore assets;
    private final StorefrontTurnStore turns;
    private final ObjectMapper json;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontTaskStateStore taskStates;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile com.example.ykdsummer.fashion.application.FashionPersonTemplateService personTemplates;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonTemplates(com.example.ykdsummer.fashion.application.FashionPersonTemplateService templates) { personTemplates = templates; }
    private volatile com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporaryReferences;
    private volatile StorefrontSelectionAdvanceService selectionAdvance;
    private volatile StorefrontOwnClothesService ownClothes;
    private volatile StorefrontPersonPhotoService personPhotos;
    private StorefrontVisualGuideService visualGuide;
    private StorefrontRetainedOutfitService retainedOutfits;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontGarmentTaskStore garmentTasks;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontQuotedOutfitService quotedOutfits;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setRetainedOutfits(StorefrontRetainedOutfitService value){retainedOutfits=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setVisualGuide(StorefrontVisualGuideService value){visualGuide=value;}

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonPhotos(StorefrontPersonPhotoService service) { personPhotos = service; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelectionAdvance(StorefrontSelectionAdvanceService service) { selectionAdvance = service; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnClothes(StorefrontOwnClothesService service) { ownClothes = service; }

    public StorefrontMessageProcessor(LocalChatIngressService ingress, LocalImageAssetStore assets,
                                      StorefrontTurnStore turns, ObjectMapper json) {
        this.ingress = ingress;
        this.assets = assets;
        this.turns = turns;
        this.json = json;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTemporaryReferences(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore references) {
        this.temporaryReferences = references;
    }

    private StorefrontSingleTryOnService singleTryOn;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private StorefrontImageQuoteService imageQuotes;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSingleTryOn(StorefrontSingleTryOnService value){singleTryOn=value;}
    public StorefrontTurnStore.OperationSnapshot enqueueQuoted(String journey,String user,String request,String prompt,StorefrontImageQuoteService.Selector selector){
        return enqueueQuotedMany(journey,user,request,prompt,List.of(selector));
    }
    public StorefrontTurnStore.OperationSnapshot enqueueQuotedMany(String journey,String user,String request,String prompt,List<StorefrontImageQuoteService.Selector> selectors){
        if(!validRequestId(request))return new StorefrontTurnStore.OperationSnapshot(request,"INVALID",400,null);
        var refs=imageQuotes.resolveMany(journey,user,selectors,request);
        var payload=new MessagePayload(prompt,null,List.of(),"","","",StorefrontPhotoPurpose.AUTO,refs.size()==1?refs.getFirst():null,refs.size()==1?List.of():refs);
        var views=refs.stream().map(ref->new StorefrontImageQuoteService.View(ref.selector(),ref.kind(),ref.name(),ref.url())).toList();
        var timeline=new StorefrontAgentController.TimelineMessage("user",prompt,List.of(),List.of(),"",views.size()==1?views.getFirst():null,views.size()==1?List.of():views);
        String identity=refs.size()==1?prompt+"\nQUOTE:"+refs.getFirst().selector()+"\n"+refs.getFirst().sourceSha256():prompt+"\nQUOTES:"+refs.stream().map(r->r.selector()+":"+r.sourceSha256()).toList();
        return turns.enqueue(journey,request,"MESSAGE",StorefrontTurnStore.fingerprint(identity),payload,timeline);
    }

    /** Saves original images to the configured asset store, then atomically records the queued turn in MySQL. */
    public StorefrontTurnStore.OperationSnapshot enqueue(String journeyId, String scopedUserId,
            String requestId, String originalPrompt, StorefrontScenario scenario, List<AiImage> images) {
        return enqueue(journeyId, scopedUserId, requestId, originalPrompt, scenario, images,
                StorefrontPhotoPurpose.AUTO);
    }

    public StorefrontTurnStore.OperationSnapshot enqueue(String journeyId, String scopedUserId,
            String requestId, String originalPrompt, StorefrontScenario scenario, List<AiImage> images,
            String workflowAction, String workflowSourceRequestId, String workflowOutfitFingerprint) {
        return enqueue(journeyId, scopedUserId, requestId, originalPrompt, scenario, images,
                workflowAction, workflowSourceRequestId, workflowOutfitFingerprint, StorefrontPhotoPurpose.AUTO);
    }

    public StorefrontTurnStore.OperationSnapshot enqueue(String journeyId, String scopedUserId,
            String requestId, String prompt, StorefrontScenario scenario, List<AiImage> images,
            StorefrontPhotoPurpose purpose) {
        var pending = purpose == StorefrontPhotoPurpose.TRY_ON || purpose == StorefrontPhotoPurpose.REPLACE_PERSON
                ? turns.pendingTryOnPhoto(journeyId) : null;
        return enqueue(journeyId, scopedUserId, requestId, prompt, scenario, images,
                pending == null ? "" : pending.actionCode(), pending == null ? "" : pending.sourceRequestId(),
                pending == null ? "" : pending.outfitFingerprint(), purpose);
    }

    public StorefrontTurnStore.OperationSnapshot enqueue(String journeyId, String scopedUserId,
            String requestId, String originalPrompt, StorefrontScenario scenario, List<AiImage> images,
            String workflowAction, String workflowSourceRequestId, String workflowOutfitFingerprint,
            StorefrontPhotoPurpose purpose) {
        if(scenario==StorefrontScenario.MY_CLOTHES && purpose!=null && purpose!=StorefrontPhotoPurpose.AUTO)
            throw new IllegalArgumentException("本人衣物搭配与人物试穿照片用途冲突，请重新选择照片用途");
        String prompt = originalPrompt == null ? "" : originalPrompt.strip();
        if (!validRequestId(requestId))
            return new StorefrontTurnStore.OperationSnapshot(requestId, "INVALID", 400, null);
        List<ImageRef> refs = new ArrayList<>(images.size());
        List<LocalChatController.AttachmentView> userImages = new ArrayList<>(images.size());
        for (int index = 0; index < images.size(); index++) {
            AiImage image = images.get(index);
            var stored = assets.saveIncomingIdempotent("storefront-timeline:" + journeyId, "上传照片",
                    image.bytes(), image.mediaType(), requestId + ":user:" + index);
            refs.add(new ImageRef(stored.assetId(), stored.version(), image.mediaType()));
            userImages.add(new LocalChatController.AttachmentView("上传照片", image.mediaType(),
                    "/api/storefront/timeline-assets/" + stored.assetId() + "/" + stored.version(), 0, null));
        }
        String text = prompt.isBlank() ? scenarioLabel(scenario) : prompt;
        var userTimeline = new StorefrontAgentController.TimelineMessage("user", text, userImages, List.of(), "");
        StorefrontTurnStore.PendingWorkflow pending = turns.pendingTryOnPhoto(journeyId);
        boolean workflowConfirmed = scenario!=StorefrontScenario.MY_CLOTHES
                && (purpose==StorefrontPhotoPurpose.TRY_ON || purpose==StorefrontPhotoPurpose.REPLACE_PERSON)
                && images != null && !images.isEmpty() && pending != null
                && ("TRY_ON_SELECTED_OUTFIT".equals(workflowAction)
                    || "TRY_ON_TEMPORARY_OUTFIT".equals(workflowAction) || "TRY_ON_SINGLE".equals(workflowAction))
                && pending.actionCode().equals(safe(workflowAction))
                && pending.sourceRequestId().equals(safe(workflowSourceRequestId))
                && pending.outfitFingerprint().equals(safe(workflowOutfitFingerprint));
        boolean photoRetry="PHOTO_RECOGNITION_RETRY".equals(workflowAction)&&workflowSourceRequestId!=null&&!workflowSourceRequestId.isBlank();
        var payload = new MessagePayload(prompt, scenario == null ? null : scenario.name(), refs,
                workflowConfirmed||photoRetry ? workflowAction : "", workflowConfirmed||photoRetry ? workflowSourceRequestId : "",
                workflowConfirmed ? workflowOutfitFingerprint : "", purpose);
        String hash = StorefrontTurnStore.fingerprint(fingerprint(prompt, scenario, images) + "\n"
                + payload.workflowAction() + "\n" + payload.workflowSourceRequestId() + "\n"
                + payload.workflowOutfitFingerprint() + "\n" + payload.photoPurpose());
        var queued=turns.enqueue(journeyId, requestId, "MESSAGE", hash, payload, userTimeline);
        try(var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(scopedUserId,journeyId,requestId)){
            // The actual input is durable already; this log indexes it without duplicating attachment bytes.
            org.slf4j.LoggerFactory.getLogger("PIPELINE_TRACE").info("event=INPUT_STORED request={} journey={} rawHash={} characters={} images={} state={}",requestId,journeyId,
                com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.hash(originalPrompt),originalPrompt==null?0:originalPrompt.length(),refs.size(),queued.state());
        }
        return queued;
    }

    /** Called only by a worker holding the matching MySQL lease. */
    private com.example.ykdsummer.ai.service.TemporaryGarmentAnalysisTaskService photoTasks;
    @org.springframework.beans.factory.annotation.Autowired(required=false) public void setPhotoTasks(com.example.ykdsummer.ai.service.TemporaryGarmentAnalysisTaskService value){photoTasks=value;}
    private com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow photoRecognition;
    @org.springframework.beans.factory.annotation.Autowired(required=false) public void setPhotoRecognition(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow value){photoRecognition=value;}
    private com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer photoAnalyzer;
    @org.springframework.beans.factory.annotation.Autowired public void setPhotoAnalyzer(com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer value){photoAnalyzer=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.example.ykdsummer.fashion.application.ColorPolicyStore colorPolicies;

    public void execute(StorefrontTurnStore.Operation operation, String workerId) {
        Object body;
        int status;
        List<LocalChatController.AttachmentView> assistantImages = List.of();
        String kind = "错误";
        String text;
        boolean deliveryReplaySafe=false;
        com.example.ykdsummer.fashion.application.VisualRecommendationContext photoScope=null;
        var directionRetries=new ArrayList<String>();
        StorefrontTurnStore.WorkflowTransition transition = StorefrontTurnStore.WorkflowTransition.none();
        try (var taskExecution=com.example.ykdsummer.fashion.application.FashionTaskExecution.open(operation.scopedUserId(),operation.journeyId(),operation.requestId());
                var preferenceScope = com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(
                operation.scopedUserId(), operation.journeyId(), operation.requestId());
                var garmentTaskScope=com.example.ykdsummer.ai.orchestration.GarmentTaskContext.open(workerId,turns.progressEpoch(operation,workerId));
                var retainedScope=com.example.ykdsummer.ai.orchestration.RetainedGarmentContext.open(
                    operation.scopedUserId(),operation.journeyId(),operation.requestId(),retainedOutfits==null?List.of():retainedOutfits.snapshot(operation.journeyId(),operation.scopedUserId()));
                var guideTurn = com.example.ykdsummer.ai.orchestration.AgentGuideTurnOutcome.open();
                var colorScope=com.example.ykdsummer.fashion.application.EffectiveColorContext.open(colorPolicies==null?
                    com.example.ykdsummer.fashion.application.EffectiveColorPolicy.empty():colorPolicies.load(operation.scopedUserId(),operation.journeyId()))) {
            MessagePayload payload = json.readValue(operation.payloadJson(), MessagePayload.class);
            if(garmentTasks!=null&&payload.images().isEmpty()&&payload.references().isEmpty())garmentTasks.active(operation.scopedUserId(),operation.journeyId()).ifPresent(com.example.ykdsummer.ai.orchestration.GarmentTaskContext::offer);
            if(!payload.references().isEmpty()){
                var quoteImages=new ArrayList<com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage>();
                var quoteFacts=new ArrayList<com.example.ykdsummer.ai.orchestration.QuotedImageContext.Image>();
                for(var ref:payload.references()){
                    var image=payload.references().size()==1?imageQuotes.activate(operation.journeyId(),operation.scopedUserId(),ref):imageQuotes.activate(operation.journeyId(),operation.scopedUserId(),ref,false);quoteImages.add(image);
                    quoteFacts.add(new com.example.ykdsummer.ai.orchestration.QuotedImageContext.Image(ref.kind(),image.assetId(),image.version(),ref.sourceSha256(),ref.candidateCode(),ref.selector().requestId(),ref.facts(),operation.scopedUserId(),operation.journeyId(),payload.prompt(),imageQuotes.outfit(operation.journeyId(),operation.scopedUserId(),ref),imageQuotes.ownReferences(operation.scopedUserId(),ref)));
                }
                try(var quote=com.example.ykdsummer.ai.orchestration.QuotedImageContext.openAll(quoteFacts);
                    var gate=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(null)){
                    var reply=LocalChatController.view(quoteImages.size()==1?ingress.submitQuoted(operation.scopedUserId(),payload.prompt(),quoteImages.getFirst(),operation.requestId()):ingress.submitQuoted(operation.scopedUserId(),payload.prompt(),quoteImages,operation.requestId()));
                    deliveryReplaySafe=guideTurn.readOnly();
                    var attached=deliver(operation,reply,deliveryReplaySafe);
                    var nextActions=quotedOutfits!=null&&com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current()!=null?quotedOutfits.taskActions(attached.isEmpty()):reply.actions();var nextTransition=StorefrontTurnStore.WorkflowTransition.clear();
                    if(!guideTurn.quoteChoices().isEmpty()&&attached.isEmpty()){
                        var choices=guideTurn.quoteChoices();
                        if(turns.markQuoteSelection(operation,workerId,choices.stream().map(com.example.ykdsummer.ai.orchestration.QuotedImageContext.SelectionChoice::imageNumber).toList())){
                            nextActions=choices.stream().map(c->new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
                                "QUOTE_CHOOSE|"+operation.requestId()+"|"+c.imageNumber(),"选图"+c.imageNumber()+"："+c.displayName())).toList();
                        }
                    }
                    boolean planningRetry=guideTurn.planningFailed()&&attached.isEmpty()&&turns.markPlanningRetry(operation,workerId);
                    if(planningRetry)nextActions=planningRetryActions(operation);
                    if(com.example.ykdsummer.ai.orchestration.QuotedImageContext.assembled()!=null&&!guideTurn.tryOnSubmitted()
                            &&!attached.isEmpty()&&selectedOutfits!=null&&selectedOutfits.boardReadyForCurrentSelection(operation.scopedUserId())){
                        boolean hasPhoto=personPhotos!=null&&personPhotos.ready(operation.journeyId(),operation.scopedUserId());
                        nextActions=List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(hasPhoto?"TRY_ON":"TRY_ON_PHOTO",hasPhoto?"试穿这套":"拍照试穿这套"));
                        String identity=StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(),"TRY_ON_SELECTED_OUTFIT",selectedOutfits,temporaryReferences,assets);
                        nextTransition=StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto("TRY_ON_SELECTED_OUTFIT",identity);
                    }
                    var persisted=new LocalChatController.MessageView(reply.kind(),planningRetry&&(reply.text()==null||reply.text().isBlank())?"这次未能完成搭配，已保留引用图片和要求，可以按原要求重试。":reply.text(),attached,nextActions);
                    turns.completeOperation(operation,workerId,200,persisted,new StorefrontAgentController.TimelineMessage("assistant",persisted.text(),attached,persisted.actions(),persisted.kind()),nextTransition);
                }
                return;
            }
            StorefrontScenario scenario = effectiveScenario(payload);
            try (var ownPhoto = OwnPhotoRecognitionContext.open(scenario == StorefrontScenario.MY_CLOTHES
                    && payload.prompt().isBlank() && !payload.images().isEmpty())) {
            List<AiImage> images = new ArrayList<>(payload.images().size());
            for (ImageRef ref : payload.images()) {
                var stored = assets.find("storefront-timeline:" + operation.journeyId(), ref.assetId(), ref.version())
                        .orElseThrow(() -> new IllegalStateException("Queued image asset is missing"));
                byte[] bytes = assets.readBytes(stored);
                if (bytes == null || bytes.length == 0) throw new IllegalStateException("Queued image bytes are missing");
                images.add(new AiImage(ref.mediaType(), bytes, AiImage.Detail.AUTO));
            }
            if (payload.photoPurpose() == StorefrontPhotoPurpose.REPLACE_PERSON && payload.workflowAction().isBlank()
                    || payload.photoPurpose() == StorefrontPhotoPurpose.TRY_ON && payload.workflowAction().isBlank()) {
                capturePersonPhoto(operation, workerId, payload, images);
                return;
            }
            if("PHOTO_DIRECTION_CHOICE".equals(payload.workflowAction())&&photoRecognition!=null){
                String[] identity=payload.workflowSourceRequestId().split(":",-1);
                if(identity.length!=2)throw new IllegalArgumentException("方向选择无效");
                var selected=photoRecognition.get(operation.journeyId(),operation.scopedUserId(),identity[0]);
                if(!"NEEDS_DIRECTION".equals(selected.status())||!String.valueOf(selected.revision()).equals(identity[1]))throw new IllegalArgumentException("照片或方向已更新");
            }
            String directionResume=null;boolean resolvedPhoto=false;
            com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View directionPhoto=null;
            if(photoRecognition!=null&&images.isEmpty()&&!"PHOTO_RECOGNITION_CONTINUE".equals(payload.workflowAction())){
                var waitingDirections=photoRecognition.current(operation.journeyId(),operation.scopedUserId()).stream().filter(v->"NEEDS_DIRECTION".equals(v.status())).toList();
                var choice=com.example.ykdsummer.ai.service.PhotoMatchingIntent.resolve(payload.prompt());
                if(!waitingDirections.isEmpty()&&!choice.needsDirection()){
                    String batch=waitingDirections.getFirst().result().turnBinding();
                    var group=waitingDirections.stream().filter(v->v.result().turnBinding().equals(batch)).toList();
                    directionResume=waitingDirections.getFirst().resumePrompt()+"\n顾客补充："+com.example.ykdsummer.ai.service.PhotoMatchingIntent.customerText(payload.prompt());scenario=StorefrontScenario.MY_CLOTHES;
                    boolean reuse=photoAnalyzer!=null&&group.stream().allMatch(v->!v.result().garments().isEmpty());
                    if(!reuse)for(var v:group){var image=photoRecognition.image(operation.journeyId(),operation.scopedUserId(),v.id());images.add(new AiImage(image.mediaType(),assets.readBytes(image)));}
                    for(var v:group){
                        photoRecognition.prepareRetry(operation.journeyId(),operation.scopedUserId(),v.id(),v.revision());directionRetries.add(v.id());
                        if(photoTasks!=null)photoTasks.invalidate(operation.scopedUserId(),v.result().assetId(),v.result().version());
                        if(reuse){var result=photoAnalyzer.resolveDirection(operation.scopedUserId(),operation.requestId(),directionResume,v.result());var published=photoRecognition.finishDirection(operation.journeyId(),operation.scopedUserId(),v.id(),v.revision()+1,directionResume,result);if(group.size()==1)directionPhoto=published;}
                    }
                    resolvedPhoto=reuse;
                }
            }
            if("PHOTO_RECOGNITION_RETRY".equals(payload.workflowAction())&&photoRecognition!=null){
                String[] retry=payload.workflowSourceRequestId().split(":",-1);if(retry.length!=2)throw new IllegalArgumentException("照片重试版本无效");
                var old=photoRecognition.get(operation.journeyId(),operation.scopedUserId(),retry[0]);
                photoRecognition.prepareRetry(operation.journeyId(),operation.scopedUserId(),retry[0],Integer.parseInt(retry[1]));
                if(photoTasks!=null)photoTasks.invalidate(operation.scopedUserId(),old.result().assetId(),old.result().version());
            }
            String prompt = scenario == null ? payload.prompt() : scenario.instruction()
                    + (payload.prompt().isBlank() ? "" : "\n顾客补充：" + payload.prompt());
            if(directionResume!=null)prompt=scenario.instruction()+"\n顾客补充："+directionResume;
            if(visualGuide!=null&&(!images.isEmpty()||resolvedPhoto))photoScope=visualGuide.photoScope(operation,scenario==StorefrontScenario.MY_CLOTHES,directionResume==null?payload.prompt():directionResume);
            boolean recognitionContinue=resolvedPhoto||"PHOTO_RECOGNITION_CONTINUE".equals(payload.workflowAction());
            com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.View confirmedPhoto=directionPhoto;
            if(recognitionContinue&&!resolvedPhoto&&photoRecognition!=null){
                String[] confirmation=payload.workflowSourceRequestId().split(":",-1);
                if(confirmation.length!=2)throw new IllegalArgumentException("照片确认版本无效");
                var recognition=photoRecognition.get(operation.journeyId(),operation.scopedUserId(),confirmation[0]);
                confirmedPhoto=recognition;
                if(!java.util.Set.of("READY","TEXT_ONLY").contains(recognition.status())||!String.valueOf(recognition.revision()).equals(confirmation[1])||photoRecognition.pending(operation.journeyId(),operation.scopedUserId()))throw new IllegalArgumentException("照片属性已变化，请重新确认");
                if(temporaryReferences!=null&&"READY".equals(recognition.status())){temporaryReferences.rememberAnalysis(operation.scopedUserId(),recognition.result());temporaryReferences.remember(operation.scopedUserId(),recognition.result());}
                if(visualGuide!=null){
                    photoScope=visualGuide.continuationScope(operation);
                    var currentFacts=com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().query();
                    if(!currentFacts.isEmpty())prompt=("TEXT_ONLY".equals(recognition.status())?"用户明确不使用照片作为参考。":"照片衣物属性已确认。")+"按本次当前保存的条件继续检索和搭配，不从历史描述重置颜色或其他条件。当前条件："+json.writeValueAsString(currentFacts);
                }
            }
            if(photoRecognition!=null&&images.isEmpty()&&!resolvedPhoto&&!recognitionContinue&&photoRecognition.pending(operation.journeyId(),operation.scopedUserId())){
                var decision=photoRecognition.confirmFromText(operation.scopedUserId(),payload.prompt());
                if(decision!=null&&decision.accepted()&&!decision.pending()){
                    recognitionContinue=true;prompt=decision.resumePrompt()+"\n用户已确认照片属性，按原需求继续。";
                    confirmedPhoto=photoRecognition.current(operation.journeyId(),operation.scopedUserId()).stream().filter(v->"READY".equals(v.status())).findFirst().orElse(null);
                    if(visualGuide!=null)photoScope=visualGuide.continuationScope(operation);
                }
            }
            if(photoRecognition!=null&&images.isEmpty()&&photoRecognition.pending(operation.journeyId(),operation.scopedUserId())){
                String notice=com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.userQuestion(photoRecognition.current(operation.journeyId(),operation.scopedUserId()));if(notice.isBlank())notice="请回答下面的照片问题，原需求已保留。";
                var waitingReply=new LocalChatController.MessageView("TEXT",notice,List.of());
                turns.completeOperation(operation,workerId,200,waitingReply,new StorefrontAgentController.TimelineMessage("assistant",notice,List.of(),List.of(),"TEXT"));return;
            }
            if(recognitionContinue&&confirmedPhoto!=null) {
                java.util.Optional<StorefrontVisualGuideService.Result> resumed=visualGuide==null?java.util.Optional.empty():visualGuide.resumeConfirmedPhoto(operation,confirmedPhoto);
                if(resumed.isEmpty()&&ownClothes!=null) {
                    var facts=com.example.ykdsummer.fashion.application.VisualRecommendationContext.facts().query();
                    String query=facts.isEmpty()?"":json.writeValueAsString(facts);
                    resumed=ownClothes.resumeConfirmedRecognition(operation.scopedUserId(),confirmedPhoto,operation.requestId(),query)
                        .filter(r->r.accepted()&&r.reply()!=null).map(r->new StorefrontVisualGuideService.Result(LocalChatController.view(r.reply()),StorefrontTurnStore.WorkflowTransition.clear()));
                }
                if(resumed.isPresent()) {
                    var guided=resumed.get();var resumedReply=guided.reply();
                    deliveryReplaySafe=true;
                    var attached=deliver(operation,resumedReply,true);
                    var persisted=withGarmentTaskActions(resumedReply,attached,quotedOutfits);
                    turns.completeOperation(operation,workerId,200,persisted,new StorefrontAgentController.TimelineMessage("assistant",persisted.text(),attached,persisted.actions(),persisted.kind()),guided.transition());return;
                }
            }
            // Saved tasks are context, not a routing lock. Classify this message before deciding
            // whether it continues an old quote or switches to a different owned garment.
            if(visualGuide!=null && images.isEmpty()&&!recognitionContinue) {
                var guided=visualGuide.handle(operation,payload.prompt(),scenario);
                if(guided.isPresent()) {
                    var reply=guided.get().reply();
                    deliveryReplaySafe=guideTurn.readOnly();
                    var attached=deliver(operation,reply,deliveryReplaySafe);
                    var persisted=withGarmentTaskActions(reply,attached,quotedOutfits);
                    turns.completeOperation(operation,workerId,200,persisted,
                        new StorefrontAgentController.TimelineMessage("assistant",persisted.text(),attached,persisted.actions(),""),guided.get().transition());
                    return;
                }
                photoScope=visualGuide.continuationScope(operation);
            }
            prompt="[门店候选服饰来源：EXTERNAL_CANDIDATE；顾客保留的本人照片衣物使用已验证TEMPORARY_GARMENT锚点及TEMPORARY_IMAGE检索来源，不能替换为旧商品。视觉属性仅颜色、版型、面料观感、风格；不能核实成分、手感和护理。]\n"
                    +"[顾客沟通：默认一句结果，加一句必要原因即可；已有图片时不逐项复述商品名称和属性，不解释检索或排序规则。颜色替代/仅点缀等关键差异简短说清，真实错误与必要授权不得省略。已有选择按钮时不重复长篇追问，不虚构按钮。天气不合适时只留简短提醒，直接展示衣服，不再要求点内搭确认。顾客要求详细解释时再展开。]\n"+prompt;
            if(retainedOutfits!=null)prompt=retainedOutfits.context()+prompt;
            if (scenario == StorefrontScenario.MY_CLOTHES && !images.isEmpty()) {
                if (selectedOutfits != null) selectedOutfits.clear(operation.scopedUserId());
                if (temporaryReferences != null) temporaryReferences.clearUser(operation.scopedUserId());
            }
            if(!images.isEmpty())com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("PHOTO_IDENTIFY");
            boolean continuation = isActiveTryOnContinuation(operation, payload);
            StorefrontTurnStore.PendingWorkflow waiting = turns.pendingTryOnPhoto(operation.journeyId());
            if (!continuation && images.isEmpty() && waiting != null) {
                boolean hasPhoto = personPhotos != null
                        ? personPhotos.activate(operation.journeyId(), operation.scopedUserId())
                        : personTemplates != null && personTemplates.active(operation.scopedUserId()).isPresent();
                String photoRule = hasPhoto
                        ? "当前会话已有有效且已授权的人物模板。用户表达同意时直接复用该照片试穿当前搭配，无需重复上传全身照。"
                        : "用户表达同意但未附照片时，请其上传一张清晰全身照；侧身也可接受，不要求正脸或脚下留白。收到后自动试穿，不要让其重新描述意图。没有人物模板或本轮人物照时禁止提交试穿。";
                prompt = append(prompt, "[内部门店待办]\n上一条回复已主动询问是否试穿当前搭配，正在等待用户确认或全身照。"
                        + "请结合用户这条原话理解上下文；" + photoRule
                        + "用户拒绝或提出其他需求时按其真实意图处理。\n[/内部门店待办]");
            }
            if (!continuation) prompt = append(prompt, turns.sessionFeedbackContext(operation.journeyId()));
            if (continuation && images.size() != 1) {
                body = new LocalChatController.MessageView("TEXT",
                        "请单独上传一张清晰的全身照，我会继续试穿当前搭配。", List.of());
                status = 200;
                text = ((LocalChatController.MessageView) body).text();
                kind = "TEXT";
                turns.completeOperation(operation, workerId, status, body,
                        new StorefrontAgentController.TimelineMessage("assistant", text, List.of(), List.of(), kind));
                return;
            }
            if (continuation && StorefrontSingleTryOnService.ACTION.equals(payload.workflowAction()) && singleTryOn != null) {
                var pending=turns.pendingTryOnPhoto(operation.journeyId());
                if (pending==null || !pending.outfitFingerprint().equals(payload.workflowOutfitFingerprint())
                        || !pending.outfitFingerprint().equals(singleTryOn.identity(operation.scopedUserId()))) {
                    String changed="选中的衣服已经变化，请重新选择后再试穿。";
                    turns.completeOperation(operation,workerId,409,new LocalChatController.MessageView("TEXT",changed,List.of()),
                        new StorefrontAgentController.TimelineMessage("assistant",changed,List.of(),List.of(),"TEXT"),StorefrontTurnStore.WorkflowTransition.clear());return;
                }
                if (!captureForTryOn(operation, workerId, payload, images)) return;
                var outcome=singleTryOn.start(operation.journeyId(),operation.scopedUserId());
                var attached=persistReplyAttachments(operation.journeyId(),operation.requestId(),outcome.reply().attachments());
                var result=new LocalChatController.MessageView(outcome.reply().kind(),outcome.reply().text(),attached,outcome.actions());
                turns.completeOperation(operation,workerId,200,result,new StorefrontAgentController.TimelineMessage("assistant",result.text(),attached,outcome.actions(),"TEXT"),outcome.transition());return;
            }
            LocalChatController.MessageView reply;
            if (continuation) {
                StorefrontTurnStore.PendingWorkflow pending = turns.pendingTryOnPhoto(operation.journeyId());
                String currentFingerprint = StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(),
                        payload.workflowAction(), selectedOutfits, temporaryReferences, assets);
                if (pending == null || currentFingerprint.isBlank()
                        || !pending.outfitFingerprint().equals(payload.workflowOutfitFingerprint())
                        || !pending.outfitFingerprint().equals(currentFingerprint)) {
                    body = new LocalChatController.MessageView("TEXT",
                            "这套搭配在等待期间已经变化。为避免给你试错款，请重新生成并选择一套搭配后再上传全身照。", List.of());
                    status = 200;
                    text = ((LocalChatController.MessageView) body).text();
                    kind = "TEXT";
                    transition = StorefrontTurnStore.WorkflowTransition.clear();
                    turns.completeOperation(operation, workerId, status, body,
                            new StorefrontAgentController.TimelineMessage("assistant", text, List.of(), List.of(), kind),
                            transition);
                    return;
                }
                if (!captureForTryOn(operation, workerId, payload, images)) return;
                try (CurrentAgentWorkflowIntent.Scope intent = CurrentAgentWorkflowIntent.open(
                        payload.workflowAction(), payload.workflowSourceRequestId())) {
                    if(personPhotos!=null&&personTemplates!=null) {
                        var verifiedPhoto=personPhotos.current(operation.journeyId(),operation.scopedUserId()).filter(p->p.ready());
                        if(verifiedPhoto.isPresent())personTemplates.active(operation.scopedUserId())
                            .filter(p->p.id().equals(verifiedPhoto.get().templateId()))
                            .ifPresent(p->CurrentAgentWorkflowIntent.bindValidatedPerson(operation.scopedUserId(),p.sourceAssetId(),p.sourceAssetVersion(),verifiedPhoto.get().contentHash()));
                    }
                    reply = LocalChatController.view(ingress.submit(operation.scopedUserId(),
                            prompt, images, operation.requestId()));
                    if (intent.tryOnSubmitted()) transition = StorefrontTurnStore.WorkflowTransition.clear();
                }
            } else {
                reply = LocalChatController.view(
                        ingress.submit(operation.scopedUserId(), prompt, images, operation.requestId()));
            }
            if("PHOTO_RECOGNITION_RETRY".equals(payload.workflowAction()))finishStoppedPhotoRetry(operation,payload);
            boolean awaitingPhotoConfirmation=!continuation&&photoRecognition!=null&&photoRecognition.pending(operation.journeyId(),operation.scopedUserId());
            if(awaitingPhotoConfirmation)reply=new LocalChatController.MessageView("TEXT",com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow.userQuestion(photoRecognition.current(operation.journeyId(),operation.scopedUserId())),List.of());
            if (!continuation && personPhotos != null && images.size() == 1 && payload.images().size()==1) {
                var captured=personPhotos.remember(operation.journeyId(), operation.scopedUserId(), operation.requestId(),
                        payload.images().get(0), images.get(0),false);
                observeOriginal(operation,payload);
            }
            StorefrontSelectionAdvanceService.Outcome autoAdvance = null;
            if (!awaitingPhotoConfirmation && selectionAdvance != null && !guideTurn.plannedBoard() && !guideTurn.tryOnSubmitted()
                    && ("SELECT_OPTION".equals(guideTurn.action())||guideTurn.selectionSucceeded()&&guideTurn.requestsTryOn())) {
                autoAdvance = guideTurn.requestsTryOn()
                    ?selectionAdvance.advanceForTryOn(operation.journeyId(),operation.scopedUserId(),operation.requestId(),reply.text())
                    :selectionAdvance.advance(operation.journeyId(), operation.scopedUserId(), operation.requestId(), reply.text(), List.of());
                if (autoAdvance != null) reply = autoAdvance.reply();
            }
            boolean ownGarmentChoices = scenario == StorefrontScenario.MY_CLOTHES
                    && reply.attachments().stream().noneMatch(item -> item.selectionRank() > 0
                        && (item.selectionAction() == null
                            || !"TEMPORARY_IMAGE_CANDIDATE".equals(item.selectionAction().type())));
            var replyAttachments = ownGarmentChoices ? reply.attachments().stream().map(item ->
                    item.selectionAction() != null && "TEMPORARY_IMAGE_CANDIDATE".equals(item.selectionAction().type())
                        ? new LocalChatController.AttachmentView(item.name(), item.mediaType(), item.dataUrl(), 0, null)
                        : item).toList() : reply.attachments();
            com.example.ykdsummer.fashion.application.FashionPipelineProgress.stage("PACKAGING");
            long attachmentStarted=System.nanoTime();
            deliveryReplaySafe=guideTurn.readOnly();
            if(taskStates!=null&&deliveryReplaySafe)stageDelivery(operation,new LocalChatController.MessageView(reply.kind(),reply.text(),replyAttachments,reply.actions()));
            if(colorPolicies!=null&&com.example.ykdsummer.fashion.application.FashionTaskExecution.snapshot()==null)colorScope.replace(colorPolicies.load(operation.scopedUserId(),operation.journeyId()));
            assistantImages = persistReplyAttachments(operation.journeyId(), operation.requestId(), replyAttachments);
            org.slf4j.LoggerFactory.getLogger(StorefrontMessageProcessor.class).info("Storefront candidate attachments saved, images={}, durationMs={}",assistantImages.size(),(System.nanoTime()-attachmentStarted)/1_000_000);
            List<com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction> actions = List.of();
            text = reply.text();
            boolean replyHasImage = assistantImages.stream().anyMatch(item -> item.mediaType() != null
                    && item.mediaType().startsWith("image/"));
            boolean temporaryBoardReady = temporaryReferences != null
                    && temporaryReferences.boardReadyForCurrentSelection(operation.scopedUserId(), assets);
            boolean selectedBoardReady = selectedOutfits != null
                    && selectedOutfits.boardReadyForCurrentSelection(operation.scopedUserId());
            String tryOnAction = temporaryBoardReady ? "TRY_ON_TEMPORARY_OUTFIT" : "TRY_ON_SELECTED_OUTFIT";
            String outfitFingerprint = StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(), tryOnAction,
                    selectedOutfits, temporaryReferences, assets);
            if (autoAdvance != null) {
                actions = autoAdvance.actions();
                transition = autoAdvance.transition();
            } else if (!continuation && replyHasImage
                    && (guideTurn.plannedBoard() || guideTurn.action().isBlank())
                    && assistantImages.stream().noneMatch(item -> item.selectionRank() > 0)
                    && (temporaryBoardReady || selectedBoardReady)
                    && !outfitFingerprint.isBlank()) {
                boolean hasPhoto = personPhotos != null ? personPhotos.ready(operation.journeyId(), operation.scopedUserId())
                        : personTemplates != null && personTemplates.active(operation.scopedUserId()).isPresent();
                actions = StorefrontGuideUiPolicy.afterBoard(hasPhoto);
                text = StorefrontGuideUiPolicy.readyBoardMessage(hasPhoto);
                transition = StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(tryOnAction, outfitFingerprint);
            }
            if (guideTurn.tryOnSubmitted()) transition = StorefrontTurnStore.WorkflowTransition.clear();
            if (!awaitingPhotoConfirmation && !recognitionContinue && scenario == StorefrontScenario.MY_CLOTHES && ownClothes != null
                    && !guideTurn.tryOnSubmitted() && !guideTurn.plannedBoard()
                    && ownGarmentChoices) {
                var choices = ownClothes.choices(operation.scopedUserId(), images);
                if (!choices.isEmpty()) {
                    actions = choices;
                    // Vision facts belong to the backend reference context. The customer needs
                    // the next choice, rather than a second, full description of their photo.
                    text = "照片收到了。你想搭配上装还是下装？选中喜欢的款式后，我会直接给你搭配图。";
                    transition = StorefrontTurnStore.WorkflowTransition.clear();
                } else if (OwnPhotoRecognitionContext.awaitingDirection()) {
                    actions = List.of();
                    text = "这张照片里没能清楚识别出上装或下装。请拍清楚想搭配的衣服，我再帮你找配套单品。";
                    transition = StorefrontTurnStore.WorkflowTransition.clear();
                }
            }
            if (guideTurn.declinesTryOn()) {
                transition = StorefrontTurnStore.WorkflowTransition.clear();
                actions = List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
                        "BACK_TO_CANDIDATES", "重新选一件"),
                        new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("MORE_OPTIONS", "换一批"));
            } else if (actions.isEmpty() && "SELECT_OPTION".equals(guideTurn.action())) {
                boolean selected = (selectedOutfits != null && selectedOutfits.selected(operation.scopedUserId()).isPresent())
                        || (temporaryReferences != null
                            && temporaryReferences.selectedExternalCandidate(operation.scopedUserId()).isPresent());
                if (selected) {
                    actions = List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction(
                            "MAKE_BOARD", "看搭配效果"),
                            new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", "重新选一件"),
                            new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("MORE_OPTIONS", "换一批"));
                    transition = StorefrontTurnStore.WorkflowTransition.clear();
                }
            }
            if(quotedOutfits!=null&&com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current()!=null
                    &&assistantImages.stream().anyMatch(a->a.selectionAction()!=null&&a.selectionAction().recommendationId()!=null&&a.selectionAction().recommendationId().startsWith("gt:")))
                actions=quotedOutfits.taskActions(false);
            if(guideTurn.planningFailed()&&assistantImages.isEmpty()&&turns.markPlanningRetry(operation,workerId)){actions=planningRetryActions(operation);if(text==null||text.isBlank())text="这次未能完成处理，已保留原图和要求，可以按原要求重试。";}
            body = new LocalChatController.MessageView(reply.kind(), text, assistantImages, actions);
            status = 200;
            kind = reply.kind();
            turns.completeOperation(operation, workerId, status, body,
                    new StorefrontAgentController.TimelineMessage("assistant", text, assistantImages, actions, kind),
                    transition);
            return;
            }
        } catch (StorefrontCandidatePresentation.DeliveryRejected rejected) {
            rejectDelivery(operation,workerId,rejected,deliveryReplaySafe);
            return;
        } catch (IllegalArgumentException invalid) {
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("MESSAGE_EXECUTION_REJECTED",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.failure(invalid));
            body=new StorefrontAgentController.ErrorView("PHOTO_OR_CONDITIONS_CHANGED","照片或条件已更新，请按最新提示继续。");status=409;text=((StorefrontAgentController.ErrorView)body).message();
        } catch (RuntimeException | JsonProcessingException failure) {
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("MESSAGE_EXECUTION_FAILED",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.failure(failure));
            body = new StorefrontAgentController.ErrorView("AGENT_UNAVAILABLE",
                    "服务暂时没有响应，这次对话已保留。你可以继续补充需求，或稍后再试");
            status = 503;
            text = ((StorefrontAgentController.ErrorView) body).message();
        } finally {
            if(photoScope!=null)photoScope.close();
            if(photoRecognition!=null)for(String id:directionRetries)photoRecognition.finishRetry(operation.journeyId(),operation.scopedUserId(),id);
        }
        turns.completeOperation(operation, workerId, status, body,
                new StorefrontAgentController.TimelineMessage("assistant", text, assistantImages, List.of(), kind),
                transition);
    }

    private boolean captureForTryOn(StorefrontTurnStore.Operation op, String worker, MessagePayload payload, List<AiImage> images) {
        if (personPhotos == null) return true;
        observeOriginal(op,payload);
        var capture = personPhotos.remember(op.journeyId(), op.scopedUserId(), op.requestId(), payload.images().getFirst(), images.getFirst(), true);
        if (capture.ready() && personPhotos.activate(op.journeyId(), op.scopedUserId())) return true;
        personPhotoReply(op, worker, capture.guidance().isBlank() ? "这张照片暂时不能用于试穿，请重新拍照。" : capture.guidance(), false);
        return false;
    }

    private void capturePersonPhoto(StorefrontTurnStore.Operation op, String worker, MessagePayload payload, List<AiImage> images) {
        if (personPhotos == null || images.size() != 1) {
            personPhotoReply(op, worker, "请单独上传一张人物全身照。", false);
            return;
        }
        observeOriginal(op,payload);
        var capture = personPhotos.remember(op.journeyId(), op.scopedUserId(), op.requestId(), payload.images().getFirst(), images.getFirst(), true);
        String text = capture.accepted() ? "本次试穿照片已更新，后续换款会沿用这张照片。"
                : (capture.guidance().isBlank() ? "这张照片暂时不能用于试穿，请重新拍照。" : capture.guidance()) + " 原来的照片和搭配已保留。";
        personPhotoReply(op, worker, text, capture.ready());
    }

    private void personPhotoReply(StorefrontTurnStore.Operation op, String worker, String text, boolean ready) {
        boolean boardReady = temporaryReferences != null && temporaryReferences.boardReadyForCurrentSelection(op.scopedUserId(), assets)
                || selectedOutfits != null && selectedOutfits.boardReadyForCurrentSelection(op.scopedUserId());
        var actions = ready && boardReady ? StorefrontGuideUiPolicy.afterBoard(true)
                : ready ? List.<com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction>of()
                : List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("RETAKE_PERSON_PHOTO", "重新拍照"));
        var reply = new LocalChatController.MessageView("TEXT", text, List.of(), actions);
        turns.completeOperation(op, worker, 200, reply,
                new StorefrontAgentController.TimelineMessage("assistant", text, List.of(), actions, "TEXT"),
                StorefrontTurnStore.WorkflowTransition.none());
    }

    private void finishStoppedPhotoRetry(StorefrontTurnStore.Operation operation,MessagePayload payload){
        if(photoRecognition==null)return;String id=payload.workflowSourceRequestId().split(":")[0];
        try{var old=photoRecognition.get(operation.journeyId(),operation.scopedUserId(),id);var task=photoTasks==null?null:photoTasks.status(operation.scopedUserId(),old.result().assetId(),old.result().version());
            if(task==null||!java.util.Set.of(com.example.ykdsummer.ai.service.TemporaryGarmentAnalysisTaskService.TaskStatus.PENDING,com.example.ykdsummer.ai.service.TemporaryGarmentAnalysisTaskService.TaskStatus.RUNNING).contains(task.status()))photoRecognition.finishRetry(operation.journeyId(),operation.scopedUserId(),id);
        }catch(IllegalArgumentException superseded){/* the new photo superseded the previous record */}
    }
    private static List<com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction> planningRetryActions(StorefrontTurnStore.Operation op){
        return List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("MESSAGE_RETRY|"+op.requestId(),"按原要求重试"));
    }
    public void resumeQuoteSelection(StorefrontTurnStore.Operation operation,String worker,String source,int imageNumber){
        try{
            var original=json.readValue(turns.quoteSelectionPayload(operation,worker,source,imageNumber),MessagePayload.class);
            var references=original.references();
            if(imageNumber>references.size())throw new IllegalArgumentException("原图片引用已变化，请重新选择");
            var selected=references.get(imageNumber-1);
            var resumed=new MessagePayload(original.prompt()+"\n（已通过按钮选择原引用中的图"+imageNumber+"，其他要求保持不变。）",
                original.scenarioId(),original.images(),original.workflowAction(),original.workflowSourceRequestId(),original.workflowOutfitFingerprint(),original.photoPurpose(),selected,List.of());
            execute(new StorefrontTurnStore.Operation(operation.journeyId(),operation.requestId(),"MESSAGE_RETRY",json.writeValueAsString(resumed),operation.scopedUserId()),worker);
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalArgumentException("原请求信息暂不可用，请重新引用图片");}
    }
    private List<com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction> deliveryRetryActions(StorefrontTurnStore.Operation op,String worker,boolean replaySafe){
        if(!replaySafe)return List.of();
        if(taskStates!=null&&taskStates.hasStaged(op.scopedUserId(),op.journeyId(),op.requestId())&&turns.markPlanningRetry(op,worker))return planningRetryActions(op);
        var task=garmentTasks==null?null:garmentTasks.byRequest(op.scopedUserId(),op.journeyId(),op.requestId()).orElse(null);
        if(task!=null&&task.conditions().garments().size()==1)return List.of(new com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction("GARMENT_RETRY|"+op.requestId()+"|"+task.revision(),"按原要求重试"));
        return turns.markPlanningRetry(op,worker)?planningRetryActions(op):List.of();
    }
    public void rejectDelivery(StorefrontTurnStore.Operation op,String worker,StorefrontCandidatePresentation.DeliveryRejected rejected,boolean readOnly){
        if(taskStates!=null)taskStates.load(op.scopedUserId(),op.journeyId(),op.requestId()).ifPresent(s->taskStates.checkpoint(s,"DELIVERY_REJECTED",Map.of("code",rejected.code())));
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("DELIVERY_REJECTED",Map.of("code",rejected.code(),"reason",rejected.getMessage(),"previousResultsRetained",true));
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome("DELIVERY_CONDITIONS_CHANGED");
        var actions=deliveryRetryActions(op,worker,readOnly);String text="这批结果暂未通过条件核对，原衣物、要求和之前的结果已保留。";
        var view=new LocalChatController.MessageView("TEXT",text,List.of(),actions);
        Object body="WORKFLOW".equals(op.kind())?new StorefrontAgentController.WorkflowView(true,text,view,actions):view;
        turns.completeOperation(op,worker,200,body,new StorefrontAgentController.TimelineMessage("assistant",text,List.of(),actions,"TEXT"),StorefrontTurnStore.WorkflowTransition.none());
    }
    private boolean isActiveTryOnContinuation(StorefrontTurnStore.Operation operation, MessagePayload payload) {
        return tryOnPhotoContinuationEligible(payload)
                && turns.pendingTryOnPhoto(operation.journeyId(), payload.workflowSourceRequestId());
    }

    static boolean tryOnPhotoContinuationEligible(MessagePayload payload) {
        // The explicit upload purpose comes from the pending, server-bound workflow. A caption
        // must not send the same photograph into a different garment-recognition workflow.
        return payload != null && payload.scenarioId() == null
                && (safe(payload.prompt()).isBlank() || payload.photoPurpose() == StorefrontPhotoPurpose.TRY_ON)
                && payload.photoPurpose() != StorefrontPhotoPurpose.REPLACE_PERSON
                && ("TRY_ON_SELECTED_OUTFIT".equals(payload.workflowAction())
                || "TRY_ON_TEMPORARY_OUTFIT".equals(payload.workflowAction()) || "TRY_ON_SINGLE".equals(payload.workflowAction()));
    }

    static LocalChatController.MessageView withGarmentTaskActions(LocalChatController.MessageView reply,
            List<LocalChatController.AttachmentView> attached,StorefrontQuotedOutfitService quotedOutfits){
        var actions=reply.actions();
        if(quotedOutfits!=null&&com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current()!=null
                &&attached.stream().anyMatch(a->a.selectionAction()!=null&&"EXTERNAL_OUTFIT".equals(a.selectionAction().type()))){
            var taskActions=quotedOutfits.taskActions(false);if(!taskActions.isEmpty())actions=taskActions;
        }
        return new LocalChatController.MessageView(reply.kind(),reply.text(),attached,actions);
    }

    public List<LocalChatController.AttachmentView> persistReplyAttachments(String journeyId, String requestId,
            List<LocalChatController.AttachmentView> source) {
        var prepared=candidatePresentation==null?source:candidatePresentation.captureAll(journeyId,requestId,source);
        List<LocalChatController.AttachmentView> saved = new ArrayList<>(prepared.size());
        for (int index = 0; index < prepared.size(); index++) {
            var attachment = prepared.get(index);
            if (!attachment.mediaType().startsWith("image/") || attachment.dataUrl() == null
                    || !attachment.dataUrl().contains(",")) continue;
            byte[] bytes = Base64.getDecoder().decode(attachment.dataUrl().substring(
                    attachment.dataUrl().indexOf(',') + 1));
            var stored=timelineAttachment(journeyId, requestId, "assistant", index, attachment.name(),
                    attachment.mediaType(), bytes, attachment.selectionRank(), attachment.selectionAction());
            saved.add(new LocalChatController.AttachmentView(stored.name(),stored.mediaType(),stored.dataUrl(),stored.selectionRank(),stored.selectionAction(),attachment.candidateSnapshot()));
        }
        if(taskStates!=null){var o=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current();
            if(o!=null)taskStates.load(o.userId(),journeyId,requestId).ifPresent(s->taskStates.checkpoint(s,"DELIVERED",Map.of("attachments",saved.size(),"fingerprint",s.fingerprint())));}
        return saved;
    }

    private List<LocalChatController.AttachmentView> deliver(StorefrontTurnStore.Operation op,LocalChatController.MessageView reply,boolean readOnly){
        if(taskStates!=null&&readOnly)stageDelivery(op,reply);
        return persistReplyAttachments(op.journeyId(),op.requestId(),reply.attachments());
    }
    private void stageDelivery(StorefrontTurnStore.Operation op,LocalChatController.MessageView reply){
        if(reply.attachments().isEmpty()||reply.attachments().stream().anyMatch(a->a.selectionAction()==null||!StorefrontCandidatePresentation.supported(a.selectionAction().type())))return;
        var prepared=candidatePresentation==null?reply.attachments():candidatePresentation.recoveryMetadata(op.journeyId(),op.requestId(),reply.attachments());
        taskStates.stage(op.scopedUserId(),op.journeyId(),op.requestId(),new LocalChatController.MessageView(reply.kind(),reply.text(),prepared,reply.actions()));
    }

    /** Resume a saved read-only result, not the model/tool loop which produced it. */
    public boolean resumeDelivery(StorefrontTurnStore.Operation op,String worker,String source){
        if(taskStates==null)return false;
        try(var execution=com.example.ykdsummer.fashion.application.FashionTaskExecution.open(op.scopedUserId(),op.journeyId(),op.requestId());
            var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(op.scopedUserId(),op.journeyId(),op.requestId());
            var task=com.example.ykdsummer.ai.orchestration.GarmentTaskContext.open(worker,turns.progressEpoch(op,worker));
            var visual=com.example.ykdsummer.fashion.application.VisualRecommendationContext.open(null);
            var color=com.example.ykdsummer.fashion.application.EffectiveColorContext.open(com.example.ykdsummer.fashion.application.EffectiveColorPolicy.empty())){
            var replay=taskStates.resume(op.scopedUserId(),op.journeyId(),op.requestId(),source);if(replay==null)return false;
            if(garmentTasks!=null&&com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current()!=null)garmentTasks.save(com.example.ykdsummer.ai.orchestration.GarmentTaskContext.current());
            var images=persistReplyAttachments(op.journeyId(),op.requestId(),replay.attachments());
            var response=new LocalChatController.MessageView(replay.kind(),replay.text(),images,replay.actions());
            turns.completeOperation(new StorefrontTurnStore.Operation(op.journeyId(),op.requestId(),"MESSAGE_RETRY",op.payloadJson(),op.scopedUserId()),worker,200,response,
                new StorefrontAgentController.TimelineMessage("assistant",replay.text(),images,replay.actions(),replay.kind()),StorefrontTurnStore.WorkflowTransition.none());
            return true;
        }
    }

    private LocalChatController.AttachmentView timelineAttachment(String journeyId, String requestId,
            String role, int index, String name, String mediaType, byte[] bytes, int rank, SelectionAction action) {
        var stored = assets.saveIncomingIdempotent("storefront-timeline:" + journeyId, name, bytes, mediaType,
                requestId + ":" + role + ":" + index);
        return new LocalChatController.AttachmentView(name, mediaType,
                "/api/storefront/timeline-assets/" + stored.assetId() + "/" + stored.version(), rank, action);
    }

    private static String fingerprint(String prompt, StorefrontScenario scenario, List<AiImage> images) {
        StringBuilder value = new StringBuilder(prompt).append('\n')
                .append(scenario == null ? "" : scenario.name());
        for (AiImage image : images) value.append('\n').append(image.mediaType()).append(':')
                .append(StorefrontTurnStore.fingerprint(Base64.getEncoder().encodeToString(image.bytes())));
        return StorefrontTurnStore.fingerprint(value.toString());
    }

    static StorefrontScenario effectiveScenario(MessagePayload payload) {
        if (!safe(payload.scenarioId()).isBlank()) return StorefrontScenario.valueOf(payload.scenarioId());
        // Both the composer/drag upload and the named entry lead to the same photo guide.
        // A persisted try-on continuation or explicit user instruction keeps its own intent.
        if (payload.prompt().isBlank() && !payload.images().isEmpty()
                && safe(payload.workflowAction()).isBlank()) return StorefrontScenario.MY_CLOTHES;
        return null;
    }

    private static String scenarioLabel(StorefrontScenario scenario) {
        return scenario == null ? "请看这些照片" : switch (scenario) {
            case TOPS -> "我想挑上衣";
            case BOTTOMS -> "我想挑下装";
            case MATCH_TOP -> "用这件上衣搭配下装";
            case MATCH_BOTTOM -> "用这件下装搭配上衣";
            case MY_CLOTHES -> "用我的衣服搭配";
        };
    }

    private static boolean validRequestId(String requestId) {
        if (requestId == null) return false;
        try { return UUID.fromString(requestId).toString().equals(requestId); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static String append(String existing, String extra) {
        return existing == null || existing.isBlank() ? extra : existing.strip() + "\n\n" + extra;
    }

    public record ImageRef(String assetId, int version, String mediaType) { }
    public record MessagePayload(String prompt, String scenarioId, List<ImageRef> images,
                                 String workflowAction, String workflowSourceRequestId,
                                 String workflowOutfitFingerprint, StorefrontPhotoPurpose photoPurpose,StorefrontImageQuoteService.Reference quote,List<StorefrontImageQuoteService.Reference> quotes) {
        public MessagePayload(String prompt,String scenarioId,List<ImageRef> images,String workflowAction,String workflowSourceRequestId,String workflowOutfitFingerprint,StorefrontPhotoPurpose photoPurpose,StorefrontImageQuoteService.Reference quote){this(prompt,scenarioId,images,workflowAction,workflowSourceRequestId,workflowOutfitFingerprint,photoPurpose,quote,List.of());}
        public MessagePayload(String prompt,String scenarioId,List<ImageRef> images,String workflowAction,String workflowSourceRequestId,String workflowOutfitFingerprint,StorefrontPhotoPurpose photoPurpose){this(prompt,scenarioId,images,workflowAction,workflowSourceRequestId,workflowOutfitFingerprint,photoPurpose,null);}
        public MessagePayload(String prompt, String scenarioId, List<ImageRef> images,
                              String workflowAction, String workflowSourceRequestId, String workflowOutfitFingerprint) {
            this(prompt, scenarioId, images, workflowAction, workflowSourceRequestId, workflowOutfitFingerprint, StorefrontPhotoPurpose.AUTO);
        }
        public MessagePayload(String prompt, String scenarioId, List<ImageRef> images) {
            this(prompt, scenarioId, images, "", "", "");
        }
        public MessagePayload {
            prompt = safe(prompt);
            workflowAction = safe(workflowAction);
            workflowSourceRequestId = safe(workflowSourceRequestId);
            workflowOutfitFingerprint = safe(workflowOutfitFingerprint);
            photoPurpose = photoPurpose == null ? StorefrontPhotoPurpose.AUTO : photoPurpose;
            images = images == null ? List.of() : List.copyOf(images);
            quotes=quotes==null?List.of():List.copyOf(quotes);
            if(quotes.size()>StorefrontImageQuoteService.MAX_QUOTES||quote!=null&&!quotes.isEmpty())throw new IllegalArgumentException("图片引用数量或格式无效");
            // Normalize legacy queued payloads before any state-changing branch. MY_CLOTHES
            // never inherits a pending fitting workflow from another message.
            if("MY_CLOTHES".equals(scenarioId) && ("TRY_ON_SELECTED_OUTFIT".equals(workflowAction)
                    || "TRY_ON_TEMPORARY_OUTFIT".equals(workflowAction)||"TRY_ON_SINGLE".equals(workflowAction))) {
                workflowAction="";workflowSourceRequestId="";workflowOutfitFingerprint="";
            }
        }
        @com.fasterxml.jackson.annotation.JsonIgnore public List<StorefrontImageQuoteService.Reference> references(){return quote==null?quotes:List.of(quote);}
    }
    private static String safe(String value) { return value == null ? "" : value.strip(); }
}
