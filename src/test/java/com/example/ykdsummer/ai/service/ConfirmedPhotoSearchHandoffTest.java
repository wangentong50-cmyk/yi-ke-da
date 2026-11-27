package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.storefront.StorefrontSearchSheetStore;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ConfirmedPhotoSearchHandoffTest {
    TemporaryGarmentReferenceStore.Reference reference(){return new TemporaryGarmentReferenceStore.Reference("own-top","photo",1,"top","hash","own top","TOP","BLACK","SOLID",new BigDecimal(".95"),Instant.now());}
    LlmToolRoutePlanner.Plan plan(ColorConstraint.Requirement requirement){
        var color=new ColorConstraint("JEANS","DARK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.TONE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"深色的牛仔裤",requirement,true);
        return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("search_temporary_garment_candidates"),"","SEARCH_TEMPORARY_GARMENT","SEARCH_EXTERNAL_CANDIDATES",Set.of(),
            List.of(new LlmToolRoutePlanner.Reference("TEMPORARY_GARMENT","own-top","photo",1)),"TEMPORARY_IMAGE","BOTTOM",
            new LlmToolRoutePlanner.Constraints("JEANS",Set.of("牛仔裤"),Set.of(),List.of(color),List.of(new FashionGarmentRequirement("BOTTOM","JEANS","牛仔裤",List.of()))),List.of(),false,.95);
    }
    @Test void confirmedPhotoKeepsItsAnchorButStillVerifiesTheActualSearchConditions(){
        var gateway=mock(SpringAiChatCompletionsGateway.class,CALLS_REAL_METHODS);var verifier=mock(FashionSearchPlanVerifier.class);var sheets=mock(StorefrontSearchSheetStore.class);
        ReflectionTestUtils.setField(gateway,"searchVerifier",verifier);ReflectionTestUtils.setField(gateway,"searchSheets",sheets);
        var plan=plan(ColorConstraint.Requirement.PREFERRED);String raw="保留我照片里的上衣，搭配深色的牛仔裤";
        var previous=Map.<String,Object>of("category","BOTTOM");var checked=new FashionSearchPlanVerifier.Verification("REFINE",Set.of("garments","colors"),Set.of());
        when(verifier.verify(raw,plan,previous)).thenReturn(checked);
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM");
                var facts=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(previous,null,false)))){
            assertThat(ReflectionTestUtils.<FashionSearchPlanVerifier.Verification>invokeMethod(gateway,"searchVerification",plan,raw)).isEqualTo(checked);
            assertThat(ConfirmedPhotoMatchContext.problem(plan)).isEmpty();assertThat(ConfirmedPhotoMatchContext.current().reference().id()).isEqualTo("own-top");
        }
        verify(verifier).verify(raw,plan,previous);verify(sheets).rememberDraft(plan,raw);
    }
    @Test void confirmedPhotoCannotBypassCodeRejectionOfAnUnrequestedStrictColorUpgrade(){
        var gateway=mock(SpringAiChatCompletionsGateway.class,CALLS_REAL_METHODS);var verifier=mock(FashionSearchPlanVerifier.class);ReflectionTestUtils.setField(gateway,"searchVerifier",verifier);
        var plan=plan(ColorConstraint.Requirement.REQUIRED);String raw="深色的牛仔裤";
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var photo=ConfirmedPhotoMatchContext.open("user",reference(),"BOTTOM")){
            String problem=ReflectionTestUtils.invokeMethod(gateway,"colorPlanProblem",plan,raw);
            assertThat(problem).contains("PREFERRED","REQUIRED");assertThat(ConfirmedPhotoMatchContext.current().reference().id()).isEqualTo("own-top");
        }
        verifyNoInteractions(verifier);
    }
}
