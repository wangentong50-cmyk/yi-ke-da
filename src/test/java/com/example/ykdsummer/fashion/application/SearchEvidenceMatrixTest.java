package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner.*;
import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;

class SearchEvidenceMatrixTest {
    static Plan plan(List<FashionGarmentRequirement> slots,List<ColorConstraint> colors) {
        return new Plan(Decision.ROUTE,List.of("find_external_outfits"),"","OUTFIT_RECOMMENDATION","SEARCH_EXTERNAL_CANDIDATES",
                Set.of(),List.of(),"EXTERNAL_CANDIDATE","UNSPECIFIED",new Constraints("",Set.of(),Set.of(),colors,slots),List.of(),false,.9);
    }
    static SearchEvidenceContext.Source source(Plan plan,String text) {
        return new SearchEvidenceContext.Source("storefront:test","journey-a","original-request",text,plan,System.currentTimeMillis());
    }
    @TestFactory Stream<DynamicTest> inheritedSlotAndColorCombinations() {
        var tests=new ArrayList<DynamicTest>();
        for(String upper:List.of("SHIRT","POLO","T_SHIRT","SWEATER"))
            for(String lower:List.of("PANTS","JEANS","CARGO_PANTS","SHORTS"))
                for(String color:List.of("BLACK","WHITE","RED","BLUE","GRAY","BROWN"))
                    for(var operation:List.of(ColorConstraint.Operation.INCLUDE,ColorConstraint.Operation.EXCLUDE))
                        for(var lifetime:ColorConstraint.Lifetime.values()) {
                            String name=upper+"/"+lower+"/"+color+"/"+operation+"/"+lifetime;
                            tests.add(DynamicTest.dynamicTest(name,()->{
                                var slots=List.of(new FashionGarmentRequirement("TOP",upper,"上衣",List.of()),new FashionGarmentRequirement("BOTTOM",lower,"裤子",List.of()));
                                var c=new ColorConstraint("TOP",color,operation,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,
                                        ColorConstraint.Coverage.PRIMARY,lifetime,"目标颜色"+color,
                                        operation==ColorConstraint.Operation.INCLUDE?ColorConstraint.Requirement.PREFERRED:ColorConstraint.Requirement.REQUIRED,false);
                                var p=plan(slots,List.of(c));
                                try(var owner=RecommendationPreferenceContext.open("storefront:test","journey-a","continuation");
                                    var evidence=SearchEvidenceContext.open(source(p,"上衣、裤子、目标颜色"+color))) {
                                    assertThat(SearchEvidenceContext.category(slots.getFirst())).isTrue();
                                    assertThat(SearchEvidenceContext.category(slots.getLast())).isTrue();
                                    assertThatCode(()->PlannedColorPolicy.validate("再换一批",List.of(c))).doesNotThrowAnyException();
                                    assertThat(SearchEvidenceContext.inherited(p,"再换一批")).isTrue();
                                    assertThat(SearchEvidenceContext.retainedEvidence(p,"再换一批")).contains("上衣","裤子","目标颜色"+color);
                                    var different=new FashionGarmentRequirement("TOP",upper.equals("SHIRT")?"POLO":"SHIRT","上衣",List.of());
                                    assertThat(SearchEvidenceContext.category(different)).isFalse();
                                    try(var other=RecommendationPreferenceContext.open("storefront:other","journey-a","request")) {
                                        assertThat(SearchEvidenceContext.category(slots.getFirst())).isFalse();
                                        assertThatThrownBy(()->PlannedColorPolicy.validate("再换一批",List.of(c))).isInstanceOf(IllegalArgumentException.class);
                                    }
                                    try(var other=RecommendationPreferenceContext.open("storefront:test","journey-b","request")) {
                                        assertThat(SearchEvidenceContext.category(slots.getFirst())).isFalse();
                                    }
                                }
                                assertThat(SearchEvidenceContext.current()).isNull();
                            }));
                        }
        return tests.stream();
    }
    @Test void inheritedAttributesCannotChangeValueStrengthOrTarget() {
        var length=new FashionQueryPredicate(FashionQueryPredicate.Attribute.LENGTH,FashionQueryPredicate.Polarity.INCLUDE,"FULL_LENGTH",FashionQueryPredicate.Strength.HARD,"长裤");
        var slot=new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of(length));
        var p=plan(List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),slot),List.of());
        try(var owner=RecommendationPreferenceContext.open("storefront:test","journey-a","next");var evidence=SearchEvidenceContext.open(source(p,"上衣配长裤，裤子"))) {
            assertThat(SearchEvidenceContext.predicate(slot,length)).isTrue();
            assertThatCode(()->slot.validateEvidence("就要一套",SearchEvidenceContext::category,SearchEvidenceContext::predicate)).doesNotThrowAnyException();
            var shortLength=new FashionQueryPredicate(length.attribute(),length.polarity(),"SHORT",length.strength(),"长裤");
            assertThat(SearchEvidenceContext.predicate(slot,shortLength)).isFalse();
            assertThatThrownBy(()->new FashionGarmentRequirement("BOTTOM","PANTS","裤子",List.of(shortLength)).validateEvidence("就要一套",SearchEvidenceContext::category,SearchEvidenceContext::predicate)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void expiryAndThreadHandoffAreBounded() {
        var p=plan(List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),new FashionGarmentRequirement("BOTTOM","BOTTOM","下装",List.of())),List.of());
        try(var owner=RecommendationPreferenceContext.open("storefront:test","journey-a","next");var evidence=SearchEvidenceContext.open(source(p,"上衣和下装"))) {
            var wrapped=RecommendationPreferenceContext.wrap(()->SearchEvidenceContext.current().request());
            assertThat(java.util.concurrent.CompletableFuture.supplyAsync(wrapped).join()).isEqualTo("original-request");
        }
        var expired=new SearchEvidenceContext.Source("storefront:test","journey-a","old","上衣和下装",p,0);
        try(var owner=RecommendationPreferenceContext.open("storefront:test","journey-a","next");var evidence=SearchEvidenceContext.open(expired)) {
            assertThat(SearchEvidenceContext.current()).isNull();
        }
    }
}
