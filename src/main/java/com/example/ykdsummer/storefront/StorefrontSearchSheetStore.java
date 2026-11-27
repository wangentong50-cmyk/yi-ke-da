package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import java.util.*;

/** Main-Agent searches and guide buttons share the existing durable search sheet. */
@Service
@ConditionalOnProperty(name="app.persistence.enabled",havingValue="true")
public class StorefrontSearchSheetStore {
    private final JdbcTemplate jdbc;private final ObjectMapper json;private final FashionSearchContextStore searchContexts;
    @org.springframework.beans.factory.annotation.Autowired(required=false) private StorefrontTaskStateStore taskStates;
    public StorefrontSearchSheetStore(JdbcTemplate jdbc,ObjectMapper json,FashionSearchContextStore searchContexts){this.jdbc=jdbc;this.json=json;this.searchContexts=searchContexts;}
    public SearchEvidenceContext.Source previousEvidence() {
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||owner.journeyId().isBlank())return null;
        var rows=jdbc.query("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=?",
                (rs,n)->rs.getString(1),owner.journeyId(),owner.userId());
        if(rows.isEmpty())return null;
        try {
            var node=json.readTree(rows.getFirst()).path("mainSearch");
            if(!node.isObject()||node.path("request").asText().equals(owner.requestId()))return null;
            return json.treeToValue(node,SearchEvidenceContext.Source.class);
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Stored search evidence invalid",invalid);}
    }
    /** Save literal/type-checked proposals before a technical model failure can interrupt continuation. */
    @Transactional
    public void rememberDraft(LlmToolRoutePlanner.Plan plan,String raw) {
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||owner.journeyId().isBlank()||!owner.userId().startsWith("storefront:"))return;
        var source=new SearchEvidenceContext.Source(owner.userId(),owner.journeyId(),owner.requestId(),
                SearchEvidenceContext.retainedEvidence(plan,raw),plan,System.currentTimeMillis(),false);
        try {
            var initial=json.createObjectNode();initial.put("version",owner.requestId());initial.put("anchorCode","");initial.put("withoutWeather",false);
            initial.set("query",json.valueToTree(new StorefrontVisualGuideService.Query("","","","","","","",false,false,"")));
            for(String field:List.of("proposals","conflicts","resultCodes","experts","asked"))initial.set(field,json.createArrayNode());
            initial.set("mainSearch",json.valueToTree(source));
            jdbc.update("""
                INSERT INTO fashion_visual_guide_state(journey_id,scoped_user_id,request_version,state_json)
                VALUES(?,?,?,?)
                ON DUPLICATE KEY UPDATE state_json=JSON_SET(state_json,'$.mainSearch',CAST(? AS JSON))
                """,owner.journeyId(),owner.userId(),owner.requestId(),json.writeValueAsString(initial),json.writeValueAsString(source));
            PipelineDiagnostics.record("SEARCH_EVIDENCE_SAVED",Map.of("sourceRequest",owner.requestId(),"slots",plan.constraints().garments().size(),
                    "inheritedFrom",SearchEvidenceContext.current()==null?"":SearchEvidenceContext.current().request()));
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Cannot preserve search evidence",invalid);}
    }
    @Transactional
    public void prepare(LlmToolRoutePlanner.Plan plan,FashionSearchPlanVerifier.Verification checked,String raw){
        var owner=RecommendationPreferenceContext.current();
        if(owner==null||!owner.userId().startsWith("storefront:")||owner.journeyId().isBlank())return;
        var rows=jdbc.query("SELECT state_json FROM fashion_visual_guide_state WHERE journey_id=? AND scoped_user_id=? FOR UPDATE",(rs,n)->rs.getString(1),owner.journeyId(),owner.userId());
        try{
            ObjectNode state=rows.isEmpty()?json.createObjectNode():(ObjectNode)json.readTree(rows.getFirst());
            String target=StorefrontSearchStateCompiler.targetOf(plan);
            boolean switched=StorefrontSearchStateCompiler.changesTarget(state.path("query").path("category").asText(),target);
            boolean fresh=checked.newTarget()||switched;
            ObjectNode query=fresh||!state.path("query").isObject()?(ObjectNode)json.valueToTree(new StorefrontVisualGuideService.Query("","","","","","","",false,false,"")):(ObjectNode)state.path("query").deepCopy();
            if(switched&&!checked.clearedFields().contains("occasion"))query.put("occasion",state.path("query").path("occasion").asText(""));
            for(String field:checked.clearedFields()){
                if(field.equals("colors")){query.put("color","");query.put("palette","");}
                else if(field.startsWith("shape."))query.withObject("shape").remove(field.substring(6));
                else if(Set.of("excluded","preferred").contains(field))query.set(field,json.createObjectNode());
                else if(field.equals("categories"))query.set(field,json.createArrayNode());
                else if(field.equals("predicates"))query.set(field,json.createArrayNode());
                else if(Set.of("offSeason","layering").contains(field))query.put(field,false);
                else query.put(field,"");
            }
            var slots=plan.constraints().garments();
            if(slots.isEmpty()&&!plan.constraints().category().isBlank())query.put("category",plan.constraints().category());
            if(slots.size()==1){
                var slot=slots.getFirst();query.put("category",slot.category());
                var extra=new ArrayList<FashionQueryPredicate>();
                for(var old:query.path("predicates"))extra.add(json.treeToValue(old,FashionQueryPredicate.class));
                for(var p:slot.predicates()){
                    String dimension=p.attribute().name(),field=switch(dimension){case "FIT"->"fit";case "STYLE"->"style";case "PATTERN"->"pattern";default->"";};
                    if(!FashionVisualFeatures.DIMENSIONS.contains(dimension)||p.strength()!=FashionQueryPredicate.Strength.HARD&&p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE){
                        if(p.polarity()==FashionQueryPredicate.Polarity.INCLUDE)extra.removeIf(old->old.attribute()==p.attribute()&&old.polarity()==p.polarity());
                        if(!extra.contains(p))extra.add(p);continue;
                    }
                    if(p.strength()!=FashionQueryPredicate.Strength.HARD){if(FashionVisualFeatures.DIMENSIONS.contains(dimension))query.withObject("preferred").put(dimension,p.value());continue;}
                    if(p.polarity()==FashionQueryPredicate.Polarity.EXCLUDE){
                        if(FashionVisualFeatures.DIMENSIONS.contains(dimension)){
                            var excluded=query.withObject("excluded");var values=new LinkedHashSet<String>();excluded.path(dimension).forEach(v->values.add(v.asText()));values.add(p.value());excluded.set(dimension,json.valueToTree(values));
                        }continue;
                    }
                    if(!field.isBlank())query.put(field,p.value());
                    else if(FashionVisualFeatures.SHAPE_DIMENSIONS.contains(dimension))query.withObject("shape").put(dimension,p.value());
                }
                query.set("predicates",json.valueToTree(extra));
            }else if(slots.size()>1){
                // A whole outfit has per-slot contracts; never squeeze it into one TOP/BOTTOM query.
                query=(ObjectNode)json.valueToTree(new StorefrontVisualGuideService.Query("","","","","","","",false,false,""));
            }
            // Positive color truth is the versioned policy (including OR), not a stale representative color.
            if(fresh||checked.changedFields().stream().anyMatch(f->Set.of("color","colors").contains(f))){query.put("color","");query.put("palette","");}
            StorefrontVisualGuideService.pruneOverriddenExclusions(query,plan.constraints().colors(),json);
            var confirmed=com.example.ykdsummer.ai.orchestration.ConfirmedPhotoMatchContext.searchSource();
            String intent=confirmed!=null&&confirmed.plan().equals(plan)?state.path("query").path("intent").asText(""):raw==null?"":raw;
            query.put("intent",intent.substring(0,Math.min(240,intent.length())));
            var validated=json.treeToValue(query,StorefrontVisualGuideService.Query.class);
            state.set("query",json.valueToTree(validated));state.put("version",owner.requestId());
            var active=EffectiveColorContext.current().constraints();
            var c=plan.constraints();
            var complete=new LlmToolRoutePlanner.Plan(plan.decision(),plan.selectedTools(),plan.clarificationQuestion(),plan.intent(),plan.action(),
                    plan.capabilityPackages(),plan.references(),plan.source(),plan.targetSlot(),new LlmToolRoutePlanner.Constraints(c.category(),c.hard(),c.soft(),active,c.garments(),c.preserved()),
                    plan.steps(),plan.generateImage(),plan.confidence(),plan.experts());
            String corpus=SearchEvidenceContext.retainedEvidence(plan,raw)+"\n"+String.join("\n",active.stream().map(ColorConstraint::evidence).distinct().toList());
            state.set("mainSearch",json.valueToTree(new SearchEvidenceContext.Source(owner.userId(),owner.journeyId(),owner.requestId(),corpus,complete,System.currentTimeMillis(),true)));
            if(fresh){
                state.putNull("weather");state.put("withoutWeather",false);state.put("anchorCode","");state.set("asked",json.createArrayNode());
            }
            for(String field:List.of("proposals","conflicts","resultCodes"))state.set(field,json.createArrayNode());
            if(!state.has("experts"))state.set("experts",json.createArrayNode());
            if(!state.has("asked"))state.set("asked",json.createArrayNode());
            if(!state.has("anchorCode"))state.put("anchorCode","");
            if(!state.has("withoutWeather"))state.put("withoutWeather",false);
            jdbc.update("INSERT INTO fashion_visual_guide_state(journey_id,scoped_user_id,request_version,state_json) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE request_version=VALUES(request_version),state_json=VALUES(state_json)",owner.journeyId(),owner.userId(),owner.requestId(),json.writeValueAsString(state));
            // The durable sheet is authoritative; do not let the legacy refinement cache restore a removed color/keyword.
            searchContexts.clear(owner.userId());
            var facts=new VisualRecommendationContext.Facts(json.convertValue(validated,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}),null,validated.offSeason());
            var requirement=slots.size()==1?slots.getFirst():null;
            VisualRecommendationContext.replaceSearchSheet(validated.occasion(),facts,
                g->(requirement==null||requirement.accepts(g))&&(validated.category().isBlank()||StorefrontVisualGuideService.exact(validated,g)),
                g->(requirement==null||requirement.accepts(g))&&(validated.category().isBlank()||StorefrontVisualGuideService.exact(validated.withoutPositiveColor(),g)));
            PipelineDiagnostics.record("MAIN_SEARCH_SHEET_COMMITTED",Map.of("query",validated,"mode",fresh?"NEW_TARGET":checked.updateMode(),"attributeVersion",FashionAttributeCatalog.VERSION));
            if(taskStates!=null)taskStates.commitCurrent(facts.query(),Set.of(),complete.constraints());
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Cannot preserve verified search sheet",invalid);}
    }
}
