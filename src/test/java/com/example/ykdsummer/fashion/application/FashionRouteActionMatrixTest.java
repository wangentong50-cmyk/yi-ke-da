package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.Stream;
import static org.assertj.core.api.Assertions.*;

class FashionRouteActionMatrixTest {
    @Test void channelDefaultIsOnlySuppliedForTheTrustedStorefrontScope() {
        assertThat(FashionRoutePlanSemantics.channelInstructions()).isEmpty();
        try(var scope=RecommendationPreferenceContext.open("storefront:guest:test","j","r")){
            assertThat(FashionRoutePlanSemantics.channelInstructions()).contains("EXTERNAL_CANDIDATE","不追问");
        }
        try(var scope=RecommendationPreferenceContext.open("wechat:user","j","r")){
            assertThat(FashionRoutePlanSemantics.channelInstructions()).isEmpty();
        }
    }
    @TestFactory Stream<DynamicTest> sourceDecisionToolAndActionAreCheckedTogether() {
        var cases=new ArrayList<DynamicTest>();
        for(String action:List.of("SEARCH_EXTERNAL_CANDIDATES","CONFIRM_EXTERNAL_SEARCH","MORE_OPTIONS","REPLACE_GARMENT","REFINE_RECOMMENDATION","TRY_ON","SAVE_PREFERENCE","UNKNOWN",""))
            for(String source:List.of("EXTERNAL_CANDIDATE","PERSONAL_WARDROBE","TEMPORARY_IMAGE","CROSS_SOURCE","UNSPECIFIED"))
                for(Decision decision:Decision.values())
                    for(var tools:List.of(List.of("find_external_outfits"),List.of("search_fashion_products"),List.of("virtual_try_on_selected_outfit"),List.<String>of())) {
                        cases.add(DynamicTest.dynamicTest(action+"/"+source+"/"+decision+"/"+tools,()->{
                            var plan=new Plan(decision,tools,"","CONFIRM_EXTERNAL_SEARCH",action,Set.of(),List.of(),source,"UNSPECIFIED",Constraints.empty(),List.of(),false,.9);
                            boolean expected=decision==Decision.ROUTE&&source.equals("EXTERNAL_CANDIDATE")&&tools.contains("find_external_outfits")&&FashionRoutePlanSemantics.EXTERNAL_SEARCH_ACTIONS.contains(action);
                            assertThat(FashionRoutePlanSemantics.externalSearch(plan)).isEqualTo(expected);
                        }));
                    }
        return cases.stream();
    }
}
