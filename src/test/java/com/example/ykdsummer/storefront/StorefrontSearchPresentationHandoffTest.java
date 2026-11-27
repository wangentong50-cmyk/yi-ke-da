package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.application.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class StorefrontSearchPresentationHandoffTest {
    @ParameterizedTest @ValueSource(strings={"BLACK","WHITE","RED","BLUE","BROWN","GREEN"})
    void previouslyConfirmedJourneyExclusionCanBeReexpressedInTheGuideQueryWithoutFabricatingEvidence(String color) {
        var previous=new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,"");
        var next=new StorefrontVisualGuideService.Query("TOP","","","","","","",false,false,"",Map.of("COLOR",List.of(color)));
        assertThat(StorefrontVisualGuideService.savedExclusionsSupported(next,previous)).isFalse();
        var c=new ColorConstraint("TOP",color,ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"本次对话上衣不要这个颜色");
        try(var scope=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(c)))) {
            assertThat(StorefrontVisualGuideService.savedExclusionsSupported(next,previous)).isTrue();
            var pants=new StorefrontVisualGuideService.Query("PANTS","","","","","","",false,false,"",Map.of("COLOR",List.of(color)));
            assertThat(StorefrontVisualGuideService.savedExclusionsSupported(pants,previous)).isFalse();
        }
    }
    @ParameterizedTest @ValueSource(strings={"BLUE","LIGHT_BLUE","SKY_BLUE","NAVY"})
    void catalogDeliveryUsesTheVerifiedNewSheetRatherThanThePreviousColor(String color) {
        var old=new VisualRecommendationContext.State(Set.of(),g->false,"",new VisualRecommendationContext.Facts(Map.of("category","JEANS","color","BLACK"),null,false));
        var blue=new ColorConstraint("JEANS","BLUE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,
            ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"蓝色牛仔裤",ColorConstraint.Requirement.PREFERRED,true);
        var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("BOTTOM");when(g.subCategoryCode()).thenReturn("JEANS");
        when(g.colorPrimary()).thenReturn(color);when(g.secondaryColors()).thenReturn(List.of());when(g.attributesJson()).thenReturn("{}");
        var q=new StorefrontVisualGuideService.Query("JEANS","BLUE","","","","","",false,false,"");
        try(var restore=VisualRecommendationContext.open(old);var policy=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(blue)))) {
            assertThat(VisualRecommendationContext.accepts(g)).isFalse();
            StorefrontVisualGuideService.bindSearchPresentation(q,null,Set.of("current-override"),List.of(),new ObjectMapper());
            assertThat(VisualRecommendationContext.accepts(g)).isTrue();
            assertThat(VisualRecommendationContext.facts().query()).containsEntry("color","BLUE");
            assertThat(VisualRecommendationContext.snapshot().overridden()).containsExactly("current-override");
        }
        assertThat(VisualRecommendationContext.active()).isFalse();
    }
}
