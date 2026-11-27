package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RetainedGarmentCapabilityTest {
    final FashionExternalCandidate top=new FashionExternalCandidate("DATASET-top-1","brown shirt","TOP","SHIRT","UNISEX","BROWN",List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look",1,1,.8,"brown-image",1,"image/png","","sha");
    @Test void exactSelectedReferencesAreOwnedOnlyWithinTheSameRequest(){
        var ref=new LlmToolRoutePlanner.Reference("EXTERNAL_CANDIDATE",top.candidateCode(),top.imageAssetId(),1);
        var plan=new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("compose_retained_outfit"),"","OUTFIT_BOARD","OUTFIT_BOARD",Set.of(),List.of(ref),"EXTERNAL_CANDIDATE","OUTFIT",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var retained=RetainedGarmentContext.open("user","journey","request",List.of(top))){
            assertThat(AgentRoutePlanValidator.referencesValid(plan,"user",null,null,null,null,null)).isTrue();
            assertThat(AgentRoutePlanValidator.referencesValid(plan,"other",null,null,null,null,null)).isFalse();
            assertThat(RetainedGarmentContext.matches("user",new LlmToolRoutePlanner.Reference("EXTERNAL_CANDIDATE",top.candidateCode(),top.imageAssetId(),2))).isFalse();
            try(var other=RecommendationPreferenceContext.open("user","journey","other")){assertThat(RetainedGarmentContext.available()).isFalse();}
            assertThat(RetainedGarmentContext.available()).isTrue();
        }
        assertThat(RetainedGarmentContext.current()).isNull();
    }
    @Test void toolsRequireOwnedHistoryAndCannotOperateOnAnUnrelatedQuotedImage(){
        var callbacks=new ArrayList<ToolCallback>();for(String name:List.of("list_retained_garments","compose_retained_outfit")){
            var cb=mock(ToolCallback.class);when(cb.getToolDefinition()).thenReturn(ToolDefinition.builder().name(name).description(name).inputSchema("{}").build());callbacks.add(cb);
        }
        var state=new AgentCapabilityCompiler.RequestState(true,true,true,true,true,true,true,true,true,true,true,Set.of());
        var compiler=new AgentCapabilityCompiler();assertThat(compiler.candidates(callbacks,state)).isEmpty();
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var retained=RetainedGarmentContext.open("user","journey","request",List.of(top))){
            assertThat(compiler.candidates(callbacks,state)).hasSize(2);
            try(var quote=QuotedImageContext.open(new QuotedImageContext.Image("RESULT_IMAGE","result",1,"sha","","old",""))){assertThat(compiler.candidates(callbacks,state)).isEmpty();assertThat(QuotedImageContext.permits("compose_retained_outfit")).isFalse();}
        }
    }
}
