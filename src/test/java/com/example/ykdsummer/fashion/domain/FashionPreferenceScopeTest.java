package com.example.ykdsummer.fashion.domain;
import static org.assertj.core.api.Assertions.*;
import org.junit.jupiter.api.Test;
class FashionPreferenceScopeTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"TOP,T_SHIRT", "TOP,SHIRT", "TOP,POLO_SHIRT", "TOP,KNITWEAR",
            "BOTTOM,JEANS", "BOTTOM,CARGO_PANTS", "OUTERWEAR,JACKET", "ONE_PIECE,DRESS"})
    void parentScopeFollowsStoredCategoryWithoutExpandingToOtherParents(String parent,String subtype) {
        assertThat(FashionPreferenceScope.key("CATEGORY",parent)).isEqualTo(parent);
        assertThat(FashionPreferenceScope.applies("CATEGORY",parent,parent,subtype)).isTrue();
        String other="TOP".equals(parent)?"OUTERWEAR":"TOP";
        assertThat(FashionPreferenceScope.applies("CATEGORY",parent,other,"OTHER_TOP")).isFalse();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"", "ALL", "UNKNOWN", "UNKNOWN_TOP", "MADE_UP_CATEGORY", "上衣"})
    void invalidCategoryNeverBecomesAnImplicitGlobalPreference(String value) {
        assertThatIllegalArgumentException().isThrownBy(()->FashionPreferenceScope.key("CATEGORY",value));
    }
    @Test void explicitQueryOverlapWorksBothDirectionsButDoesNotCrossStoredParents() {
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","TOP","SHIRT")).isTrue();
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","POLO","TOP")).isTrue();
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","ONE_PIECE","DRESS")).isTrue();
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","TOP","OUTERWEAR")).isFalse();
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","TOP","JEANS")).isFalse();
        assertThat(FashionPreferenceScope.overlaps("CATEGORY","POLO","T_SHIRT")).isFalse();
        assertThat(FashionPreferenceScope.overlaps("UNSCOPED_LEGACY","","SHIRT")).isFalse();
    }
    @Test void categoryFeedbackDoesNotAffectAnotherCategoryAndAliasIsCanonical(){
        assertThat(FashionPreferenceScope.applies("CATEGORY","JACKET","TOP","T_SHIRT")).isFalse();
        assertThat(FashionPreferenceScope.applies("CATEGORY","JACKET","OUTERWEAR","JACKET")).isTrue();
        assertThat(FashionPreferenceScope.applies("CATEGORY","POLO","TOP","POLO_SHIRT")).isTrue();
        assertThat(FashionPreferenceScope.applies("UNSCOPED_LEGACY","","TOP","T_SHIRT")).isFalse();
        assertThat(FashionPreferenceScope.applies("EXPLICIT_GLOBAL","","TOP","T_SHIRT")).isTrue();
    }
    @Test void relativeFitDoesNotMeanOneFixedTargetOrUnknown(){
        assertThat(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.directionMatches("RELAXED","CLOSER_LOOSE")).isTrue();
        assertThat(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.directionMatches("REGULAR","CLOSER_LOOSE")).isTrue();
        assertThat(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.directionMatches("LOOSE","CLOSER_LOOSE")).isFalse();
        assertThat(com.example.ykdsummer.fashion.application.FashionRecommendationPreferences.directionMatches("UNKNOWN","CLOSER_LOOSE")).isFalse();
    }
    @Test void nestedSameJourneyRetainsRequestAndOtherJourneyDoesNot(){
        try(var a=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("a","j","request")){
            try(var b=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("a","j")){
                assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current().requestId()).isEqualTo("request");
            }
            try(var c=com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.open("a","other")){
                assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current().requestId()).isEmpty();
            }
        }
        assertThat(com.example.ykdsummer.fashion.application.RecommendationPreferenceContext.current()).isNull();
    }
}
