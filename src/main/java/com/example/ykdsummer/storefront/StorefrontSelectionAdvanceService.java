package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Advances only a verified selection; automatic boards run in a separate leased continuation. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontSelectionAdvanceService {
    private final LocalChatWorkflowActionService workflows;
    private final FashionSelectedOutfitStore outfits;
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final FashionPersonTemplateService templates;
    private volatile StorefrontPersonPhotoService personPhotos;
    private volatile StorefrontSingleTryOnService singleTryOn;
    private volatile com.example.ykdsummer.fashion.application.FashionSelectedOutfitService selectedBoards;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSelectedBoards(com.example.ykdsummer.fashion.application.FashionSelectedOutfitService value){selectedBoards=value;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setSingleTryOn(StorefrontSingleTryOnService service){singleTryOn=service;}

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonPhotos(StorefrontPersonPhotoService service) { personPhotos = service; }
    private volatile com.example.ykdsummer.fashion.application.FashionExternalSelectionStore externalSelections;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setExternalSelections(com.example.ykdsummer.fashion.application.FashionExternalSelectionStore selections) {
        externalSelections = selections;
    }

    public StorefrontSelectionAdvanceService(LocalChatWorkflowActionService workflows,
            FashionSelectedOutfitStore outfits, TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images, FashionPersonTemplateService templates) {
        this.workflows = workflows;
        this.outfits = outfits;
        this.references = references;
        this.images = images;
        this.templates = templates;
    }

    /** Entry is a validated semantic try-on request plus successful selection evidence. No text matching. */
    public Outcome advanceForTryOn(String journey,String user,String request,String selectionText){
        var prepared=advance(journey,user,request,selectionText,List.of());
        if(prepared==null)return null;
        boolean boardReady=outfits.boardReadyForCurrentSelection(user)||references.boardReadyForCurrentSelection(user,images);
        if(!boardReady)return prepared;
        boolean hasPhoto=personPhotos!=null&&journey!=null?personPhotos.ready(journey,user):templates.active(user).isPresent();
        if(hasPhoto&&personPhotos!=null&&journey!=null)hasPhoto=personPhotos.activate(journey,user);
        if(!hasPhoto){
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome("NEEDS_PERSON_PHOTO");
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TRY_ON_HANDOFF",java.util.Map.of("state","AWAITING_PERSON_PHOTO","reason","MISSING_CURRENT_JOURNEY_PERSON_PHOTO","selectionPreserved",true));
            return new Outcome(new LocalChatController.MessageView(prepared.reply().kind(),"这套已选好。请上传一张清晰的全身照，收到后会接着试穿这套。",prepared.reply().attachments()),prepared.actions(),prepared.transition());
        }
        try{
            var submitted=workflows.execute(user,"TRY_ON",request+":selected-tryon");
            var reply=submitted.reply()==null?new LocalChatController.MessageView("TEXT",submitted.message(),List.of()):LocalChatController.view(submitted.reply());
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TRY_ON_HANDOFF",java.util.Map.of("state",submitted.accepted()?"WORKFLOW_ACCEPTED":"WORKFLOW_REJECTED","photoSource","CURRENT_JOURNEY","selectionPreserved",true));
            return new Outcome(reply,submitted.accepted()?List.of():prepared.actions(),submitted.accepted()?StorefrontTurnStore.WorkflowTransition.clear():prepared.transition());
        }catch(RuntimeException failed){
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("TRY_ON_HANDOFF_FAILURE",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.failure(failed));
            return new Outcome(new LocalChatController.MessageView("TEXT","当前选择已保留，试穿暂未完成。可以查看任务进度，或使用按钮继续。",List.of()),prepared.actions(),prepared.transition());
        }
    }

    public Outcome advance(String userId, String requestId, String selectionText, List<QuickAction> allowed) {
        return advance(null, userId, requestId, selectionText, allowed);
    }

    /** Only a complete, verified pair can authorize automatic composition. */
    public String automaticBoardIdentity(String userId, List<QuickAction> allowed) {
        if (allowed.stream().anyMatch(a -> "FIND_COMPANION".equals(a.id()))) return "";
        boolean temporary = references.selectedOutfitIdentity(userId, images).isPresent();
        String identity = StorefrontOutfitIdentity.fingerprint(userId,
                temporary ? "TRY_ON_TEMPORARY_OUTFIT" : "TRY_ON_SELECTED_OUTFIT", outfits, references, images);
        // Also bind the confirmed attributes and sampling region, not just the original image version.
        return temporary ? references.selected(userId,images)
                .map(anchor -> StorefrontTurnStore.fingerprint(identity + "|" + anchor)).orElse("") : identity;
    }

    public String currentBoardIdentity(String userId) {
        return automaticBoardIdentity(userId, List.of());
    }

    private volatile com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService preparation;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPreparation(com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService value) {
        preparation = value;
    }

    /** Poll existing preparation; never hold the journey lease waiting for supplier pixels. */
    public boolean waitingForCutout(String userId) {
        if (preparation == null || references.selectedOutfitIdentity(userId, images).isEmpty()) return false;
        var anchor = references.selected(userId, images);
        if (anchor.isEmpty()) return false;
        var state = preparation.status(userId, anchor.get()).orElse(null);
        if (state == null) return false;
        return state.status() == com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService.Status.QUEUED
                || state.status() == com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService.Status.PROCESSING;
    }

    public boolean cutoutAvailable(String userId) {
        if (references.selectedOutfitIdentity(userId,images).isEmpty()) return true;
        if (preparation == null) return false;
        return references.selected(userId,images).flatMap(anchor -> preparation.status(userId,anchor))
                .filter(state -> state.status() == com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutPreparationService.Status.READY)
                .isPresent();
    }

    public Outcome advance(String journeyId, String userId, String requestId, String selectionText, List<QuickAction> allowed) {
        boolean temporaryPair = references.selectedOutfitIdentity(userId, images).isPresent();
        if (allowed.isEmpty() && references.selected(userId, images).isPresent() && !temporaryPair) return null;
        if (allowed.isEmpty() && !temporaryPair && outfits.selected(userId).isEmpty() && externalSelections != null) {
            var external = externalSelections.currentRecommendation(userId).filter(r -> r.selectedRank() != null);
            if (external.isPresent()) allowed = List.of(new QuickAction(
                    external.get().anchorCandidateCode().isBlank() ? "FIND_COMPANION" : "MAKE_BOARD", "继续"));
        }
        boolean pair = temporaryPair || outfits.selected(userId).isPresent();
        boolean companionAllowed = allowed.stream().anyMatch(a -> "FIND_COMPANION".equals(a.id()));
        boolean boardAllowed = !companionAllowed && (pair || allowed.stream().anyMatch(a -> "MAKE_BOARD".equals(a.id())));
        if (!boardAllowed && !companionAllowed) return null;
        if (companionAllowed) {
            return new Outcome(new LocalChatController.MessageView("TEXT", selectionText == null || selectionText.isBlank()
                    ? "已经选好这件，可以先试穿，也可以继续搭配另一件。" : selectionText, List.of()),
                    List.of(new QuickAction("TRY_ON_SINGLE", "只试穿这件"),new QuickAction("FIND_COMPANION", "继续搭配另一件"),
                        new QuickAction("BACK_TO_CANDIDATES", "重新选一件"),new QuickAction("MORE_OPTIONS", "换一批")),
                    StorefrontTurnStore.WorkflowTransition.clear());
        }
        String action = boardAllowed ? "MAKE_BOARD" : "FIND_COMPANION";
        var fallback = List.of(new QuickAction(action, LocalChatWorkflowActionService.displayLabel(action)),
                new QuickAction("BACK_TO_CANDIDATES", "重新选一件"), new QuickAction("MORE_OPTIONS", "换一批"));
        LocalChatWorkflowActionService.Result result;
        try {
            var locked=!temporaryPair?outfits.selected(userId).orElse(null):null;
            if(boardAllowed&&locked!=null&&selectedBoards!=null){
                String identity=FashionSelectedOutfitStore.identityKey(locked);
                var rendered=selectedBoards.composeTransientAll(List.of(locked));
                if(rendered.size()!=1||outfits.selected(userId).filter(now->FashionSelectedOutfitStore.identityKey(now).equals(identity)).isEmpty())
                    throw new IllegalStateException("当前搭配已变化，请重新选择");
                outfits.markBoardsComposed(userId,List.of(locked));
                com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("SELECTED_BOARD_READY",java.util.Map.of("rank",locked.rank(),"identity",identity,"composition","LOCAL_REAL_GARMENT_PIXELS"));
                result=new LocalChatWorkflowActionService.Result(true,"搭配图已完成",new com.example.ykdsummer.bot.service.ILinkReply.Image(rendered.getFirst().bytes(),"已选这套："+locked.summary(),"真实单品拼接图"),200);
            }else result = workflows.execute(userId, action, requestId + ":auto-" + action);
        } catch (RuntimeException unavailable) {
            return new Outcome(new LocalChatController.MessageView("TEXT", join(selectionText,
                    "当前选择已保留，但下一步暂时没完成。可以点击按钮重试，或重新选一件。"), List.of()),
                    fallback, StorefrontTurnStore.WorkflowTransition.clear());
        }
        if (result == null) return null;
        var reply = result.reply() == null ? new LocalChatController.MessageView("TEXT", result.message(), List.of())
                : LocalChatController.view(result.reply());
        String text = join(selectionText, reply.text());
        boolean temporaryReady = references.boardReadyForCurrentSelection(userId, images);
        boolean selectedReady = outfits.boardReadyForCurrentSelection(userId);
        boolean boardImage = reply.attachments().stream().anyMatch(a -> a.mediaType().startsWith("image/"))
                && reply.attachments().stream().noneMatch(a -> a.selectionRank() > 0);
        if (result.accepted() && boardAllowed && boardImage && (temporaryReady || selectedReady)) {
            String tryOn = temporaryReady ? "TRY_ON_TEMPORARY_OUTFIT" : "TRY_ON_SELECTED_OUTFIT";
            String identity = StorefrontOutfitIdentity.fingerprint(userId, tryOn, outfits, references, images);
            if (!identity.isBlank()) {
                boolean hasPhoto = personPhotos != null && journeyId != null
                        ? personPhotos.ready(journeyId, userId) : templates.active(userId).isPresent();
                return new Outcome(new LocalChatController.MessageView(reply.kind(),
                        StorefrontGuideUiPolicy.readyBoardMessage(hasPhoto), reply.attachments()),
                        boardActions(hasPhoto,userId),
                        StorefrontTurnStore.WorkflowTransition.awaitTryOnPhoto(tryOn, identity));
            }
        }
        boolean candidatesShown = result.accepted() && !boardAllowed && reply.attachments().stream()
                .anyMatch(a -> a.selectionRank() > 0 && a.selectionAction() != null);
        return new Outcome(new LocalChatController.MessageView(reply.kind(), text, reply.attachments()),
                candidatesShown ? List.of(new QuickAction("MORE_OPTIONS", "换一批")) : fallback,
                StorefrontTurnStore.WorkflowTransition.clear());
    }

    private List<QuickAction> boardActions(boolean hasPhoto,String userId) {
        if(references.boardReadyForCurrentSelection(userId,images))return StorefrontGuideUiPolicy.afterBoard(hasPhoto,
            references.selectedExternalCandidate(userId).map(c->c.categoryCode()).orElse(""),false);
        if(singleTryOn!=null)try{
            var candidate=singleTryOn.selected(userId);
            if(outfits.selected(userId).filter(o->o.garments().stream().anyMatch(g->g.candidateCode().equals(candidate.candidateCode())
                    &&g.assetId().equals(candidate.imageAssetId())&&g.assetVersion()==candidate.imageAssetVersion())).isPresent())
                return StorefrontGuideUiPolicy.afterBoard(hasPhoto,candidate.categoryCode());
        }
        catch(IllegalArgumentException unavailable){/* Only expose a single trial for a currently verified catalog selection. */}
        return StorefrontGuideUiPolicy.afterBoard(hasPhoto);
    }

    private static String join(String first, String second) {
        if (first == null || first.isBlank()) return second == null ? "" : second;
        return second == null || second.isBlank() ? first : first.strip() + "\n\n" + second.strip();
    }

    public record Outcome(LocalChatController.MessageView reply, List<QuickAction> actions,
                          StorefrontTurnStore.WorkflowTransition transition) { }
}
