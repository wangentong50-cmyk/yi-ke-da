package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact.SelectionAction;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

/** One owned read projection. Reading diagnostics cannot replay tools or mutate a journey. */
@RestController
@ConditionalOnProperty(name={"app.storefront.enabled","app.persistence.enabled"},havingValue="true")
public class StorefrontJourneyInsightsController {
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    private final StorefrontIdentityService identities;
    private final StorefrontTurnStore turns;
    private final StorefrontCandidateFeedbackService feedback;
    private final StorefrontLearningStore learning;
    private final StorefrontCandidateFeedbackStore feedbackStore;
    private final StorefrontPersonPhotoService photos;
    private final FashionSelectedOutfitStore outfits;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private com.example.ykdsummer.fashion.application.FashionExternalSelectionStore external;
    private com.example.ykdsummer.fashion.application.FashionDatasetCandidateService catalog;
    private com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporary;
    private com.example.ykdsummer.ai.service.LocalImageAssetStore images;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setTemporary(com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporary,
            com.example.ykdsummer.ai.service.LocalImageAssetStore images){this.temporary=temporary;this.images=images;}
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setExternal(com.example.ykdsummer.fashion.application.FashionExternalSelectionStore external,
            com.example.ykdsummer.fashion.application.FashionDatasetCandidateService catalog){this.external=external;this.catalog=catalog;}
    public StorefrontJourneyInsightsController(StorefrontIdentityService identities,StorefrontTurnStore turns,
            StorefrontCandidateFeedbackService feedback,StorefrontLearningStore learning,StorefrontCandidateFeedbackStore feedbackStore,StorefrontPersonPhotoService photos,
            FashionSelectedOutfitStore outfits,JdbcTemplate jdbc,ObjectMapper json){
        this.identities=identities;this.turns=turns;this.feedback=feedback;this.learning=learning;this.photos=photos;
        this.feedbackStore=feedbackStore;
        this.outfits=outfits;this.jdbc=jdbc;this.json=json;
    }
    @GetMapping("/api/storefront/journey-insights")
    public ResponseEntity<?> read(HttpServletRequest request) {
        var s=session(request);if(s==null)return ResponseEntity.status(401).build();
        var photo=photos.view(s.journeyId(),s.scopedUserId());
        var pending=turns.pendingTryOnPhoto(s.journeyId());
        var details=feedback.details(s.journeyId(),s.scopedUserId());
        Set<String> shown=new HashSet<>();
        for(var turn:turns.timeline(s.journeyId()))for(var a:turn.path("attachments")){
            String code=a.path("selectionAction").path("candidateId").asText();if(!code.isBlank())shown.add(code);
        }
        var selected=outfits.selected(s.scopedUserId()).filter(o->o.garments().stream()
            .filter(g->!g.candidateCode().isBlank()).allMatch(g->shown.contains(g.candidateCode())));
        var anchor=external==null||catalog==null?Optional.<com.example.ykdsummer.fashion.domain.FashionExternalCandidate>empty():
            external.currentAnchor(s.scopedUserId()).filter(a->shown.contains(a.candidateCode())).flatMap(a->catalog.findByCandidateCode(a.candidateCode()));
        var personal=temporary==null||images==null||!photo.available()?Optional.<com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.Reference>empty():temporary.selected(s.scopedUserId(),images);
        var companion=personal.isEmpty()?Optional.<com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore.ExternalCandidate>empty():
            temporary.selectedExternalCandidate(s.scopedUserId()).filter(c->shown.contains(c.candidateCode()));
        var operations=jdbc.query("SELECT request_id,request_kind,status,created_at,updated_at FROM storefront_web_request WHERE journey_id=? ORDER BY created_at DESC LIMIT 80",
            (rs,n)->Map.of("requestId",rs.getString(1),"kind",rs.getString(2),"state",rs.getString(3),"createdAt",rs.getTimestamp(4).toInstant().toString(),"updatedAt",rs.getTimestamp(5).toInstant().toString()),s.journeyId());
        boolean running=operations.stream().anyMatch(o->"RUNNING".equals(o.get("state"))||"QUEUED".equals(o.get("state")));
        boolean temporaryBoard=personal.isPresent()&&companion.isPresent()&&temporary.boardReadyForCurrentSelection(s.scopedUserId(),images);
        boolean board=selected.isPresent()&&outfits.boardReadyForCurrentSelection(s.scopedUserId())||temporaryBoard;
        String phase=running?"PROCESSING":pending!=null?(photo.readyForTryOn()?"AWAITING_TRY_ON_CONFIRMATION":"AWAITING_PERSON_PHOTO")
            :board?"BOARD_READY":selected.isPresent()||companion.isPresent()?"OUTFIT_SELECTED":anchor.isPresent()||personal.isPresent()?"ANCHOR_SELECTED":!details.isEmpty()?"CHOOSING":"START";
        var explicit=jdbc.query("""
            SELECT feedback_id,candidate_code,reasons_json,preferences_json,status,saved_long_term,created_at
            FROM storefront_candidate_feedback WHERE scoped_user_id=? AND (journey_id=? OR saved_long_term=TRUE)
            ORDER BY created_at DESC LIMIT 100
            """,(rs,n)->Map.of("feedbackId",rs.getString(1),"candidateCode",rs.getString(2),"reasons",parse(rs.getString(3)),
                "preferences",parse(rs.getString(4)),"preferenceLabels",preferenceLabels(parse(rs.getString(4))),"active","ACTIVE".equals(rs.getString(5)),"savedLongTerm",rs.getBoolean(6),"createdAt",rs.getTimestamp(7).toInstant().toString()),s.scopedUserId(),s.journeyId());
        var decisions=jdbc.query("""
            SELECT request_id,decision_kind,elapsed_ms,result_count,snapshot_json,created_at FROM fashion_recommendation_decisions
            WHERE journey_id=? AND scoped_user_id=? ORDER BY created_at DESC,decision_id DESC LIMIT 120
            """,(rs,n)->Map.of("requestId",rs.getString(1),"kind",rs.getString(2),"elapsedMs",rs.getLong(3),"resultCount",rs.getInt(4),
                "facts",safeFacts(parse(rs.getString(5))),"createdAt",rs.getTimestamp(6).toInstant().toString()),s.journeyId(),s.scopedUserId());
        Map<String,Object> state=new LinkedHashMap<>();
        state.put("version","journey-projection-v1");state.put("journeyId",s.journeyId());state.put("phase",phase);
        state.put("photoAvailable",photo.available());state.put("photoReady",photo.readyForTryOn());
        state.put("selectedItems",selected.map(o->o.garments().stream().map(g->Map.<String,Object>of("role",g.role(),"name",g.displayName(),"candidateCode",g.candidateCode(),"assetVersion",g.assetVersion())).toList()).orElseGet(()->
            anchor.map(c->List.of(Map.<String,Object>of("role",c.categoryCode(),"name",c.displayName(),"candidateCode",c.candidateCode(),"assetVersion",c.imageAssetVersion()))).orElse(List.of())));
        if(personal.isPresent()){
            var own=personal.get();var items=new ArrayList<Map<String,Object>>();
            items.add(Map.of("role",own.category(),"name",own.description(),"candidateCode","","assetVersion",own.version()));
            companion.ifPresent(c->items.add(Map.of("role",c.categoryCode(),"name",c.displayName(),"candidateCode",c.candidateCode(),"assetVersion",c.imageAssetVersion())));
            state.put("selectedItems",items);
        }
        state.put("boardReady",board);state.put("currentCandidateCount",details.size());state.put("shownCount",shown.size());
        state.put("nextStep",nextStep(phase));
        var guideVersions=jdbc.queryForList("SELECT request_version FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",String.class,s.journeyId(),s.scopedUserId());
        state.put("requestVersion",guideVersions.isEmpty()?"":guideVersions.getFirst());
        state.put("taskPlan",plans==null?Map.of():plans.context(s.journeyId(),s.scopedUserId()));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Map.of("state",state,"summary",feedback.summary(s.journeyId(),s.scopedUserId()),
            "events",learning.events(s.journeyId(),s.scopedUserId()),"explicitFeedback",explicit,"operations",operations,"decisions",decisions,
            "policy",Map.of("weakScope","CURRENT_JOURNEY","weakMaxBonus",.08,"tryOnMeansLike",false,"likeAttributesInferred",false,"version","evidence-learning-v1")));
    }
    @PostMapping("/api/storefront/learning-events")
    public ResponseEntity<?> record(@RequestBody EventRequest body,@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,
            @RequestHeader(name="X-Storefront-Request-ID",required=false)String id,HttpServletRequest request){
        var s=session(request);if(s==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return ResponseEntity.status(403).build();
        if(body==null||!Set.of("VIEW","LIKE").contains(body.kind()==null?"":body.kind()))return ResponseEntity.badRequest().build();
        try {
            var c=feedback.validatedCandidate(s.journeyId(),s.scopedUserId(),body.action());
            boolean added=learning.record(s.journeyId(),s.scopedUserId(),id,body.kind(),c);
            return ResponseEntity.ok(Map.of("recorded",added,"message","LIKE".equals(body.kind())?
                ("MEMBER".equals(s.principalType())?"已记住你喜欢这件衣服；不会把它的所有属性都当成你的偏好。":"已记下本次喜欢这件衣服。"):"看图记录仅用于本次体验。"));
        }catch(IllegalArgumentException stale){return ResponseEntity.status(409).body(Map.of("message",stale.getMessage()));}
    }
    @DeleteMapping("/api/storefront/learning-events/{id}")
    public ResponseEntity<?> retract(@PathVariable String id,@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,HttpServletRequest request){
        var s=session(request);if(s==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return ResponseEntity.status(403).build();
        return learning.retract(s.journeyId(),s.scopedUserId(),id)?ResponseEntity.ok(Map.of("message","已撤回这条记录")):ResponseEntity.notFound().build();
    }
    @DeleteMapping("/api/storefront/feedback-evidence/{id}")
    public ResponseEntity<?> withdraw(@PathVariable String id,@RequestHeader(name=StorefrontController.CSRF_HEADER,required=false)String csrf,HttpServletRequest request){
        var s=session(request);if(s==null||!identities.validCsrf(StorefrontController.cookie(request,StorefrontController.SESSION_COOKIE),csrf))return ResponseEntity.status(403).build();
        var owned=jdbc.queryForList("SELECT journey_id FROM storefront_candidate_feedback WHERE feedback_id=? AND scoped_user_id=? AND status='ACTIVE' AND (journey_id=? OR saved_long_term=TRUE)",String.class,id,s.scopedUserId(),s.journeyId());
        if(owned.size()!=1)return ResponseEntity.notFound().build();
        feedbackStore.withdraw(owned.getFirst(),id,s.scopedUserId());
        return ResponseEntity.ok(Map.of("message","已撤回这次反馈；其他仍有效的明确反馈会保留。"));
    }
    private StorefrontIdentityRepository.Session session(HttpServletRequest r){return identities.current(StorefrontController.cookie(r,StorefrontController.SESSION_COOKIE),
        StorefrontController.cookie(r,StorefrontController.DEVICE_COOKIE)).filter(s->s.journey().active(Instant.now())).orElse(null);}
    private JsonNode parse(String value){try{return json.readTree(value);}catch(Exception invalid){return json.createObjectNode();}}
    private List<String> preferenceLabels(JsonNode values){var out=new ArrayList<String>();for(var p:values)
        out.add(StorefrontCandidateFeedbackService.label("CATEGORY",p.path("scopeCode").asText())+"：少推荐"+
            StorefrontCandidateFeedbackService.label(p.path("dimensionCode").asText(),p.path("valueCode").asText()));return out;}
    static Map<String,Object> safeFacts(JsonNode node){
        Map<String,Object> safe=new LinkedHashMap<>();
        for(String key:List.of("contractVersion","rankingVersion","requestVersion","semanticAvailable","semanticHits","structuredPoolHits","hardMatched","structuredScans","structuredBudgetLimited",
            "poolCount","eligibleCount","shownExcludedCount","qualifiedCount","preferenceMatched","selected","action","confidence","sourcePolicy","taskClass","complexityScore",
            "multiAgentEnabled","fastPathEnabled","prepare","mode","reasons","modelBudget","toolBudget","modelRequests","toolRounds","countScope","deadlineMs","taskId","operation","state","generation",
            "expertMode","expertNeeds","planId","revision","runId","inputHash","targetSlot","result","role","round","decision","issues","modelCalls","usage",
            "occasion","offSeason","layering","anchorPresent","preferenceCount","withoutWeather"))
            if(node.has(key))safe.put(key,node.get(key));
        if("PUBLIC_ADVISORY".equals(node.path("scope").asText())) {
            for(String key:List.of("status","collection","corpusHash","evidence","rankingRequested","scope","priority","rejected","applicabilityPolicy"))
                if(node.has(key))safe.put(key,node.get(key));
        }
        if(node.has("anchorPresent")&&node.has("preferenceCount")) {
            Map<String,Object> query=new LinkedHashMap<>();
            for(String key:List.of("category","color","fit","style","pattern","appearance","occasion","offSeason","layering","categories"))
                if(node.path("query").has(key))query.put(key,node.path("query").get(key));
            safe.put("query",query);
            Map<String,Object> weather=new LinkedHashMap<>();
            for(String key:List.of("city","temperature","source","reportedAt","fetchedAt"))
                if(node.path("weather").has(key))weather.put(key,node.path("weather").get(key));
            safe.put("weather",weather);
        }
        if(node.path("diagnostics").isObject()) {
            Map<String,Object> diagnostic=new LinkedHashMap<>();
            var detail=node.path("diagnostics");
            for(String key:List.of("collection","execution","returnedDocuments","mappedGarments","versionAccepted","provenanceRejected","hardCriteriaRejected"))
                if(detail.has(key))diagnostic.put(key,detail.get(key));
            safe.put("diagnostics",diagnostic);
            if(node.has("effectiveHits"))safe.put("effectiveHits",node.get("effectiveHits"));
        }
        return safe;
    }
    static String nextStep(String phase){return switch(phase){
        case "PROCESSING"->"正在处理当前请求，已有选款和照片会保留。";
        case "AWAITING_PERSON_PHOTO"->"拍摄或上传清晰全身照，收到后继续已确认的试穿。";
        case "AWAITING_TRY_ON_CONFIRMATION","BOARD_READY"->"查看搭配图，确认后可用本次照片试穿；也可以重新选款。";
        case "OUTFIT_SELECTED"->"查看这套搭配效果，或调整选款。";
        case "ANCHOR_SELECTED"->"选好的这件可以直接试穿，也可以继续搭配另一件。";
        case "CHOOSING"->"看大图后选择合适的一件，也可以告诉我哪里不喜欢。";
        default->"选择要找的衣服，或拍照搭配自己的衣服。";};}
    @GetMapping(value="/api/storefront/task-plan/{view}",produces="text/markdown;charset=UTF-8")
    public ResponseEntity<?> planView(@PathVariable String view,HttpServletRequest request) {
        var s=session(request);
        if(s==null)return ResponseEntity.status(401).build();
        if(plans==null||!Set.of("PLAN.md","TODO.md").contains(view))return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(plans.export(s.journeyId(),s.scopedUserId(),"TODO.md".equals(view)));
    }
    public record EventRequest(String kind,SelectionAction action){}
}
