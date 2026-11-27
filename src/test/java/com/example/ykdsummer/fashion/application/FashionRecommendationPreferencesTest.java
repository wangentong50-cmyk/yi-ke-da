package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.fashion.domain.FashionUserPreference;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class FashionRecommendationPreferencesTest {
    @Test void topPreferenceCoversShirtAndKnitwearButNotBlackTrousersOrJackets() {
        var parent=new FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,
            "USER_DECLARED","",null,null,"CATEGORY","TOP",1);
        for(String sub:List.of("T_SHIRT","POLO","SHIRT","KNITWEAR"))
            assertThat(FashionRecommendationPreferences.matches(candidate("TOP",sub,"BLACK"),parent)).isTrue();
        assertThat(FashionRecommendationPreferences.matches(candidate("BOTTOM","JEANS","BLACK"),parent)).isFalse();
        assertThat(FashionRecommendationPreferences.matches(candidate("OUTERWEAR","JACKET","BLACK"),parent)).isFalse();
        assertThat(FashionRecommendationPreferences.matches(candidate("TOP","SHIRT","WHITE"),parent)).isFalse();
        assertThat(FashionRecommendationPreferences.adjustment(candidate("BOTTOM","JEANS","BLACK"),List.of(parent))).isZero();
        var specific=new FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,
            "USER_DECLARED","",null,null,"CATEGORY","POLO",2);
        assertThat(FashionRecommendationPreferences.matches(candidate("TOP","SHIRT","BLACK"),specific)).isFalse();
    }
    private static com.example.ykdsummer.fashion.domain.FashionExternalCandidate candidate(String parent,String sub,String color) {
        return new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("c",sub,parent,sub,"UNISEX",color,List.of(),
            List.of("CASUAL"),List.of("SPRING"),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");
    }
    @Test void declaredSoftNegativeKeepsTheCandidateAndPenalizesOnlyMatchingCategory() {
        var soft=new FashionUserPreference(1,"COLOR","BLUE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,
            "USER_DECLARED_SOFT","",null,null,"CATEGORY","POLO",1);
        var hard=new FashionUserPreference(1,"COLOR","BLUE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,
            "USER_DECLARED","",null,null,"CATEGORY","POLO",2);
        var polo=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("p","蓝色 POLO","TOP","POLO","UNISEX",
            "BLUE",List.of(),List.of("CASUAL"),List.of("SPRING"),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");
        var shirt=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("s","蓝色衬衫","TOP","SHIRT","UNISEX",
            "BLUE",List.of(),List.of("CASUAL"),List.of("SPRING"),List.of(),"REGULAR","SOLID",0,"look",2,1,.9,"asset",1,"image/png","","hash2");
        assertThat(FashionRecommendationPreferences.isSoftNegative(soft)).isTrue();
        assertThat(FashionRecommendationPreferences.isSoftNegative(hard)).isFalse();
        assertThat(FashionRecommendationPreferences.adjustment(polo,List.of(soft))).isNegative();
        assertThat(FashionRecommendationPreferences.adjustment(shirt,List.of(soft))).isZero();
    }
    @Test void negativeBroadBluePreferenceIncludesNavyButSpecificNavyDoesNotRejectLightBlue(){
        var navy=new com.example.ykdsummer.fashion.domain.FashionExternalCandidate("n","藏蓝裤子","BOTTOM","CASUAL_PANTS","UNISEX","NAVY",List.of(),List.of("CASUAL"),List.of("SPRING"),List.of(),"REGULAR","SOLID",0,"look",1,1,.9,"asset",1,"image/png","","hash");
        var blue=new FashionUserPreference(1,"COLOR","BLUE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"USER","",null,null);
        var specific=new FashionUserPreference(1,"COLOR","LIGHT_BLUE","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"USER","",null,null);
        assertThat(FashionRecommendationPreferences.matches(navy,blue)).isTrue();
        assertThat(FashionRecommendationPreferences.matches(navy,specific)).isFalse();
    }
    @Test void journeyPreferenceOverridesProfileAndScopeDoesNotLeakAcrossUsersOrTurns() {
        var core=mock(FashionCoreService.class);var store=mock(SessionRecommendationFeedback.class);
        ObjectProvider<FashionCoreService> cores=mock(ObjectProvider.class);when(cores.getIfAvailable()).thenReturn(core);
        ObjectProvider<SessionRecommendationFeedback> stores=mock(ObjectProvider.class);when(stores.getIfAvailable()).thenReturn(store);
        when(core.preferences("alice")).thenReturn(List.of(pref("POSITIVE")));when(core.preferences("bob")).thenReturn(List.of());
        when(store.preferences("journey-a","alice")).thenReturn(List.of(pref("NEGATIVE")));
        var service=new FashionRecommendationPreferences(cores,stores);
        try(var scope=RecommendationPreferenceContext.open("alice","journey-a")) {
            assertThat(service.forUser("alice").getFirst().polarity()).isEqualTo("NEGATIVE");
            assertThat(service.forUser("bob")).isEmpty();
        }
        assertThat(service.forUser("alice").getFirst().polarity()).isEqualTo("POSITIVE");
        verify(store,times(1)).preferences("journey-a","alice");
    }
    private static FashionUserPreference pref(String polarity){return new FashionUserPreference(1,"COLOR","BLACK",polarity,BigDecimal.ONE,BigDecimal.ONE,"USER","",null,null);}
}
