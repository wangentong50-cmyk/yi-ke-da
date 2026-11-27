package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.persistence.FashionExternalSelectionRepository.Anchor;
import com.fasterxml.jackson.databind.*;
import com.github.benmanes.caffeine.cache.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Buttons carry an owned origin and a short-lived, single-request approval of its exact context. */
@Service
@ConditionalOnProperty(prefix="app.storefront",name="enabled",havingValue="true")
public class StorefrontActionContextService {
    private static final Set<String> GUARDED = Set.of("TRY_ON", "TRY_ON_PHOTO", "TRY_ON_SINGLE", "MAKE_BOARD",
        "DISLIKE", "LIKE", "FIND_COMPANION", "BACK_TO_CANDIDATES", "MORE_OPTIONS", "PREVIOUS_BATCH",
        "NEXT_BATCH", "CANCEL_TRY_ON", "REPLACE_TRY_ON_PHOTO");
    private static final Set<String> BROWSE = Set.of("MORE_OPTIONS", "PREVIOUS_BATCH", "NEXT_BATCH");
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final FashionSelectedOutfitStore outfits;
    private final FashionExternalSelectionStore external;
    private final TemporaryGarmentReferenceStore temporary;
    private final FashionSearchContextStore searches;
    private final LocalImageAssetStore images;
    private final StorefrontOutfitHistoryService history;
    private final Cache<String, Proof> proofs = Caffeine.newBuilder().maximumSize(10000)
        .expireAfterWrite(Duration.ofMinutes(5)).build();
    private final Cache<String, String> consumed = Caffeine.newBuilder().maximumSize(10000)
        .expireAfterWrite(Duration.ofMinutes(10)).build();

    public StorefrontActionContextService(JdbcTemplate jdbc, ObjectMapper json, FashionSelectedOutfitStore outfits,
            FashionExternalSelectionStore external, TemporaryGarmentReferenceStore temporary,
            FashionSearchContextStore searches, LocalImageAssetStore images, StorefrontOutfitHistoryService history) {
        this.jdbc=jdbc;this.json=json;this.outfits=outfits;this.external=external;this.temporary=temporary;
        this.searches=searches;this.images=images;this.history=history;
    }
    public static boolean guarded(String action) { return action!=null&&GUARDED.contains(action.strip()); }

    /** Kept separately from public timeline JSON: never sends internal snapshots to the browser. */
    public void capture(StorefrontTurnStore.Operation operation, String timelineJson) {
        JsonNode turn=read(timelineJson);
        boolean offered=false;
        for (JsonNode a:turn.path("actions")) if(guarded(a.path("id").asText())) offered=true;
        for (JsonNode a:turn.path("attachments")) if(a.path("selectionRank").asInt()>0) offered=true;
        if(!offered)return;
        Checkpoint state=current(operation.scopedUserId());
        String summary=state.option()==null?turn.path("text").asText(""):state.option().summary();
        if(summary.length()>180)summary=summary.substring(0,180)+"…";
        String image=turn.path("attachments").path(0).path("dataUrl").asText("");
        var saved=new Saved(state,fingerprint(state),summary,image,false);
        jdbc.update("""
            INSERT INTO storefront_action_contexts(journey_id,source_request_id,scoped_user_id,context_json)
            VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE source_request_id=source_request_id
            """,operation.journeyId(),operation.requestId(),operation.scopedUserId(),encode(saved));
    }

    public Preview prepare(String journey, String user, String source, String action) {
        if(!guarded(action))throw invalid("这个按钮已更新，请使用当前操作");
        Saved saved=owned(journey,user,source,action);
        String now=fingerprint(current(user));
        boolean old=!saved.fingerprint().equals(now);
        String token=UUID.randomUUID().toString();
        proofs.put(token,new Proof(journey,user,source,action,now,old,saved));
        return new Preview(old,old?"这是之前的搭配／选款，要继续操作它吗？":"",saved.summary(),saved.imageUrl(),token);
    }

    public void validate(String journey,String user,StorefrontAgentController.WorkflowPayload payload) {
        if(!guarded(payload.actionId()))return;
        if((payload.sourceRequestId()==null||payload.sourceRequestId().isBlank())
                &&(payload.contextToken()==null||payload.contextToken().isBlank()))throw new ClientRefreshRequired();
        Proof proof=proof(journey,user,payload);
        if(!fingerprint(current(user)).equals(proof.currentFingerprint()))
            throw invalid("选款刚刚发生了变化，请再点一次，确认要操作哪套");
    }

    /** Runs inside the per-journey operation queue, before any search, feedback, photo or paid image action. */
    public void activate(StorefrontTurnStore.Operation operation,StorefrontAgentController.WorkflowPayload payload) {
        if(!guarded(payload.actionId()))return;
        validate(operation.journeyId(),operation.scopedUserId(),payload);
        Proof proof=proof(operation.journeyId(),operation.scopedUserId(),payload);
        AtomicBoolean accepted=new AtomicBoolean();
        consumed.asMap().compute(payload.contextToken(),(key,owner)->{
            if(owner==null||owner.equals(operation.requestId())) {accepted.set(true);return operation.requestId();}
            return owner;
        });
        if(!accepted.get())throw invalid("这个操作已提交，请等待结果，或重新确认搭配");
        if(!proof.historical())return;
        Saved saved=proof.saved();
        if(saved.legacy()) {
            history.restore(operation.journeyId(),operation.scopedUserId(),payload.sourceRequestId());
            external.clear(operation.scopedUserId());
        } else {
            Checkpoint state=saved.state();
            checkAssets(state);
            checkExpiry(state);
            // These are owned snapshots, not IDs supplied by the browser. Keep the current person photo.
            temporary.restoreActionCheckpoint(operation.scopedUserId(),state.temporary());
            external.restoreActionContext(operation.scopedUserId(),state.anchor(),state.recommendation());
            searches.clear(operation.scopedUserId());
            if(state.search()!=null)searches.remember(operation.scopedUserId(),state.search());
            outfits.clear(operation.scopedUserId());
            if(state.option()!=null) {
                outfits.open(operation.scopedUserId(),UUID.randomUUID().toString(),"RESTORED_ACTION",List.of(state.option()));
                outfits.select(operation.scopedUserId(),state.option().rank());
                if(state.boardReady())outfits.markBoardsComposed(operation.scopedUserId(),List.of(state.option()));
            }
        }
        // Restoring an outfit also restores the waiting-photo binding cleared by returning to candidates.
        String code=temporary.selectedOutfitIdentity(operation.scopedUserId(),images).isPresent()
            ?"TRY_ON_TEMPORARY_OUTFIT":"TRY_ON_SELECTED_OUTFIT";
        String identity=StorefrontOutfitIdentity.fingerprint(operation.scopedUserId(),code,outfits,temporary,images);
        jdbc.update("DELETE FROM storefront_pending_workflows WHERE journey_id=?",operation.journeyId());
        if(!identity.isBlank())jdbc.update("""
            INSERT INTO storefront_pending_workflows(journey_id,action_code,source_request_id,outfit_fingerprint,expires_at)
            VALUES(?,?,?,?,TIMESTAMPADD(MINUTE,20,CURRENT_TIMESTAMP(6)))
            """,operation.journeyId(),code,payload.sourceRequestId(),identity);
    }

    private Proof proof(String journey,String user,StorefrontAgentController.WorkflowPayload p) {
        Proof value=p.contextToken()==null?null:proofs.getIfPresent(p.contextToken());
        if(value==null||!value.journey().equals(journey)||!value.user().equals(user)
                ||!value.source().equals(p.sourceRequestId())||!value.action().equals(p.actionId()))
            throw invalid("按钮信息已更新，请重新点选并确认搭配");
        if(value.historical()&&!p.confirmHistorical())throw invalid("请先确认这是你要操作的那套搭配");
        return value;
    }

    private Saved owned(String journey,String user,String source,String action) {
        if(source==null||source.isBlank())throw invalid("这个旧按钮缺少搭配信息，请刷新后重新点选");
        var turns=jdbc.query("""
            SELECT t.payload_json FROM storefront_web_timeline t JOIN storefront_journeys j ON j.id=t.journey_id
            WHERE t.journey_id=? AND j.scoped_user_id=? AND t.request_id=? AND t.role='assistant'
            """,(rs,n)->read(rs.getString(1)),journey,user,source);
        if(turns.isEmpty())throw invalid("找不到这次选款，请使用当前搭配");
        JsonNode turn=turns.getFirst();
        boolean offered=false;
        for(JsonNode a:turn.path("actions")) {
            String id=a.path("id").asText();
            if(id.equals(action)||Set.of("TRY_ON","TRY_ON_PHOTO").contains(action)
                    &&Set.of("TRY_ON","TRY_ON_PHOTO").contains(id))offered=true;
        }
        if(BROWSE.contains(action))for(JsonNode a:turn.path("attachments"))
            if(a.path("selectionRank").asInt()>0)offered=true;
        if(!offered)throw invalid("这条消息没有提供这个操作，请使用对应的按钮");
        var contexts=jdbc.query("SELECT context_json FROM storefront_action_contexts WHERE journey_id=? AND scoped_user_id=? AND source_request_id=?",
            (rs,n)->decode(rs.getString(1),Saved.class),journey,user,source);
        if(!contexts.isEmpty())return contexts.getFirst();
        // Upgrade existing buttons only when their immutable target still agrees with authoritative state.
        // A historical source must never borrow whichever outfit happens to be current.
        Checkpoint active=current(user);
        var versions=jdbc.query("SELECT option_json FROM storefront_outfit_versions WHERE journey_id=? AND scoped_user_id=? AND source_request_id=?",
            (rs,n)->decode(rs.getString(1),FashionSelectedOutfitStore.Option.class),journey,user,source);
        boolean sameOutfit=!versions.isEmpty()&&active.option()!=null&&active.boardReady()
            &&FashionSelectedOutfitStore.identityKey(versions.getFirst()).equals(FashionSelectedOutfitStore.identityKey(active.option()));
        boolean sameBatch=false;
        if(active.recommendation()!=null)for(JsonNode attachment:turn.path("attachments"))
            if(active.recommendation().recommendationId().equals(attachment.path("selectionAction").path("recommendationId").asText()))sameBatch=true;
        // Feedback/companion operations also need the selected catalog target to belong to that outfit.
        boolean coherent=sameOutfit&&(!Set.of("DISLIKE","LIKE","TRY_ON_SINGLE","FIND_COMPANION").contains(action)
            ||active.recommendation()!=null&&active.recommendation().selectedRank()!=null&&active.recommendation().options().stream()
                .filter(o->o.rank()==active.recommendation().selectedRank()).anyMatch(o->active.option().garments().stream().anyMatch(g->g.candidateCode().equals(o.candidateCode()))));
        if(coherent||sameBatch&&BROWSE.contains(action)) {
            var upgraded=new Saved(active,fingerprint(active),active.option()==null?turn.path("text").asText(""):active.option().summary(),
                turn.path("attachments").path(0).path("dataUrl").asText(""),false);
            jdbc.update("INSERT IGNORE INTO storefront_action_contexts(journey_id,source_request_id,scoped_user_id,context_json) VALUES(?,?,?,?)",journey,source,user,encode(upgraded));
            return upgraded;
        }
        // Existing customer history predates action snapshots. Recover only a complete immutable outfit.
        if(!Set.of("TRY_ON","TRY_ON_PHOTO").contains(action))
            throw invalid("这条旧记录缺少完整操作信息，可以从搭配记录恢复，或使用最新按钮");
        var legacy=jdbc.query("SELECT option_json,board_json FROM storefront_outfit_versions WHERE journey_id=? AND scoped_user_id=? AND source_request_id=?",
            (rs,n)->new Saved(null,"legacy",decode(rs.getString(1),FashionSelectedOutfitStore.Option.class).summary(),
                read(rs.getString(2)).path("dataUrl").asText(""),true),journey,user,source);
        if(legacy.isEmpty())throw invalid("这条旧记录的搭配已不可用，请重新选款");
        return legacy.getFirst();
    }

    Checkpoint current(String user) {
        return new Checkpoint(outfits.selected(user).orElse(null),outfits.boardReadyForCurrentSelection(user),
            external.currentAnchor(user).orElse(null),external.currentRecommendation(user).orElse(null),
            temporary.actionCheckpoint(user),searches.last(user).orElse(null));
    }
    String fingerprint(Checkpoint s) {
        var value=json.createObjectNode();
        value.put("outfit",s.option()==null?"":FashionSelectedOutfitStore.identityKey(s.option()));
        value.put("boardReady",s.boardReady());
        if(s.anchor()!=null)value.put("anchor",s.anchor().candidateCode()+":"+s.anchor().imageAssetId()+":"+s.anchor().imageAssetVersion());
        if(s.recommendation()!=null) {
            value.put("recommendation",s.recommendation().recommendationId());
            value.set("options",json.valueToTree(s.recommendation().options()));
            value.set("selected",json.valueToTree(s.recommendation().selectedRank()));
        }
        var t=s.temporary();
        if(t!=null) {
            value.set("reference",json.valueToTree(t.selectedReference()));
            value.set("candidate",json.valueToTree(t.selectedExternalCandidate()));
            value.set("pendingChoice",json.valueToTree(t.pendingChoice()));
            value.put("batch",t.externalCandidateSession()==null?"":t.externalCandidateSession().sessionId());
            value.set("temporaryBoard",json.valueToTree(t.composedBoard()));
        }
        value.set("search",json.valueToTree(s.search()));
        return StorefrontTurnStore.fingerprint(value.toString());
    }
    private void checkAssets(Checkpoint s) {
        if(s.option()!=null)for(var g:s.option().garments())
            if(images.find(g.assetOwner(),g.assetId(),g.assetVersion()).isEmpty())throw invalid("之前那套的衣服原图已过期，请重新选款");
    }
    private void checkExpiry(Checkpoint s) {
        Instant now=Instant.now();
        if(s.anchor()!=null&&!s.anchor().expiresAt().isAfter(now)||s.recommendation()!=null&&!s.recommendation().expiresAt().isAfter(now))
            throw invalid("之前的选款已过期，请重新选择");
        var t=s.temporary();
        if(t.selectedReference()!=null&&!t.selectedReference().expiresAt().isAfter(now)
                ||t.selectedExternalCandidate()!=null&&!t.selectedExternalCandidate().expiresAt().isAfter(now)
                ||t.externalCandidateSession()!=null&&!t.externalCandidateSession().createdAt().plus(TemporaryGarmentReferenceStore.RETENTION).isAfter(now))
            throw invalid("之前的照片选款已过期，请重新选择");
    }
    private JsonNode read(String value) {try{return json.readTree(value);}catch(Exception e){throw new IllegalStateException("Invalid action context",e);}}
    private String encode(Object value) {try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException(e);}}
    private <T>T decode(String value,Class<T> type) {try{return json.readValue(value,type);}catch(Exception e){throw new IllegalStateException(e);}}
    private static IllegalArgumentException invalid(String message){return new IllegalArgumentException(message);}
    static String errorCode(IllegalArgumentException error){return error instanceof ClientRefreshRequired?"CLIENT_REFRESH_REQUIRED":"ACTION_CONTEXT_CHANGED";}
    public static final class ClientRefreshRequired extends IllegalArgumentException {
        public ClientRefreshRequired(){super("页面已更新，请刷新页面后继续；已选衣服、照片和对话会保留。");}
    }
    public record Preview(boolean confirmationRequired,String message,String summary,String imageUrl,String contextToken) { }
    public record Checkpoint(FashionSelectedOutfitStore.Option option,boolean boardReady,Anchor anchor,
        FashionExternalSelectionStore.Recommendation recommendation,TemporaryGarmentReferenceStore.DurableState temporary,FashionSearchContext search) { }
    public record Saved(Checkpoint state,String fingerprint,String summary,String imageUrl,boolean legacy) { }
    private record Proof(String journey,String user,String source,String action,String currentFingerprint,boolean historical,Saved saved) { }
}
