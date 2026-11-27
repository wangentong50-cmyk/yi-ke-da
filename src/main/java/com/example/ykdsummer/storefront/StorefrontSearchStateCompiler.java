package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.PipelineDiagnostics;
import com.example.ykdsummer.fashion.application.PlannedColorPolicy;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.*;

/** Compiles one executable query. Reviewers inspect this result; their field masks never mutate it. */
public final class StorefrontSearchStateCompiler {
    private static final ObjectMapper JSON=new ObjectMapper();
    public record Compiled(StorefrontVisualGuideService.Query query,boolean newTarget,Set<String> changedFields,Set<String> clearedFields) { }
    private StorefrontSearchStateCompiler() { }

    public static boolean clearsPositiveColors(JsonNode intent){
        var patch=intent.path("proposalQueryPatch");
        return patch.has("color")&&patch.path("color").asText().isBlank()||patch.has("palette")&&patch.path("palette").asText().isBlank();
    }
    public static boolean changesTarget(String previous,String proposed){
        return previous!=null&&!previous.isBlank()&&proposed!=null&&!proposed.isBlank()
            &&!FashionAttributeCatalog.sameCategoryFamily(previous,proposed);
    }
    public static String targetOf(com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Plan plan){
        return plan.constraints().garments().size()==1?plan.constraints().garments().getFirst().category():plan.constraints().category();
    }
    public static StorefrontVisualGuideService.Query targetBase(StorefrontVisualGuideService.Query previous,String category){
        return new StorefrontVisualGuideService.Query(category,"","","","","",previous==null?"":previous.occasion(),false,false,"");
    }
    public static Compiled compile(StorefrontVisualGuideService.Query previous,StorefrontVisualGuideService.Query proposed,JsonNode intent){
        String action=intent.path("action").asText();
        String mode=intent.path("queryUpdateMode").asText("");
        if(!Set.of("","NEW_TARGET","REFINE","CONTINUE").contains(mode))throw field("queryUpdateMode","Unknown primary query update mode");
        JsonNode patch=intent.path("proposalQueryPatch");
        if(!patch.isMissingNode()&&!patch.isObject())throw field("proposalQueryPatch","Expected an explicit query patch object");
        var colors=PlannedColorPolicy.read(intent.path("colors"),JSON);
        boolean switched=previous!=null&&changesTarget(previous.category(),proposed.category());
        if("NEXT_BATCH".equals(action)&&switched)throw field("query.category","A continuation cannot change the target body slot; replan this as a new search");
        if("NEXT_BATCH".equals(action)&&previous!=null&&patch.isEmpty()&&colors.isEmpty())return result(previous,previous,false);
        boolean fresh=previous==null||switched||"NEW_TARGET".equals(mode);
        var base=tree(fresh?targetBase(previous,proposed.category()):previous);
        var candidate=tree(proposed);
        if(!proposed.category().isBlank()){
            if(!base.path("category").asText().equals(proposed.category()))base.set("categories",JSON.createArrayNode());
            base.put("category",proposed.category());
        }
        for(var entry:candidate.properties()){
            String key=entry.getKey();JsonNode value=entry.getValue();
            if(Set.of("category","intent").contains(key)||patch.has(key)||empty(value))continue;
            mergePresent(base,key,value);
        }
        if(patch.isObject())applyPatch(base,(ObjectNode)patch);
        if(intent.path("clearOccasion").asBoolean())base.put("occasion","");
        if(previous!=null&&Set.of("COMPANION_SEARCH","PHOTO_CONTINUE").contains(action)&&!intent.path("sharedRequirementsChanged").asBoolean()){
            if(!patch.has("offSeason"))base.put("offSeason",proposed.offSeason()||previous.offSeason());
            if(!patch.has("layering"))base.put("layering",proposed.layering()||previous.layering());
        }
        boolean positiveChanged=colors.stream().anyMatch(c->PlannedColorPolicy.covers(c,base.path("category").asText())
            &&(c.operation()==ColorConstraint.Operation.INCLUDE||c.operation()==ColorConstraint.Operation.REMOVE
                &&(PlannedColorPolicy.matchesQuery(c,base.path("color").asText())||c.matchScope()==ColorConstraint.MatchScope.TONE&&c.value().equals(base.path("palette").asText()))));
        if(positiveChanged){base.set("color",candidate.path("color"));base.set("palette",candidate.path("palette"));}
        for(var color:colors)if(color.operation()==ColorConstraint.Operation.REMOVE&&PlannedColorPolicy.covers(color,base.path("category").asText())){
            var negatives=base.withObject("excluded");
            for(String dimension:List.of("COLOR","COLOR_TONE")){
                var kept=JSON.createArrayNode();negatives.path(dimension).forEach(v->{if(!FashionColorTaxonomy.code(v.asText()).replace("EXACT:","").equals(color.value()))kept.add(v);});
                if(kept.isEmpty())negatives.remove(dimension);else negatives.set(dimension,kept);
            }
        }
        base.put("intent",proposed.intent());
        var effective=read(base);
        if(!proposed.category().isBlank()&&!"NEXT_BATCH".equals(action)&&!effective.category().equals(proposed.category()))
            throw field("query.category","Compiled query changed the primary proposal target");
        return result(previous,effective,fresh);
    }
    public static StorefrontVisualGuideService.Query applyExplicitPatch(StorefrontVisualGuideService.Query previous,JsonNode patch){
        if(!patch.isObject())throw field("proposalQueryPatch","Expected an object");
        String category=patch.path("category").asText(previous.category());
        var base=tree(changesTarget(previous.category(),category)?targetBase(previous,category):previous);
        applyPatch(base,(ObjectNode)patch);return read(base);
    }
    private static void applyPatch(ObjectNode base,ObjectNode patch){
        for(var entry:patch.properties()){
            String key=entry.getKey();JsonNode value=entry.getValue();
            if(!base.has(key))throw field("proposalQueryPatch."+key,"Unknown query field");
            if(key.equals("category")&&!base.path(key).equals(value)&&!patch.has("categories"))base.set("categories",JSON.createArrayNode());
            if(Set.of("shape","preferred","excluded").contains(key)&&value.isObject()&&!value.isEmpty()){
                var target=base.withObject(key);
                value.properties().forEach(e->{if(empty(e.getValue()))target.remove(e.getKey());else target.set(e.getKey(),e.getValue());});
            }else base.set(key,value);
        }
    }
    private static void mergePresent(ObjectNode base,String field,JsonNode value){
        if(value.isObject()){
            var target=base.withObject(field);
            value.properties().forEach(e->{
                if(field.equals("excluded")&&e.getValue().isArray()){
                    var values=new LinkedHashSet<String>();target.path(e.getKey()).forEach(v->values.add(v.asText()));e.getValue().forEach(v->values.add(v.asText()));
                    target.set(e.getKey(),JSON.valueToTree(values));
                }else if(!empty(e.getValue()))target.set(e.getKey(),e.getValue());
            });
        }else if(field.equals("predicates")&&value.isArray()){
            var all=JSON.createArrayNode();
            for(var old:base.path(field)){
                boolean replaced=false;for(var next:value)if(next.path("polarity").asText().equals("INCLUDE")&&next.path("attribute").equals(old.path("attribute"))&&next.path("polarity").equals(old.path("polarity")))replaced=true;
                if(!replaced)all.add(old);
            }
            for(var next:value){boolean exists=false;for(var old:all)if(old.equals(next))exists=true;if(!exists)all.add(next);}
            base.set(field,all);
        }else base.set(field,value);
    }
    private static Compiled result(StorefrontVisualGuideService.Query previous,StorefrontVisualGuideService.Query query,boolean fresh){
        var old=tree(previous==null?targetBase(null,""):previous);var now=tree(query);
        var changed=new LinkedHashSet<String>();var cleared=new LinkedHashSet<String>();
        now.properties().forEach(e->{if(!e.getValue().equals(old.path(e.getKey()))){changed.add(e.getKey());if(empty(e.getValue()))cleared.add(e.getKey());}});
        return new Compiled(query,fresh,Set.copyOf(changed),Set.copyOf(cleared));
    }
    private static boolean empty(JsonNode value){return value.isMissingNode()||value.isNull()||value.isTextual()&&value.asText().isBlank()
        ||value.isContainerNode()&&value.isEmpty()||value.isBoolean()&&!value.asBoolean()||value.isIntegralNumber()&&value.asLong()==0;}
    private static ObjectNode tree(StorefrontVisualGuideService.Query query){return JSON.valueToTree(query);}
    private static StorefrontVisualGuideService.Query read(JsonNode query){try{return JSON.treeToValue(query,StorefrontVisualGuideService.Query.class);}
        catch(Exception invalid){throw field("query",Objects.toString(invalid.getMessage(),"Invalid compiled query"));}}
    private static PipelineDiagnostics.PlanFieldException field(String path,String message){return new PipelineDiagnostics.PlanFieldException(path,"SEARCH_STATE_CONFLICT",message);}
}
