package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentPlanCapabilityCoverageTest {
    static final Map<String,String> GOOD=Map.of("EXTERNAL_CANDIDATE","search_fashion_products",
        "PERSONAL_WARDROBE","search_wardrobe","PUBLIC_REFERENCE","search_fashion_references",
        "TEMPORARY_IMAGE","search_temporary_garment_candidates","CROSS_SOURCE","recommend_cross_source_companion");
    static Stream<Arguments> retrievalMatrix(){
        return GOOD.entrySet().stream().flatMap(e->Stream.of("SEARCH_EXTERNAL_CANDIDATES","MORE_OPTIONS","REFINE_RECOMMENDATION","REPLACE_GARMENT")
            .flatMap(action->Stream.of("get_current_weather","get_current_china_time","search_conversation_history",e.getValue())
                .map(tool->Arguments.of(e.getKey(),action,tool,tool.equals(e.getValue())))));
    }
    static LlmToolRoutePlanner.Plan plan(String source,String action,List<String> tools,List<FashionGarmentRequirement> slots,List<LlmToolRoutePlanner.Reference> refs){
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,tools,"","SEARCH_SCOPE",action,Set.of(),refs,source,"UNSPECIFIED",
            new LlmToolRoutePlanner.Constraints("",Set.of(),Set.of(),List.of(),slots),List.of(),false,.99);
    }
    @ParameterizedTest @MethodSource("retrievalMatrix")
    void eachSourceAndContinuationRequiresActualRetrieval(String source,String action,String tool,boolean accepted){
        var result=AgentPlanCapabilityCoverage.check(plan(source,action,List.of(tool),List.of(),List.of()),Set.of(tool),new HashSet<>(List.of(GOOD.get(source),tool)));
        assertThat(result.isEmpty()).isEqualTo(accepted);
        result.ifPresent(gap->{assertThat(gap.code()).isEqualTo(AgentPlanCapabilityCoverage.MISSING);assertThat(gap.availableCompatibleTools()).contains(GOOD.get(source));});
    }
    @Test void aDifferentInventorySourceDoesNotSatisfyTheRequestedSource(){
        for(var expected:GOOD.entrySet())for(var actual:GOOD.entrySet())if(!expected.getKey().equals(actual.getKey())){
            var p=plan(expected.getKey(),"SEARCH_EXTERNAL_CANDIDATES",List.of(actual.getValue()),List.of(),List.of());
            assertThat(AgentPlanCapabilityCoverage.check(p,Set.of(actual.getValue()),Set.of(expected.getValue()))).isPresent();
        }
    }
    @Test void completeExternalOutfitCannotUseOneSingleItemSearch(){
        var slots=List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of()));
        var p=plan("EXTERNAL_CANDIDATE","SEARCH_EXTERNAL_CANDIDATES",List.of("search_fashion_products"),slots,List.of());
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("search_fashion_products"),Set.of("find_external_outfits"))).isPresent();
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("find_external_outfits"),Set.of("find_external_outfits"))).isEmpty();
    }
    @Test void sameTemporaryGarmentReviewRemainsAValidPreparationStep(){
        var ref=new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","owned","photo",1);
        var p=plan("TEMPORARY_IMAGE","SEARCH_TEMPORARY_GARMENT",List.of("review_temporary_garment_photo"),List.of(),List.of(ref));
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("review_temporary_garment_photo"),Set.of())).isEmpty();
        assertThat(AgentPlanCapabilityCoverage.check(plan(p.source(),p.action(),p.selectedTools(),List.of(),List.of()),Set.of("review_temporary_garment_photo"),Set.of())).isPresent();
    }
    @Test void crossSourceMayUseItsDedicatedExecutorOrBothInventorySearches(){
        var p=plan("CROSS_SOURCE","REFINE_RECOMMENDATION",List.of(),List.of(),List.of());
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("recommend_cross_source_companion"),Set.of())).isEmpty();
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("search_wardrobe","search_fashion_products"),Set.of())).isEmpty();
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("search_wardrobe"),Set.of("search_fashion_products"))).isPresent();
    }
    @Test void ordinaryWeatherConversationAndClarificationAreNotForcedToSearch(){
        var normal=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("get_current_weather"),"","WEATHER","WEATHER",Set.of(),List.of(),"UNSPECIFIED","UNSPECIFIED",null,List.of(),false,1);
        assertThat(AgentPlanCapabilityCoverage.check(normal,Set.of("get_current_weather"),Set.of())).isEmpty();
        var clarify=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.CLARIFY,List.of(),"需要哪张照片？","SEARCH_SCOPE","SEARCH_EXTERNAL_CANDIDATES",Set.of(),List.of(),"EXTERNAL_CANDIDATE","UNSPECIFIED",null,List.of(),false,1);
        assertThat(AgentPlanCapabilityCoverage.check(clarify,Set.of(),Set.of())).isEmpty();
    }
    @Test void anOlderRecommendationIntentCannotTurnCurrentTryOnOrPreferenceWritesIntoSearches(){
        for(String action:List.of("TRY_ON","OUTFIT_BOARD","SELECT_OPTION","SAVE_PREFERENCE","FORGET_PREFERENCE")){
            var p=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of(),"","RECOMMEND_OUTFIT",action,Set.of(),List.of(),"EXTERNAL_CANDIDATE","UNSPECIFIED",null,List.of(),false,1);
            assertThat(AgentPlanCapabilityCoverage.check(p,Set.of(),Set.of())).isEmpty();
        }
    }
    @Test void committingAnAlreadyChosenReplacementAndShowingCachedPhotoOptionsDoNotStartNewSearches(){
        var p=plan("EXTERNAL_CANDIDATE","REPLACE_GARMENT",List.of("replace_selected_outfit_garment"),List.of(),List.of());
        assertThat(AgentPlanCapabilityCoverage.check(p,Set.of("replace_selected_outfit_garment"),Set.of())).isEmpty();
        var cached=plan("TEMPORARY_IMAGE","MORE_OPTIONS",List.of("show_temporary_garment_candidates"),List.of(),List.of());
        assertThat(AgentPlanCapabilityCoverage.check(cached,Set.of("show_temporary_garment_candidates"),Set.of())).isEmpty();
    }
    @Test void compilerRejectsEmptyToolsAndDoesNotAdvertiseUnavailableCapabilities(){
        var compiler=new AgentCapabilityCompiler();var state=new AgentCapabilityCompiler.RequestState(true,false,false,false,false,false,false,false,false,false,Set.of());
        var p=plan("EXTERNAL_CANDIDATE","SEARCH_EXTERNAL_CANDIDATES",List.of(),List.of(),List.of());
        assertThat(compiler.compile(List.of(),p,state).rejectedTools()).containsKey("$plan");
        var wardrobe=plan("PERSONAL_WARDROBE","SEARCH_PERSONAL_WARDROBE",List.of("get_current_weather"),List.of(),List.of());
        var result=compiler.compile(List.of(callback("get_current_weather"),callback("recommend_outfits_from_wardrobe")),wardrobe,state);
        assertThat(result.rejectedTools().get("$plan")).contains("availableCompatible=[]");
        assertThat(result.authorizedTools()).containsExactly("get_current_weather");
    }
    private static ToolCallback callback(String name){
        var c=mock(ToolCallback.class);when(c.getToolDefinition()).thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());return c;
    }
}
