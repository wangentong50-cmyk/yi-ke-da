package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.*;

/** Checks a structured retrieval goal against executable tools. Never reads customer prose or grants tools. */
public final class AgentPlanCapabilityCoverage {
    private AgentPlanCapabilityCoverage() { }
    public static final String MISSING="PLAN_RETRIEVAL_CAPABILITY_MISSING";
    private static final Set<String> ACTIONS=Set.of("SEARCH_PERSONAL_WARDROBE","SEARCH_EXTERNAL_CANDIDATES",
        "SEARCH_PUBLIC_REFERENCE","SEARCH_TEMPORARY_GARMENT","CONFIRM_EXTERNAL_SEARCH",
        "MORE_OPTIONS","REPLACE_GARMENT","REFINE_RECOMMENDATION");
    private static final Set<String> INTENTS=Set.of("SEARCH_SCOPE","SEARCH_WARDROBE","SEARCH_PUBLIC_REFERENCE",
        "SEARCH_TEMPORARY_GARMENT","RECOMMEND_OUTFIT");
    private static final Set<String> PERSONAL=Set.of("search_wardrobe","search_wardrobe_semantic","show_wardrobe_items",
        "recommend_outfits_from_wardrobe","show_current_recommended_wardrobe_items");
    private static final Set<String> EXTERNAL=Set.of("search_fashion_products","find_external_outfits","recommend_external_companion_garments","search_quoted_companions");
    private static final Map<String,Set<String>> SOURCES=Map.of(
        "PERSONAL_WARDROBE",PERSONAL,"EXTERNAL_CANDIDATE",EXTERNAL,
        "PUBLIC_REFERENCE",Set.of("search_fashion_references"),
        "TEMPORARY_IMAGE",Set.of("search_temporary_garment_candidates","show_temporary_garment_candidates"),
        "CROSS_SOURCE",Set.of("recommend_cross_source_companion"));

    public record Gap(String code,String source,String action,Set<String> selectedTools,
                      Set<String> requiredAnyOf,Set<String> availableCompatibleTools) {
        public String feedback(){
            return code+": source="+source+", action="+action+", selected="+new TreeSet<>(selectedTools)
                +", requiredAnyOf="+new TreeSet<>(requiredAnyOf)+", availableCompatible="+new TreeSet<>(availableCompatibleTools)
                +(source.equals("CROSS_SOURCE")?"；跨来源也可同时选择已授权的个人衣橱检索和外部检索能力":"")
                +"。当前结构化检索目标尚无可执行的服装检索能力；天气、历史和偏好读取不能代替检索。按原任务修正工具，不改来源、已确认衣物和筛选条件，不向顾客请求内部修复授权。若原话实际不是检索，应纠正action/intent，不得为了通过检查新增检索需求。";
        }
    }
    public static Optional<Gap> check(LlmToolRoutePlanner.Plan plan,Set<String> authorized,Set<String> candidates){
        if(plan==null||plan.decision()!=LlmToolRoutePlanner.Decision.ROUTE)return Optional.empty();
        String action=token(plan.action());
        // A current selection/try-on/write action takes precedence over a broader historical search label.
        if(!ACTIONS.contains(action)&&(!Set.of("","UNSPECIFIED","UNKNOWN").contains(action)||!INTENTS.contains(token(plan.intent()))))return Optional.empty();
        if(action.equals("REPLACE_GARMENT")&&!Collections.disjoint(authorized,Set.of("compose_quoted_outfit","replace_selected_outfit_garment",
                "select_current_outfit","select_temporary_garment_candidate","select_external_companion_garment",
                "select_wardrobe_preview_item","select_recommended_outfit")))return Optional.empty();
        String source=token(plan.source());
        if(source.isBlank()||source.equals("UNSPECIFIED"))source=switch(action){
            case "SEARCH_PERSONAL_WARDROBE"->"PERSONAL_WARDROBE";
            case "SEARCH_EXTERNAL_CANDIDATES","CONFIRM_EXTERNAL_SEARCH"->"EXTERNAL_CANDIDATE";
            case "SEARCH_PUBLIC_REFERENCE"->"PUBLIC_REFERENCE";
            case "SEARCH_TEMPORARY_GARMENT"->"TEMPORARY_IMAGE";
            default->"UNSPECIFIED";};
        Set<String> required=SOURCES.getOrDefault(source,Set.of());
        if(source.equals("EXTERNAL_CANDIDATE")&&!plan.constraints().preserved().isEmpty()&&!plan.constraints().garments().isEmpty()
                &&(QuotedImageContext.scoped()||GarmentTaskContext.available()!=null))required=Set.of("search_quoted_companions");
        // Only the whole-outfit executor can enforce each external outfit's separate garment requirements.
        if(source.equals("EXTERNAL_CANDIDATE")&&plan.constraints().garments().size()>1)
            required=Set.of("find_external_outfits");
        if(!Collections.disjoint(authorized,required))return Optional.empty();
        if(source.equals("CROSS_SOURCE")&&!Collections.disjoint(authorized,PERSONAL)
                &&!Collections.disjoint(authorized,EXTERNAL))return Optional.empty();
        // A verified temporary garment may genuinely need a same-photo review before searching.
        // Ownership/version validation and tool availability remain the compiler's responsibility.
        if(source.equals("TEMPORARY_IMAGE")&&authorized.contains("review_temporary_garment_photo")
                &&plan.references().stream().anyMatch(r->r.type().equals("TEMPORARY_GARMENT")))return Optional.empty();
        var suggested=new HashSet<>(required);
        if(source.equals("CROSS_SOURCE")){suggested.addAll(PERSONAL);suggested.addAll(EXTERNAL);}
        var available=new TreeSet<String>(candidates);available.retainAll(suggested);
        return Optional.of(new Gap(MISSING,source,action,Set.copyOf(authorized),required,Set.copyOf(available)));
    }
    private static String token(String value){return value==null?"":value.strip().toUpperCase(Locale.ROOT);}
}
