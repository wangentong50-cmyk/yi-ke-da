package com.example.ykdsummer.fashion.application;
import com.example.ykdsummer.fashion.domain.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static com.example.ykdsummer.fashion.application.EffectiveColorPolicyTest.*;

class ColorSemanticsV2Test {
    String observed(String color){return "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"precision\":\"SHADE_VERIFIED\",\"secondaryCoverage\":\"COMPLETE\",\"sourceType\":\"ORIGINAL_REGION_PIXELS\",\"colorSpace\":\"sRGB_D65\",\"primaryHex\":\""+FashionColorTaxonomy.hex(color)+"\"}}";}
    ColorConstraint include(ColorConstraint.Requirement requirement){return new ColorConstraint("SHIRT","BURGUNDY",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"酒红色",requirement,true);}
    @Test void preferredNearColorSurvivesEffectiveGuidePolicyButRequiredDoesNot(){
        var dark=garment("TOP","SHIRT","DARK_RED",List.of(),observed("DARK_RED"));
        var preferred=new EffectiveColorPolicy(List.of(include(ColorConstraint.Requirement.PREFERRED)));
        try(var colors=EffectiveColorContext.open(preferred);var guide=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",new VisualRecommendationContext.Facts(Map.of("category","SHIRT","color","BURGUNDY"),null,false)))) {
            assertThat(EffectiveColorContext.accepts(dark)).isTrue();assertThat(VisualRecommendationContext.accepts(dark)).isTrue();
        }
        assertThat(new EffectiveColorPolicy(List.of(include(ColorConstraint.Requirement.REQUIRED))).accepts(dark)).isFalse();
    }
    @Test void fineExclusionRejectsCoarseFamilyEvidenceAndPenalizesVerifiedSiblings(){
        var policy=new EffectiveColorPolicy(List.of(exclude("SHIRT","BURGUNDY",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)));
        assertThat(policy.accepts(garment("TOP","SHIRT","RED",List.of(),COMPLETE))).isFalse();
        var bright=garment("TOP","SHIRT","BRIGHT_RED",List.of(),observed("BRIGHT_RED"));
        assertThat(policy.accepts(bright)).isTrue();assertThat(policy.adjustment(bright)).isNegative();
        assertThat(policy.adjustment(garment("BOTTOM","PANTS","BRIGHT_RED",List.of(),observed("BRIGHT_RED")))).isZero();
    }
    @Test void legacyJsonKeepsStrictRequirement(){
        var legacy=include(ColorConstraint.Requirement.REQUIRED);
        assertThat(legacy.requirement()).isEqualTo(ColorConstraint.Requirement.REQUIRED);
        var raw="{\"category\":\"SHIRT\",\"value\":\"BURGUNDY\",\"operation\":\"INCLUDE\",\"strength\":\"HARD\",\"matchScope\":\"SHADE\",\"coverage\":\"PRIMARY\",\"lifetime\":\"TARGET\",\"evidence\":\"酒红\"}";
        try{assertThat(new com.fasterxml.jackson.databind.ObjectMapper().readValue(raw,ColorConstraint.class).requirement()).isEqualTo(ColorConstraint.Requirement.REQUIRED);}catch(Exception e){throw new AssertionError(e);}
    }
}
