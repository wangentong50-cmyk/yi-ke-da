package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

class QuotedImageCapabilityTest {
    QuotedImageContext.Image quote(){return new QuotedImageContext.Image("RESULT_IMAGE","quoted-image",2,"hash","","source","","user","journey","搭配",List.of(new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,"pants","裤子","BOTTOM","PANTS","WHITE","public","pants",1)),List.of());}
    @Test void verifiedQuoteAddsExplicitSourceToolsWhileUnboundCurrentSelectionToolsStayUnavailable(){
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote())){
            assertThat(QuotedImageContext.permits("resolve_quoted_garments")).isTrue();assertThat(QuotedImageContext.permits("compose_quoted_outfit")).isTrue();assertThat(QuotedImageContext.permits("try_on_quoted_outfit")).isTrue();
            assertThat(QuotedImageContext.permits("search_quoted_companions")).isTrue();
            for(String old:List.of("select_temporary_garment_candidate","compose_temporary_garment_outfit_board","virtual_try_on_selected_outfit","analyze_image_garments"))assertThat(QuotedImageContext.permits(old)).as(old).isFalse();
            assertThat(QuotedImageContext.facts()).contains("compose_quoted_outfit","quoted:0","不代表试穿");
        }
    }
    @Test void foreignJourneyCannotUseQuotedWorkflowTools(){
        try(var owner=RecommendationPreferenceContext.open("user","other","new");var quote=QuotedImageContext.open(quote())){assertThat(QuotedImageContext.scoped()).isFalse();assertThat(QuotedImageContext.permits("compose_quoted_outfit")).isFalse();}
    }
    @Test void newToolsAreNotExposedOnOrdinaryImagesOrWithoutAnOwnedQuote(){
        var callbacks=new ArrayList<ToolCallback>();
        for(var name:List.of("resolve_quoted_garments","compose_quoted_outfit","try_on_quoted_outfit")){
            var cb=mock(ToolCallback.class);when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());callbacks.add(cb);
        }
        var compiler=new AgentCapabilityCompiler();var state=new AgentCapabilityCompiler.RequestState(true,true,true,true,true,true,true,true,true,true,true,Set.of("compose_quoted_outfit","try_on_quoted_outfit"));
        assertThat(compiler.candidates(callbacks,state)).isEmpty();
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote())){assertThat(compiler.candidates(callbacks,state)).hasSize(3);}
    }
    @Test void compilerStillRequiresAnExplicitPaidRouteAndPersonTemplate(){
        var cb=mock(ToolCallback.class);when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder().name("try_on_quoted_outfit").description("try-on").inputSchema("{}").build());
        var state=new AgentCapabilityCompiler.RequestState(true,true,false,true,true,false,true,true,false,false,false,Set.of("try_on_quoted_outfit"));
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("try_on_quoted_outfit"),"","TRY_ON","TRY_ON",Set.of(),List.of(),"EXTERNAL_CANDIDATE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
        try(var owner=RecommendationPreferenceContext.open("user","journey","new");var quote=QuotedImageContext.open(quote())){
            assertThat(new AgentCapabilityCompiler().compile(List.of(cb),plan,state).rejectedTools()).containsEntry("try_on_quoted_outfit","IMAGE_GENERATION_NOT_IN_ROUTE_PLAN");
        }
    }
}
