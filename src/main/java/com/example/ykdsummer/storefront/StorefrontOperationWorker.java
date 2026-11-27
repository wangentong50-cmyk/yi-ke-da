package com.example.ykdsummer.storefront;

import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.ai.orchestration.CurrentAgentWorkflowIntent;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionExternalSelectionStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Claims MySQL-backed storefront operations with a renewable lease and per-journey ordering. */
@Component
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontOperationWorker {
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.example.ykdsummer.ai.orchestration.AgentRecoveryStore recoveryStore;
    private com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow photoRecognition;
    @org.springframework.beans.factory.annotation.Autowired(required=false) public void setPhotoRecognition(com.example.ykdsummer.ai.service.PhotoRecognitionWorkflow value){photoRecognition=value;}
    private StorefrontLearningStore learning;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setLearning(StorefrontLearningStore value){learning=value;}
    private StorefrontOutfitHistoryService outfitHistory;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setOutfitHistory(StorefrontOutfitHistoryService value){outfitHistory=value;}
    private StorefrontCandidateFeedbackService candidateFeedback;
    private StorefrontVisualGuideService visualGuide;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setVisualGuide(StorefrontVisualGuideService value){visualGuide=value;}
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCandidateFeedback(StorefrontCandidateFeedbackService value) { candidateFeedback=value; }
    private static final Logger log = LoggerFactory.getLogger(StorefrontOperationWorker.class);
    private static final Duration LEASE = Duration.ofMinutes(2);

    private final StorefrontTurnStore turns;
    private final StorefrontMessageProcessor messages;
    private final LocalChatWorkflowActionService workflows;
    private final LocalChatCandidateActionService candidates;
    private final ObjectMapper json;
    private final StorefrontBrowseService browsing;
    private final FashionExternalSelectionStore externalSelections;
    private volatile FashionSelectedOutfitStore selectedOutfits;
    private volatile TemporaryGarmentReferenceStore temporaryReferences;
    private volatile LocalImageAssetStore imageAssets;
    private volatile FashionPersonTemplateService personTemplates;
    private volatile StorefrontPersonPhotoService personPhotos;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonPhotos(StorefrontPersonPhotoService service) { personPhotos = service; }
    private volatile com.example.ykdsummer.ai.service.FashionGuideReplyComposer guideComposer;
    private volatile com.example.ykdsummer.fashion.application.FashionAgentWorkflowContextProvider guideFacts;
    private volatile StorefrontConversationContextProvider conversationFacts;
    private volatile StorefrontSelectionAdvanceService selectionAdvance;
    private volatile StorefrontOwnClothesService ownClothes;
    private volatile StorefrontTryOnRecoveryService tryOnRecovery;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTryOnRecovery(StorefrontTryOnRecoveryService service) { tryOnRecovery = service; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setOwnClothes(StorefrontOwnClothesService service) { ownClothes = service; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelectionAdvance(StorefrontSelectionAdvanceService service) { selectionAdvance = service; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGuideComposer(com.example.ykdsummer.ai.service.FashionGuideReplyComposer composer) { guideComposer = composer; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setGuideFacts(com.example.ykdsummer.fashion.application.FashionAgentWorkflowContextProvider provider) { guideFacts = provider; }
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setConversationFacts(StorefrontConversationContextProvider provider) { conversationFacts = provider; }

    private final String workerId = UUID.randomUUID().toString();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), task -> {
        Thread thread = new Thread(task, "storefront-operation-worker");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    public StorefrontOperationWorker(StorefrontTurnStore turns, StorefrontMessageProcessor messages,
                                     LocalChatWorkflowActionService workflows,
                                     LocalChatCandidateActionService candidates, ObjectMapper json) {
        this(turns, messages, workflows, candidates, json, null, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public StorefrontOperationWorker(StorefrontTurnStore turns, StorefrontMessageProcessor messages,
                                     LocalChatWorkflowActionService workflows,
                                     LocalChatCandidateActionService candidates, ObjectMapper json,
                                     StorefrontBrowseService browsing,
                                     FashionExternalSelectionStore externalSelections) {
        this.turns = turns;
        this.messages = messages;
        this.workflows = workflows;
        this.candidates = candidates;
        this.json = json;
        this.browsing = browsing;
        this.externalSelections = externalSelections;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSelectedOutfits(FashionSelectedOutfitStore selectedOutfits) {
        this.selectedOutfits = selectedOutfits;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTemporaryReferences(TemporaryGarmentReferenceStore references) { this.temporaryReferences = references; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setImageAssets(LocalImageAssetStore imageAssets) { this.imageAssets = imageAssets; }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonTemplates(FashionPersonTemplateService personTemplates) { this.personTemplates = personTemplates; }

    @Scheduled(fixedDelay = 500)
    public void dispatch() {
        int capacity = workers.getMaximumPoolSize() + workers.getQueue().remainingCapacity();
        while (workers.getActiveCount() + workers.getQueue().size() < capacity) {
            StorefrontTurnStore.Operation operation;
            try {
                operation = turns.claimNext(workerId, LEASE);
            } catch (RuntimeException databaseFailure) {
                log.warn("Storefront operation polling failed: {}", databaseFailure.getClass().getSimpleName());
                return;
            }
            if (operation == null) return;
            try {
                workers.execute(() -> execute(operation));
            } catch (RejectedExecutionException saturated) {
                turns.release(operation, workerId);
                return;
            }
        }
    }

    @Scheduled(fixedDelay = 30000)
    public void renewLeases() {
        if (workers.getActiveCount() > 0) turns.renewLeases(workerId, LEASE);
    }

    private void execute(StorefrontTurnStore.Operation operation) {
        var turn=new com.example.ykdsummer.ai.orchestration.AgentTurnContext(operation.requestId(),operation.requestId(),
            Math.max(1,turns.progressEpoch(operation,workerId)),"storefront",Integer.toHexString(operation.scopedUserId().hashCode()),java.time.Instant.now(),null);
        try(var owner=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(operation.scopedUserId(),operation.journeyId(),operation.requestId());
            var trace=com.example.ykdsummer.ai.orchestration.AgentTurnContextHolder.open(turn);
            var diagnostic=com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.open(operation.requestId(),operation.journeyId(),
                (kind,data)->{if(decisions!=null)decisions.record(kind,data,0,0);})){
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("REQUEST_CLAIMED",turns.diagnosticState(operation));
            executeTracked(operation);
        }
    }
    private void executeTracked(StorefrontTurnStore.Operation operation) {
        long started=System.nanoTime();final int progressEpoch=turns.progressEpoch(operation,workerId);
        var executionBudget=new com.example.ykdsummer.ai.orchestration.AgentExecutionBudget(
                8,8)
                .limitDeadline(java.time.Instant.now().plusSeconds(150));
        try (var budgetScope=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(
                executionBudget);
                var taskExecution=com.example.ykdsummer.fashion.application.FashionTaskExecution.open(operation.scopedUserId(),operation.journeyId(),operation.requestId());
                var preferenceScope = com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(
                operation.scopedUserId(), operation.journeyId(),operation.requestId());
                var garmentTaskScope=com.example.ykdsummer.ai.orchestration.GarmentTaskContext.open(workerId,progressEpoch);
                var filterDiagnostics=com.example.ykdsummer.fashion.application.SearchFilterDiagnostics.open();
                var colorScope=com.example.ykdsummer.fashion.application.EffectiveColorContext.open(colorPolicies==null?
                    com.example.ykdsummer.fashion.application.EffectiveColorPolicy.empty():colorPolicies.load(operation.scopedUserId(),operation.journeyId()));
                var visualScope=visualGuide==null?null:visualGuide.scope(operation);
                var progressScope=com.example.ykdsummer.fashion.application.FashionPipelineProgress.open(u->{turns.progress(operation,workerId,progressEpoch,u);if(decisions!=null&&!u.timedStage().isBlank())decisions.record("PIPELINE_STAGE",java.util.Map.of("stage",u.timedStage(),"previewCount",u.previews().size()),u.elapsedMs(),u.previews().size());})) {
            if ("AUTO_BOARD".equals(operation.kind())) {
                executeBackgroundBoard(operation);
                return;
            }
            if(plans!=null)plans.begin(operation.journeyId(),operation.scopedUserId(),operation.requestId());
            if(plans!=null)executionBudget.onReservation(kind->plans.reserve(operation.journeyId(),operation.scopedUserId(),operation.requestId(),kind));
            if(recoveryStore!=null)recoveryStore.attach(executionBudget,operation.journeyId(),operation.scopedUserId(),operation.requestId(),kind->plans==null||plans.reserve(operation.journeyId(),operation.scopedUserId(),operation.requestId(),kind));
            if(decisions!=null) decisions.record("OPERATION_START",java.util.Map.of("operation",operation.kind()),0,0);
            if("PHOTO_RESUME".equals(operation.kind())){
                try{
                    String source=json.readTree(operation.payloadJson()).path("sourceRequestId").asText();
                    var resumed=visualGuide==null?java.util.Optional.<StorefrontVisualGuideService.Result>empty():visualGuide.resumeObservedPhoto(operation,source);
                    if(resumed.isEmpty()){turns.discardPhotoMatchResume(operation,workerId);if(visualGuide!=null)visualGuide.finishObservedResume(operation,source);return;}
                    var result=resumed.get();var reply=result.reply();
                    var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
                    var message=new com.example.ykdsummer.localchat.LocalChatController.MessageView(reply.kind(),reply.text(),attached,reply.actions());
                    turns.completeOperation(operation,workerId,200,message,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,reply.actions(),reply.kind()),result.transition());
                    visualGuide.finishObservedResume(operation,source);
                }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){turns.discardPhotoMatchResume(operation,workerId);}
                return;
            }
            if(!"MESSAGE".equals(operation.kind())&&!resumesQuotedMessage(operation,json)&&photoRecognition!=null&&photoRecognition.pending(operation.journeyId(),operation.scopedUserId())){
                String notice="请先确认照片衣物属性、补拍或选择不使用照片，再继续选款、换款和试穿。";
                finish(operation,409,new StorefrontAgentController.ErrorView("PHOTO_CONFIRMATION_REQUIRED",notice),notice);return;
            }
            if ("FEEDBACK".equals(operation.kind()) && candidateFeedback != null) {
                executeFeedback(operation);
                return;
            }
            if ("MESSAGE".equals(operation.kind())) {
                messages.execute(operation, workerId);
                return;
            }
            if ("WORKFLOW".equals(operation.kind())) {
                executeWorkflow(operation);
                return;
            }
            if ("SELECT".equals(operation.kind())) {
                executeSelection(operation);
                return;
            }
            finish(operation, 400, new StorefrontAgentController.ErrorView("UNSUPPORTED_OPERATION",
                    "这个操作暂不支持，请重新选择"), "这个操作暂不支持，请重新选择");
        } catch (StorefrontCandidatePresentation.DeliveryRejected rejected) {
            // Only already validated read-only continuation actions can retry their original task.
            String action="";try{action=json.readTree(operation.payloadJson()).path("actionId").asText("");}catch(Exception ignored){}
            boolean readOnly=action.startsWith("GARMENT_")||action.startsWith("MESSAGE_RETRY|")||"PHOTO_RESUME".equals(operation.kind());
            messages.rejectDelivery(operation,workerId,rejected,readOnly);
        } catch (RuntimeException failure) {
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome("EXECUTION_ERROR");
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("REQUEST_FAILURE",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.failure(failure));
            log.warn("Storefront operation failed, request={}, cause={}", operation.requestId(),
                    failure.getClass().getSimpleName());
            try {
                if ("AUTO_BOARD".equals(operation.kind())) {
                    if (turns.boardPublicationAllowed(operation)) finishBoardUnavailable(operation,"搭配图暂未完成，已保留你的选择。可以重试搭配图，或继续换款。");
                    else turns.deferOrDiscardBoard(operation,workerId);
                } else finish(operation, 503, new StorefrontAgentController.ErrorView("AGENT_UNAVAILABLE",
                        "服务暂时没有响应，这次对话已保留。你可以继续补充需求，或稍后再试"),
                        "服务暂时没有响应，这次对话已保留。你可以继续补充需求，或稍后再试");
            } catch (RuntimeException persistenceFailure) {
                log.error("Could not persist storefront operation outcome, request={}", operation.requestId(),
                        persistenceFailure);
            }
        } finally {
            recordOutcome(operation,started,executionBudget);
        }
    }

    private StorefrontSingleTryOnService singleTryOn;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontQuotedOutfitService quotedOutfits;
    static boolean resumesQuotedMessage(StorefrontTurnStore.Operation operation,ObjectMapper json){
        if(!"WORKFLOW".equals(operation.kind()))return false;
        try{return json.readTree(operation.payloadJson()).path("actionId").asText().startsWith("QUOTE_CHOOSE|");}
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid){return false;}
    }
    private StorefrontActionContextService actionContexts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setActionContexts(StorefrontActionContextService value){actionContexts=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSingleTryOn(StorefrontSingleTryOnService value){singleTryOn=value;}

    private void executeWorkflow(StorefrontTurnStore.Operation operation) {
        StorefrontAgentController.WorkflowPayload payload;
        try {
            payload = json.readValue(operation.payloadJson(), StorefrontAgentController.WorkflowPayload.class);
        } catch (JsonProcessingException invalid) {
            finish(operation, 400, new StorefrontAgentController.ErrorView("INVALID_OPERATION",
                    "这个操作信息不完整，请重新选择"), "这个操作信息不完整，请重新选择");
            return;
        }
        if(payload.actionId()!=null&&payload.actionId().startsWith("QUOTE_CHOOSE|")){
            try{
                String[] parts=payload.actionId().split("\\|",-1);
                if(parts.length!=3||!parts[1].equals(payload.sourceRequestId()))throw new IllegalArgumentException("请使用原消息的衣物选择按钮");
                messages.resumeQuoteSelection(operation,workerId,parts[1],Integer.parseInt(parts[2]));
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("STALE_QUOTE_SELECTION",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        if(payload.actionId()!=null&&payload.actionId().startsWith("MESSAGE_RETRY|")){
            try{
                String[] parts=payload.actionId().split("\\|",-1);
                if(parts.length!=2||!parts[1].equals(payload.sourceRequestId()))throw new IllegalArgumentException("请使用原消息的重试按钮");
                String original=turns.planningRetryPayload(operation,workerId,parts[1]);
                if(messages.resumeDelivery(operation,workerId,parts[1]))return;
                messages.execute(new StorefrontTurnStore.Operation(operation.journeyId(),operation.requestId(),"MESSAGE_RETRY",original,operation.scopedUserId()),workerId);
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("STALE_MESSAGE_RETRY",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        if(quotedOutfits!=null&&(payload.actionId().startsWith("GARMENT_MORE|")||payload.actionId().startsWith("GARMENT_REVIEW|")||payload.actionId().startsWith("GARMENT_RETRY|"))){
            try{
                String[] parts=payload.actionId().split("\\|",-1);
                if(parts.length!=3||!parts[1].equals(payload.sourceRequestId()))throw new IllegalArgumentException("请使用原选款消息的按钮");
                var reply=quotedOutfits.resumeCompanions(parts[1],Integer.parseInt(parts[2]),parts[0].equals("GARMENT_REVIEW"));
                var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
                var view=new LocalChatController.MessageView(reply.kind(),reply.text(),attached,reply.actions());
                var response=new StorefrontAgentController.WorkflowView(true,reply.text(),view,reply.actions());
                turns.completeOperation(operation,workerId,200,response,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,reply.actions(),""),StorefrontTurnStore.WorkflowTransition.none());
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("STALE_GARMENT_TASK",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        if(actionContexts!=null)try {actionContexts.activate(operation,payload);}
        catch(IllegalArgumentException changed) {
            finish(operation,409,new StorefrontAgentController.ErrorView(StorefrontActionContextService.errorCode(changed),changed.getMessage()),changed.getMessage());
            return;
        }
        StorefrontTurnStore.PendingWorkflow pending = turns.pendingTryOnPhoto(operation.journeyId());
        String actionId = payload.actionId() == null ? "" : payload.actionId().strip();
        if(actionId.startsWith("PHOTO_MATCH_CONTINUE|")&&visualGuide!=null){
            try {
                var result=visualGuide.continuePhotoMatch(operation,actionId);
                var reply=result.reply();var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
            reply=StorefrontMessageProcessor.withGarmentTaskActions(reply,attached,quotedOutfits);
                var view=new StorefrontAgentController.WorkflowView(true,reply.text(),new com.example.ykdsummer.localchat.LocalChatController.MessageView(reply.kind(),reply.text(),attached,reply.actions()),reply.actions());
                turns.completeOperation(operation,workerId,200,view,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,reply.actions(),reply.kind()),result.transition());
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("STALE_PHOTO_MATCH",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        if(actionId.startsWith("PHOTO_OBSERVATION_RETRY|")&&visualGuide!=null){
            var result=visualGuide.retryObservedPhoto(operation,actionId.substring("PHOTO_OBSERVATION_RETRY|".length()));
            var reply=result.reply();var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
            reply=StorefrontMessageProcessor.withGarmentTaskActions(reply,attached,quotedOutfits);
            var view=new StorefrontAgentController.WorkflowView(true,reply.text(),new com.example.ykdsummer.localchat.LocalChatController.MessageView(reply.kind(),reply.text(),attached,reply.actions()),reply.actions());
            turns.completeOperation(operation,workerId,200,view,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,reply.actions(),reply.kind()),result.transition());
            return;
        }
        if ("TRY_ON_PHOTO".equals(actionId) && personPhotos != null
                && personPhotos.ready(operation.journeyId(), operation.scopedUserId())) actionId = "TRY_ON";
        if (StorefrontSingleTryOnService.ACTION.equals(actionId) && singleTryOn != null) {
            try {
                var outcome=singleTryOn.start(operation.journeyId(),operation.scopedUserId());
                var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),outcome.reply().attachments());
                var reply=new LocalChatController.MessageView(outcome.reply().kind(),outcome.reply().text(),attached,outcome.actions());
                turns.completeOperation(operation,workerId,200,new StorefrontAgentController.WorkflowView(true,reply.text(),reply,outcome.actions()),
                    new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,outcome.actions(),"TEXT"),outcome.transition());
            } catch (IllegalArgumentException invalid) { finish(operation,409,new StorefrontAgentController.ErrorView("SINGLE_TRY_ON_NOT_READY",invalid.getMessage()),invalid.getMessage()); }
            return;
        }
        if((actionId.startsWith("VISUAL_EDIT|")||actionId.startsWith("VISUAL_APPROVE|")||actionId.startsWith("VISUAL_REVIEW|")||actionId.startsWith("VISUAL_RETRY|")) && visualGuide!=null) {
            try {
                var guided=visualGuide.button(operation,actionId);
                var reply=guided.reply();
                var attachments=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
                reply=StorefrontMessageProcessor.withGarmentTaskActions(reply,attachments,quotedOutfits);
                var view=new StorefrontAgentController.WorkflowView(true,reply.text(),new LocalChatController.MessageView(reply.kind(),reply.text(),attachments,reply.actions()),reply.actions());
                turns.completeOperation(operation,workerId,200,view,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attachments,reply.actions(),""),guided.transition());
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("STALE_GUIDE_ACTION",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        boolean externalOutfitActive = selectedOutfits != null && selectedOutfits.current(operation.scopedUserId())
                .filter(r -> java.util.Set.of("EXTERNAL_SCENARIO","QUOTED_COMPANION").contains(r.mode())).isPresent();
        if(visualGuide!=null&&!externalOutfitActive&&("FIND_COMPANION".equals(actionId)||"MORE_OPTIONS".equals(actionId))) {
            var guided=visualGuide.continuationButton(operation,actionId);
            if(guided.isPresent()) {
                var reply=guided.get().reply();
                var attached=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
                reply=StorefrontMessageProcessor.withGarmentTaskActions(reply,attached,quotedOutfits);
                var view=new StorefrontAgentController.WorkflowView(true,reply.text(),new LocalChatController.MessageView(reply.kind(),reply.text(),attached,reply.actions()),reply.actions());
                turns.completeOperation(operation,workerId,200,view,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attached,reply.actions(),""),guided.get().transition());
                return;
            }
        }
        if(actionId.startsWith("RESTORE_OUTFIT|")&&outfitHistory!=null) {
            try {
                var reply=outfitHistory.restore(operation.journeyId(),operation.scopedUserId(),actionId.substring("RESTORE_OUTFIT|".length()));
                var attachments=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),reply.attachments());
                boolean photo=personPhotos!=null&&personPhotos.ready(operation.journeyId(),operation.scopedUserId());
                var actions=StorefrontGuideUiPolicy.afterBoard(photo);
                var response=new StorefrontAgentController.WorkflowView(true,reply.text(),new LocalChatController.MessageView(reply.kind(),reply.text(),attachments),actions);
                String identity=StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(),"TRY_ON_SELECTED_OUTFIT",selectedOutfits,temporaryReferences,imageAssets);
                turns.completeOperation(operation,workerId,200,response,new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attachments,actions,""),
                    StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto("TRY_ON_SELECTED_OUTFIT",identity));
            }catch(IllegalArgumentException invalid){finish(operation,409,new StorefrontAgentController.ErrorView("OUTFIT_NOT_AVAILABLE",invalid.getMessage()),invalid.getMessage());}
            return;
        }
        if ("TRY_ON".equals(actionId) && personPhotos != null
                && !personPhotos.activate(operation.journeyId(), operation.scopedUserId())) {
            String message = "还没有可用于本次试穿的清晰全身照。可以拍一张新照片；刚才的搭配会保留。";
            var actions = List.of(new LocalChatCandidateActionService.QuickAction("TRY_ON_PHOTO", "拍张全身照试穿"));
            turns.completeOperation(operation, workerId, 409,
                    new StorefrontAgentController.WorkflowView(false, message,
                            new LocalChatController.MessageView("TEXT", message, List.of()), actions),
                    new StorefrontAgentController.TimelineMessage("assistant", message, List.of(), actions, "TEXT"));
            return;
        }
        boolean temporaryOutfitSelected = temporaryReferences != null && imageAssets != null
                && temporaryReferences.selectedOutfitIdentity(operation.scopedUserId(), imageAssets).isPresent();
        String temporaryOutfitFingerprint = temporaryOutfitSelected
                ? temporaryReferences.selectedOutfitIdentity(operation.scopedUserId(), imageAssets)
                    .map(StorefrontTurnStore::fingerprint).orElse("")
                : "";
        if ("TRY_ON".equals(actionId) && temporaryOutfitSelected) {
            if (temporaryOutfitFingerprint.isBlank()
                    || !temporaryReferences.boardReadyForCurrentSelection(operation.scopedUserId(), imageAssets)) {
                String message = "先生成并查看当前这套搭配图，再开始试穿。";
                var actions = List.of(new LocalChatCandidateActionService.QuickAction("MAKE_BOARD", "看搭配效果"),
                        new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", "返回这套候选"));
                var reply = new LocalChatController.MessageView("TEXT", message, List.of());
                var view = new StorefrontAgentController.WorkflowView(false, message, reply, actions);
                turns.completeOperation(operation, workerId, 409, view,
                        new StorefrontAgentController.TimelineMessage("assistant", message, List.of(), actions, ""));
                return;
            }
            if (personTemplates == null || personTemplates.active(operation.scopedUserId()).isEmpty()) {
                String message = "搭配图已完成。请上传一张清晰的全身照，收到后自动试穿这套。";
                var actions = List.of(new LocalChatCandidateActionService.QuickAction("CANCEL_TRY_ON", "暂不试穿"),
                        new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", "返回这套候选"));
                var reply = new LocalChatController.MessageView("TEXT", message, List.of());
                var view = new StorefrontAgentController.WorkflowView(true, message, reply, actions);
                turns.completeOperation(operation, workerId, 200, view,
                        new StorefrontAgentController.TimelineMessage("assistant", message, List.of(), actions, ""),
                        StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(
                                "TRY_ON_TEMPORARY_OUTFIT", temporaryOutfitFingerprint));
                return;
            }
        }
        if ("REPLACE_TRY_ON_PHOTO".equals(actionId)) {
            var recovery = tryOnRecovery == null ? java.util.Optional.<StorefrontTryOnRecoveryService.Recovery>empty()
                    : tryOnRecovery.current(operation.scopedUserId());
            String message = recovery.isPresent()
                    ? "刚才的搭配已保留。请上传一张清晰的全身照，收到后重新试穿这套。"
                    : "刚才的搭配或试穿状态已经变化，请重新选择当前搭配后再试穿。";
            var actions = recovery.isPresent()
                    ? List.of(new LocalChatCandidateActionService.QuickAction("CANCEL_TRY_ON", "暂不试穿"))
                    : List.<LocalChatCandidateActionService.QuickAction>of();
            var reply = new LocalChatController.MessageView("TEXT", message, List.of());
            turns.completeOperation(operation, workerId, recovery.isPresent() ? 200 : 409,
                    new StorefrontAgentController.WorkflowView(recovery.isPresent(), message, reply, actions),
                    new StorefrontAgentController.TimelineMessage("assistant", message, List.of(), actions, "TEXT"),
                    recovery.map(r -> StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(r.actionCode(), r.outfitFingerprint()))
                            .orElse(StorefrontTurnStore.WorkflowTransition.none()));
            return;
        }
        if ("TRY_ON_PHOTO".equals(actionId)) {
            String message = pending == null
                    ? "先生成并选择一套搭配，再上传全身照即可试穿。"
                    : StorefrontSingleTryOnService.ACTION.equals(pending.actionCode()) ? "请上传一张清晰的全身照，收到后只试穿这件。" : "请上传一张清晰的全身照，收到后自动试穿刚才这套。";
            var actions = pending == null ? List.<LocalChatCandidateActionService.QuickAction>of()
                    : List.of(new LocalChatCandidateActionService.QuickAction("CANCEL_TRY_ON", "暂不试穿"));
            var reply = new LocalChatController.MessageView("TEXT", message, List.of());
            var view = new StorefrontAgentController.WorkflowView(pending != null, message, reply, actions);
            turns.completeOperation(operation, workerId, pending != null ? 200 : 409, view,
                    new StorefrontAgentController.TimelineMessage("assistant", message, List.of(), actions, ""));
            return;
        }
        if ("CANCEL_TRY_ON".equals(payload.actionId())) {
            // Reopen the exact selected batch without cancelling an already submitted image task,
            // clearing the outfit, changing the retained anchor, or asking the LLM to search again.
            var restored = workflows.continueBrowsing(operation.scopedUserId());
            String message = "好的，先不试穿。刚才的搭配和照片都保留，你可以继续挑，也可以随时试穿这套。";
            var original = restored!=null && restored.accepted() && restored.reply()!=null ? LocalChatController.view(restored.reply()) : null;
            var attachments = original == null ? List.<LocalChatController.AttachmentView>of()
                : messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),original.attachments());
            var reply = new LocalChatController.MessageView(original==null?"TEXT":original.kind(), message, attachments);
            boolean boardReady=temporaryOutfitSelected || selectedOutfits!=null && selectedOutfits.boardReadyForCurrentSelection(operation.scopedUserId());
            boolean hasPhoto=personPhotos!=null && personPhotos.ready(operation.journeyId(),operation.scopedUserId());
            var actions = new java.util.ArrayList<LocalChatCandidateActionService.QuickAction>();
            if(boardReady)actions.add(new LocalChatCandidateActionService.QuickAction(hasPhoto?"TRY_ON":"TRY_ON_PHOTO",
                hasPhoto?"试穿刚才这套":"拍照试穿刚才这套"));
            actions.add(new LocalChatCandidateActionService.QuickAction("MORE_OPTIONS","推荐新一批"));
            var view = new StorefrontAgentController.WorkflowView(true, message, reply, actions);
            turns.completeOperation(operation, workerId, 200, view,
                    new StorefrontAgentController.TimelineMessage("assistant", message, attachments, actions, reply.kind()),
                    pending == null ? StorefrontTurnStore.WorkflowTransition.none()
                            : StorefrontTurnStore.WorkflowTransition.clear());
            return;
        }
        boolean temporaryBrowsing = temporaryReferences != null && imageAssets != null
                && (!temporaryReferences.pendingExternalCandidates(operation.scopedUserId(), imageAssets).isEmpty()
                    || temporaryReferences.selectedExternalCandidate(operation.scopedUserId()).isPresent());
        if ("DISLIKE".equals(actionId) && candidateFeedback != null) {
            var rejected = candidateFeedback.selectedFeedbackAction(operation.journeyId(),operation.scopedUserId());
            if(rejected.isPresent()) {
                executeFeedback(operation,new StorefrontCandidateFeedbackService.Request("DISLIKE",rejected.get(),List.of("NOT_MATCHING"),null));
                return;
            }
        }
        if (browsing != null && browsing.handles(payload.actionId()) && !temporaryBrowsing && !externalOutfitActive) {
            if (selectedOutfits != null) selectedOutfits.clear(operation.scopedUserId());
            var result = browsing.browse(operation.journeyId(), operation.scopedUserId(), payload.actionId());
            var reply = result.reply() == null ? null : LocalChatController.view(result.reply());
            var attachments = reply == null ? List.<LocalChatController.AttachmentView>of()
                    : messages.persistReplyAttachments(operation.journeyId(), operation.requestId(), reply.attachments());
            var replay = new StorefrontAgentController.WorkflowView(true, result.message(),
                    reply == null ? null : new LocalChatController.MessageView(reply.kind(), reply.text(), attachments));
            turns.completeOperation(operation, workerId, 200, replay,
                    new StorefrontAgentController.TimelineMessage("assistant",
                            reply == null ? result.message() : reply.text(), attachments, List.of(),
                            reply == null ? "" : reply.kind()),
                    StorefrontTurnStore.WorkflowTransition.clear());
            return;
        }
        LocalChatWorkflowActionService.Result result;
        StorefrontTurnStore.WorkflowTransition transition = StorefrontTurnStore.WorkflowTransition.none();
        if (ownClothes != null && ownClothes.handles(actionId)) {
            result = ownClothes.execute(operation.scopedUserId(), actionId, operation.requestId());
            if (result.accepted()) transition = StorefrontTurnStore.WorkflowTransition.clear();
        } else if ("TRY_ON".equals(actionId) && temporaryOutfitSelected) {
            try (CurrentAgentWorkflowIntent.Scope intent = CurrentAgentWorkflowIntent.open(
                    CurrentAgentWorkflowIntent.TRY_ON_TEMPORARY_OUTFIT, operation.requestId())) {
                result = workflows.execute(operation.scopedUserId(), actionId, operation.requestId());
                if (intent.tryOnSubmitted()) transition = StorefrontTurnStore.WorkflowTransition.clear();
            }
        } else {
            String sessionContext = "MORE_OPTIONS".equals(actionId)
                    ? turns.sessionFeedbackContext(operation.journeyId()) : "";
            result = sessionContext.isBlank()
                    ? workflows.execute(operation.scopedUserId(), actionId, operation.requestId())
                    : workflows.execute(operation.scopedUserId(), actionId, operation.requestId(), sessionContext);
        }
        LocalChatController.MessageView rawReply = result.reply() == null ? null
                : LocalChatController.view(result.reply());
        boolean externalOutfitPage = rawReply != null && rawReply.attachments().stream()
                .anyMatch(a -> a.selectionAction() != null && "EXTERNAL_OUTFIT".equals(a.selectionAction().type()));
        if (result.accepted() && selectedOutfits != null && !externalOutfitPage
                && List.of("BACK_TO_CANDIDATES", "MORE_OPTIONS", "PREVIOUS_BATCH", "NEXT_BATCH")
                    .contains(actionId)) selectedOutfits.clear(operation.scopedUserId());
        if(result.accepted()&&plans!=null&&"CANCEL_TRY_ON".equals(actionId))plans.cancel(operation.journeyId(),operation.scopedUserId(),operation.requestId());
        String replyText = rawReply == null ? result.message() : rawReply.text();
        List<LocalChatCandidateActionService.QuickAction> nextActions = List.of();
        if (result.accepted() && ownClothes != null && ownClothes.handles(actionId)) {
            nextActions = ownClothes.clarificationActions(operation.scopedUserId(), actionId);
        }
        boolean replyHasImage = rawReply != null && rawReply.attachments().stream()
                .anyMatch(item -> item.mediaType() != null && item.mediaType().startsWith("image/"));
        boolean temporaryBoardReady = temporaryOutfitSelected
                && temporaryReferences.boardReadyForCurrentSelection(operation.scopedUserId(), imageAssets);
        boolean selectedBoardReady = selectedOutfits != null
                && selectedOutfits.boardReadyForCurrentSelection(operation.scopedUserId());
        if (result.accepted() && "MAKE_BOARD".equals(actionId) && replyHasImage
                && (temporaryBoardReady || selectedBoardReady)) {
            String tryOnAction = temporaryBoardReady ? "TRY_ON_TEMPORARY_OUTFIT" : "TRY_ON_SELECTED_OUTFIT";
            String outfitFingerprint = StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(), tryOnAction,
                    selectedOutfits, temporaryReferences, imageAssets);
            if (outfitFingerprint.isBlank()) {
                finish(operation, 409, new StorefrontAgentController.ErrorView("OUTFIT_CHANGED",
                        "这张搭配图已经生成，但当前选款状态已变化。请重新选择一套后再试穿。"),
                        "这张搭配图已经生成，但当前选款状态已变化。请重新选择一套后再试穿。");
                return;
            }
            boolean hasPhoto = personPhotos != null ? personPhotos.ready(operation.journeyId(), operation.scopedUserId())
                    : personTemplates != null && personTemplates.active(operation.scopedUserId()).isPresent();
            nextActions = StorefrontGuideUiPolicy.afterBoard(hasPhoto);
            if(temporaryBoardReady)nextActions=StorefrontGuideUiPolicy.afterBoard(hasPhoto,
                temporaryReferences.selectedExternalCandidate(operation.scopedUserId()).map(c->c.categoryCode()).orElse(""),false);
            if(singleTryOn!=null&&selectedBoardReady&&!temporaryBoardReady)try{
                var candidate=singleTryOn.selected(operation.scopedUserId());
                if(selectedOutfits.selected(operation.scopedUserId()).filter(o->o.garments().stream().anyMatch(g->g.candidateCode().equals(candidate.candidateCode())
                        &&g.assetId().equals(candidate.imageAssetId())&&g.assetVersion()==candidate.imageAssetVersion())).isPresent())
                    nextActions=StorefrontGuideUiPolicy.afterBoard(hasPhoto,candidate.categoryCode());
            }catch(IllegalArgumentException unavailable){/* No button for an unavailable single selection. */}
            replyText = StorefrontGuideUiPolicy.readyBoardMessage(hasPhoto);
            transition = StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(tryOnAction, outfitFingerprint);
        } else if (result.accepted() && "DISLIKE".equals(actionId)) {
            nextActions = List.of(new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", "返回候选"),
                    new LocalChatCandidateActionService.QuickAction("PREVIOUS_BATCH", "上一批"),
                    new LocalChatCandidateActionService.QuickAction("MORE_OPTIONS", "换一批"));
        } else if (result.accepted()
                && List.of("BACK_TO_CANDIDATES", "PREVIOUS_BATCH", "NEXT_BATCH", "MORE_OPTIONS").contains(actionId)
                && rawReply != null && rawReply.attachments().stream()
                    .anyMatch(item -> item.selectionRank() > 0)) {
            List<LocalChatCandidateActionService.QuickAction> pageActions = new java.util.ArrayList<>();
            if (candidates.hasPreviousTemporaryBatch(operation.scopedUserId())) {
                pageActions.add(new LocalChatCandidateActionService.QuickAction("PREVIOUS_BATCH", "上一批"));
            }
            pageActions.add(new LocalChatCandidateActionService.QuickAction("MORE_OPTIONS",
                    "MORE_OPTIONS".equals(actionId) ? "再换一批" : "换一批"));
            nextActions = List.copyOf(pageActions);
        }
        if (result.accepted() && List.of("BACK_TO_CANDIDATES", "PREVIOUS_BATCH", "NEXT_BATCH", "MORE_OPTIONS", "DISLIKE")
                .contains(actionId)) transition = StorefrontTurnStore.WorkflowTransition.clear();
        LocalChatController.MessageView replyView = rawReply == null ? null
                : new LocalChatController.MessageView(rawReply.kind(), replyText, rawReply.attachments());
        nextActions = guideActionLabels(nextActions);
        var view = new StorefrontAgentController.WorkflowView(result.accepted(), result.message(), replyView,
                nextActions);
        List<LocalChatController.AttachmentView> attachments = view.reply() == null ? List.of()
                : messages.persistReplyAttachments(operation.journeyId(), operation.requestId(),
                        view.reply().attachments());
        var replay = new StorefrontAgentController.WorkflowView(view.accepted(), view.message(),
                view.reply() == null ? null : new LocalChatController.MessageView(view.reply().kind(),
                        view.reply().text(), attachments));
        replyText = view.reply() == null ? view.message() : view.reply().text();
        String kind = view.reply() == null ? "" : view.reply().kind();
        turns.completeOperation(operation, workerId, result.statusCode(),
                new StorefrontAgentController.WorkflowView(replay.accepted(), replay.message(), replay.reply(), nextActions),
                new StorefrontAgentController.TimelineMessage("assistant", replyText, attachments, nextActions, kind),
                transition);
    }

    private void executeFeedback(StorefrontTurnStore.Operation operation) {
        try {
            var request=json.readValue(operation.payloadJson(),StorefrontCandidateFeedbackService.Request.class);
            executeFeedback(operation,request);
        } catch (java.io.IOException invalid) {
            finish(operation,400,new StorefrontAgentController.ErrorView("INVALID_FEEDBACK","反馈信息无效，请重新选择"),"反馈信息无效，请重新选择");
        }
    }

    private void recordOutcome(StorefrontTurnStore.Operation operation,long started,com.example.ykdsummer.ai.orchestration.AgentExecutionBudget budget) {
            if ("AUTO_BOARD".equals(operation.kind())) {
                var state=turns.operation(operation.journeyId(),operation.requestId());
                if(state!=null&&"QUEUED".equals(state.state()))return;
            }
            if(plans!=null)try {
                var outcome=turns.operation(operation.journeyId(),operation.requestId());
                if(outcome!=null)plans.checkpoint(operation.journeyId(),operation.scopedUserId(),operation.requestId(),operation.kind(),outcome.state(),outcome.httpStatus()==null?0:outcome.httpStatus());
                plans.recordCost(operation.journeyId(),operation.scopedUserId(),operation.requestId(),budget.modelRequestsUsed(),budget.toolRoundsUsed());
            }catch(RuntimeException unavailable){log.error("Durable plan checkpoint unavailable, request={}",operation.requestId(),unavailable);}
            if(decisions!=null) try(var scope=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open(
                operation.scopedUserId(),operation.journeyId(),operation.requestId())) {
                var state=turns.operation(operation.journeyId(),operation.requestId());
                decisions.record("OPERATION_END",java.util.Map.of("operation",operation.kind(),"state",state==null?"UNAVAILABLE":state.state(),
                    "httpStatus",state==null||state.httpStatus()==null?0:state.httpStatus(),"businessOutcome",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome()),(System.nanoTime()-started)/1_000_000,0);
                decisions.record("EXECUTION_COST",java.util.Map.of("modelRequests",budget.modelRequestsUsed(),"toolRounds",budget.toolRoundsUsed(),
                    "corrections",budget.correctionsUsed(),"replans",budget.replansUsed(),
                    "modelBudget",budget.maxModelRequests(),"toolBudget",budget.maxToolRounds(),"deadlineRemainingMs",budget.remainingTimeMillis(),
                    "countScope","SYNC_PLANNING_AND_CHAT"),0,0);
            } catch(RuntimeException auditFailure) {log.warn("Operation evidence unavailable, causeType={}",auditFailure.getClass().getSimpleName());}
    }

    private com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore decisions;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.example.ykdsummer.fashion.application.ColorPolicyStore colorPolicies;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setDecisions(com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore value){decisions=value;}

    private void executeFeedback(StorefrontTurnStore.Operation operation,StorefrontCandidateFeedbackService.Request request) {
        try {
            boolean rejectedSelected=request.action()!=null && selectedOutfits!=null && selectedOutfits.selected(operation.scopedUserId())
                .map(option->option.garments().stream().anyMatch(g->g.candidateCode().equals(request.action().candidateId()))).orElse(false);
            if(request.action()!=null && temporaryReferences!=null) {
                rejectedSelected |= temporaryReferences.selectedExternalCandidate(operation.scopedUserId())
                        .map(item->item.candidateCode().equals(request.action().candidateId())).orElse(false);
            }
            var result=candidateFeedback.execute(operation.journeyId(),operation.scopedUserId(),operation.requestId(),request);
            if(visualGuide!=null&&"DISLIKE".equals(request.mode()))visualGuide.afterFeedback(operation);
            var attachments=messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),result.attachments());
            var actions=result.active()?List.of(new LocalChatCandidateActionService.QuickAction("FEEDBACK_UNDO|"+result.feedbackId(),result.savedLongTerm()?"撤销本次换件":"撤销本次反馈"),
                new LocalChatCandidateActionService.QuickAction("FEEDBACK_SAVE|"+result.feedbackId(),"保存为长期偏好")):List.<LocalChatCandidateActionService.QuickAction>of();
            if(result.savedLongTerm() || !candidateFeedback.canSave(operation.journeyId(),operation.scopedUserId(),result.feedbackId()))
                actions=actions.stream().filter(a->!a.id().startsWith("FEEDBACK_SAVE|")).toList();
            if(result.savedLongTerm()) {
                var expanded=new java.util.ArrayList<>(actions);
                expanded.add(new LocalChatCandidateActionService.QuickAction("FEEDBACK_WITHDRAW|"+result.feedbackId(),"撤回这条偏好反馈"));
                actions=java.util.List.copyOf(expanded);
            }
            String feedbackText=result.message();
            if(!result.replacementFound()&&"DISLIKE".equals(request.mode())&&visualGuide!=null&&request.action()!=null
                    &&"CATALOG_CANDIDATE".equals(request.action().type())) {
                var alternatives=visualGuide.replacementAlternatives(operation,request.action().candidateId());
                if(alternatives!=null){
                    feedbackText+="\n\n"+alternatives.reply().text();
                    var expanded=new java.util.ArrayList<>(actions);expanded.addAll(alternatives.reply().actions());actions=java.util.List.copyOf(expanded);
                }
            }
            var reply=new LocalChatController.MessageView(attachments.isEmpty()?"TEXT":"MIXED",feedbackText,attachments);
            var view=new StorefrontAgentController.WorkflowView(true,feedbackText,reply,actions);
            if(rejectedSelected && "DISLIKE".equals(request.mode()) && selectedOutfits!=null)selectedOutfits.clear(operation.scopedUserId());
            turns.completeOperation(operation,workerId,200,view,new StorefrontAgentController.TimelineMessage("assistant",feedbackText,attachments,actions,""),
                rejectedSelected&&"DISLIKE".equals(request.mode())?StorefrontTurnStore.WorkflowTransition.clear():StorefrontTurnStore.WorkflowTransition.none());
        } catch (IllegalArgumentException invalid) {
            finish(operation,409,new StorefrontAgentController.ErrorView("FEEDBACK_NOT_AVAILABLE",invalid.getMessage()),invalid.getMessage());
        }
    }

    private void executeSelection(StorefrontTurnStore.Operation operation) {
        StorefrontAgentController.SelectPayload payload;
        try {
            payload = json.readValue(operation.payloadJson(), StorefrontAgentController.SelectPayload.class);
        } catch (JsonProcessingException invalid) {
            finish(operation, 400, new StorefrontAgentController.ErrorView("INVALID_SELECTION",
                    "候选信息不完整，请重新选择"), "候选信息不完整，请重新选择");
            return;
        }
        SelectionAction action = payload.action();
        boolean wholeOutfit = action != null && List.of("PERSONAL_OUTFIT", "EXTERNAL_OUTFIT").contains(action.type());
        if (candidateFeedback != null && action != null && candidateFeedback.rejected(operation.scopedUserId(),action.candidateId())) {
            String text="这件之前已被你标记为不喜欢。请从当前候选里选其他款；如果想重新考虑，可先撤回这条反馈。";
            finish(operation,409,new StorefrontAgentController.ErrorView("REJECTED_CANDIDATE",text),text);return;
        }
        if (browsing != null && externalSelections != null && action != null
                && ("CATALOG_CANDIDATE".equals(action.type())
                    || "EXTERNAL_COMPANION".equals(action.type()))
                && externalSelections.currentRecommendation(operation.scopedUserId())
                    .filter(value -> value.recommendationId().equals(action.recommendationId())).isEmpty()) {
            browsing.reactivate(operation.journeyId(), operation.scopedUserId(), action.recommendationId());
        }
        var result = candidates.select(operation.scopedUserId(), action);
        if(result.accepted()&&plans!=null&&action!=null)plans.selected(operation.journeyId(),operation.scopedUserId(),operation.requestId(),action.candidateId());
        if(result.accepted()&&learning!=null&&candidateFeedback!=null&&action!=null
                && List.of("CATALOG_CANDIDATE","EXTERNAL_COMPANION","TEMPORARY_EXTERNAL_CANDIDATE").contains(action.type())) {
            try { learning.record(operation.journeyId(),operation.scopedUserId(),operation.requestId(),"SELECT",
                    candidateFeedback.validatedCandidate(operation.journeyId(),operation.scopedUserId(),action)); }
            catch(RuntimeException unavailable){log.warn("Selection learning unavailable, causeType={}",unavailable.getClass().getSimpleName());}
        }
        int status = result.accepted() ? 200 : 409;
        if (result.accepted() && action != null && temporaryReferences != null
                && List.of("CATALOG_CANDIDATE", "EXTERNAL_COMPANION").contains(action.type())) {
            temporaryReferences.clearMatchingSelection(operation.scopedUserId());
        }
        String text = result.text();
        List<LocalChatCandidateActionService.QuickAction> nextActions = result.nextActions();
        StorefrontTurnStore.WorkflowTransition transition = StorefrontTurnStore.WorkflowTransition.none();
        if (result.accepted() && action != null && !wholeOutfit
                && selectedOutfits != null) selectedOutfits.clear(operation.scopedUserId());
        if (result.accepted() && wholeOutfit
                && selectedOutfits != null && selectedOutfits.selected(operation.scopedUserId()).isPresent()) {
            // Selection authorizes the exact board only; try-on still needs separate confirmation.
            nextActions = List.of(new LocalChatCandidateActionService.QuickAction("MAKE_BOARD", "看搭配效果"),
                    new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", "重新选一套"),
                    new LocalChatCandidateActionService.QuickAction("MORE_OPTIONS", "换一批"),
                    new LocalChatCandidateActionService.QuickAction("DISLIKE", "这套不适合我"));
        }
        if (result.accepted() && transition.kind() == StorefrontTurnStore.WorkflowTransitionKind.NONE) {
            transition = StorefrontTurnStore.WorkflowTransition.clear();
        }
        nextActions = guideActionLabels(nextActions);
        String boardIdentity = result.accepted() && selectionAdvance != null
                ? java.util.Objects.requireNonNullElse(selectionAdvance.automaticBoardIdentity(operation.scopedUserId(), nextActions),"") : "";
        if (result.accepted() && guideComposer != null && boardIdentity.isBlank()) {
            try {
                String context = (guideFacts == null ? "" : guideFacts.contextFor(operation.scopedUserId()))
                        + (conversationFacts == null ? "" : conversationFacts.contextFor(operation.scopedUserId()));
                String wording = guideComposer.explainSelection(operation.scopedUserId(), context, text,
                        nextActions.stream().map(LocalChatCandidateActionService.QuickAction::id).toList());
                var proof = new com.example.ykdsummer.fashion.application.FashionResponseEvidenceGuard().evaluate(
                        operation.scopedUserId(), "", wording, List.of(),
                        List.of(com.example.ykdsummer.ai.model.ToolExecutionEvidence.stateChanged("select_candidate", "SUCCEEDED", 1)));
                if (!proof.requiresRepair() && wording.equals(proof.text())) text = wording;
            } catch (RuntimeException unavailable) {
                log.info("Selection explanation unavailable; preserving verified selection receipt");
            }
        }
        LocalChatController.MessageView generated = null;
        if (!boardIdentity.isBlank()) {
            text = (wholeOutfit ? "已选中这套。" : "已选中这件。") + "搭配图正在准备，完成后会自动发到这里；你也可以继续换款。";
            nextActions = List.of(new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES", wholeOutfit ? "重新选一套" : "重新选一件"),
                    new LocalChatCandidateActionService.QuickAction("MORE_OPTIONS", "换一批"));
        } else if (result.accepted() && selectionAdvance != null) {
            var advanced = selectionAdvance.advance(operation.journeyId(), operation.scopedUserId(), operation.requestId(), text, nextActions);
            if (advanced != null) {
                var attachments = messages.persistReplyAttachments(operation.journeyId(), operation.requestId(),
                        advanced.reply().attachments());
                text = advanced.reply().text();
                nextActions = guideActionLabels(advanced.actions());
                transition = advanced.transition();
                generated = new LocalChatController.MessageView(advanced.reply().kind(), text, attachments, nextActions);
            }
        }
        var view = new StorefrontAgentController.SelectView(result.accepted(), text, nextActions, generated,
                boardIdentity.isBlank()?"":StorefrontTurnStore.boardRequestId(operation.requestId()));
        var timeline = new StorefrontAgentController.TimelineMessage("assistant", view.message(),
                        generated == null ? List.of() : generated.attachments(),
                        view.nextActions(), "");
        if (boardIdentity.isBlank()) turns.completeOperation(operation,workerId,status,view,timeline,transition);
        else turns.completeOperation(operation,workerId,status,view,timeline,transition,boardIdentity);
    }

    private void executeBackgroundBoard(StorefrontTurnStore.Operation operation) {
        StorefrontTurnStore.BoardPayload payload;
        try { payload = json.readValue(operation.payloadJson(), StorefrontTurnStore.BoardPayload.class); }
        catch (JsonProcessingException invalid) { turns.discardBoard(operation,workerId); return; }
        if (selectionAdvance == null || photoRecognition != null && photoRecognition.pending(operation.journeyId(),operation.scopedUserId())
                || !payload.identity().equals(selectionAdvance.currentBoardIdentity(operation.scopedUserId()))) {
            turns.discardBoard(operation,workerId); return;
        }
        if (!turns.boardPublicationAllowed(operation)) { turns.deferOrDiscardBoard(operation,workerId); return; }
        if (System.currentTimeMillis() < payload.deadlineMillis() && selectionAdvance.waitingForCutout(operation.scopedUserId())) {
            turns.deferBoard(operation,workerId); return;
        }
        if (System.currentTimeMillis() >= payload.deadlineMillis()) {
            finishBoardUnavailable(operation,"搭配图准备超时，已保留你的选择。可以稍后重试。"); return;
        }
        if (!selectionAdvance.cutoutAvailable(operation.scopedUserId())) {
            finishBoardUnavailable(operation,"白底单品图暂未准备完成，已保留你的选择。可以重试搭配图，或继续换款。"); return;
        }
        if(plans!=null)plans.begin(operation.journeyId(),operation.scopedUserId(),operation.requestId());
        var advanced = selectionAdvance.advance(operation.journeyId(),operation.scopedUserId(),operation.requestId(),"",
                List.of(new LocalChatCandidateActionService.QuickAction("MAKE_BOARD","看搭配效果")));
        if (!payload.identity().equals(selectionAdvance.currentBoardIdentity(operation.scopedUserId()))) {
            turns.discardBoard(operation,workerId); return;
        }
        if (!turns.boardPublicationAllowed(operation)) { turns.deferOrDiscardBoard(operation,workerId); return; }
        if (advanced == null) { finishBoardUnavailable(operation,"搭配图暂未完成，已保留你的选择。可以稍后重试。"); return; }
        var attachments = messages.persistReplyAttachments(operation.journeyId(),operation.requestId(),advanced.reply().attachments());
        var actions = guideActionLabels(advanced.actions());
        var reply = new LocalChatController.MessageView(advanced.reply().kind(),advanced.reply().text(),attachments,actions);
        turns.completeOperation(operation,workerId,200,new StorefrontAgentController.SelectView(true,reply.text(),actions,reply),
                new StorefrontAgentController.TimelineMessage("assistant",reply.text(),attachments,actions,"搭配图"),advanced.transition());
    }

    private void finishBoardUnavailable(StorefrontTurnStore.Operation operation,String text) {
        var actions = List.of(new LocalChatCandidateActionService.QuickAction("MAKE_BOARD","重试搭配图"),
                new LocalChatCandidateActionService.QuickAction("BACK_TO_CANDIDATES","重新选一件"));
        turns.completeOperation(operation,workerId,200,new StorefrontAgentController.SelectView(false,text,actions),
                new StorefrontAgentController.TimelineMessage("assistant",text,List.of(),actions,"搭配图"));
    }

    private static List<LocalChatCandidateActionService.QuickAction> guideActionLabels(
            List<LocalChatCandidateActionService.QuickAction> actions) {
        return actions.stream().map(action -> new LocalChatCandidateActionService.QuickAction(
                action.id(), action.id().startsWith("OWN_MATCH|") || "TRY_ON_SINGLE".equals(action.id()) || "FIND_COMPANION".equals(action.id()) || "TRY_ON".equals(action.id())
                        || "TRY_ON_PHOTO".equals(action.id()) || "BACK_TO_CANDIDATES".equals(action.id())
                        || "MORE_OPTIONS".equals(action.id()) || "PREVIOUS_BATCH".equals(action.id())
                        || "CANCEL_TRY_ON".equals(action.id()) || "DISLIKE".equals(action.id()) ? action.label()
                        : "REPLACE_TRY_ON_PHOTO".equals(action.id()) ? "换张照片再试"
                        : LocalChatWorkflowActionService.displayLabel(action.id()))).toList();
    }

    private void finish(StorefrontTurnStore.Operation operation, int status, Object response, String text) {
        turns.completeOperation(operation, workerId, status, response,
                new StorefrontAgentController.TimelineMessage("assistant", text, List.of(), List.of(),
                        status >= 500 ? "错误" : ""));
    }

    private static String append(String existing, String extra) {
        return existing == null || existing.isBlank() ? extra : existing.strip() + "\n\n" + extra;
    }

    @PreDestroy
    public void shutdown() { workers.shutdownNow(); }
}
