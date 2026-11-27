package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CatalogFamilyColorEvidenceTest {
    String evidence(String color){return "{\"colors\":{\"primaryCode\":\""+color+"\",\"estimatedHex\":\"#888888\"},\"confidence\":{\"color\":0.92},\"uncertainFields\":[]}";}
    ColorConstraint condition(String color,ColorConstraint.MatchScope scope){return new ColorConstraint("PANTS",color,ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,scope,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"必须符合这个颜色",ColorConstraint.Requirement.REQUIRED,true);}
    FashionReferenceGarment garment(String color,String attrs){var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("BOTTOM");when(g.subCategoryCode()).thenReturn("TROUSERS");when(g.colorPrimary()).thenReturn(color);when(g.attributesJson()).thenReturn(attrs);when(g.secondaryColors()).thenReturn(List.of());return g;}

    @ParameterizedTest @CsvSource({"GRAY,CHARCOAL","BROWN,DARK_BROWN","BLUE,NAVY","RED,BURGUNDY","WHITE,OFF_WHITE","GREEN,OLIVE","YELLOW,MUSTARD","PINK,LIGHT_PINK","PURPLE,DARK_PURPLE","BLACK,BLACK","ORANGE,CORAL"})
    void requiredBroadFamiliesUseReliableCatalogPrimaryWithoutInventingAReview(String family,String shade){
        assertThat(condition(family,ColorConstraint.MatchScope.FAMILY).evaluate(garment(shade,evidence(shade))).verdict()).isEqualTo(ColorConstraint.Verdict.PASS);
    }
    @Test void grayOrBrownIsStillAHardAlternativeNotAnyColor(){
        var gray=condition("GRAY",ColorConstraint.MatchScope.FAMILY);var brown=condition("BROWN",ColorConstraint.MatchScope.FAMILY);
        var a=new ColorConstraint(gray.category(),gray.value(),gray.operation(),gray.strength(),gray.matchScope(),gray.coverage(),gray.lifetime(),gray.evidence(),gray.requirement(),true,List.of(),"","pantsColor");
        var b=new ColorConstraint(brown.category(),brown.value(),brown.operation(),brown.strength(),brown.matchScope(),brown.coverage(),brown.lifetime(),brown.evidence(),brown.requirement(),true,List.of(),"","pantsColor");
        var policy=new EffectiveColorPolicy(List.of(a,b));
        for(String value:List.of("GRAY","DARK_GRAY","BROWN","CAMEL"))assertThat(policy.accepts(garment(value,evidence(value)))).as(value).isTrue();
        assertThat(policy.accepts(garment("BLUE",evidence("BLUE")))).isFalse();
    }
    @Test void unknownBareLowConfidenceContradictoryOrUncertainLabelsDoNotPass(){
        var c=condition("GRAY",ColorConstraint.MatchScope.FAMILY);
        for(String attrs:List.of("{}","broken",evidence("GRAY").replace("0.92","0.84"),evidence("BLUE"),evidence("GRAY").replace("[]","[\"colors.primaryCode\"]"),"{\"colors\":{\"primaryCode\":\"GRAY\"},\"confidence\":{\"color\":0.99}}"))
            assertThat(c.evaluate(garment("GRAY",attrs)).verdict()).as(attrs).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
        assertThat(FashionColorPolicy.catalogPrimaryEvidenceUsable("UNKNOWN",evidence("GRAY"))).isFalse();
    }
    @ParameterizedTest @CsvSource({"PENDING","CONFLICT","REJECTED"})
    void explicitNewReviewsCannotBeBypassedByLegacyLabels(String status){
        String attrs=evidence("GRAY").replaceFirst("\\{","{\"colorProfile\":{\"status\":\""+status+"\"},");
        assertThat(condition("GRAY",ColorConstraint.MatchScope.FAMILY).evaluate(garment("GRAY",attrs)).verdict()).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
    }
    @Test void preciseShadesStillRequireTheirStrongerEvidence(){
        assertThat(condition("CHARCOAL",ColorConstraint.MatchScope.SHADE).evaluate(garment("CHARCOAL",evidence("CHARCOAL"))).verdict()).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
        String reviewed="{\"colorProfile\":{\"status\":\"ACCEPTED\",\"precision\":\"SHADE_VERIFIED\"}}";
        assertThat(condition("CHARCOAL",ColorConstraint.MatchScope.SHADE).evaluate(garment("CHARCOAL",reviewed)).verdict()).isEqualTo(ColorConstraint.Verdict.PASS);
    }
    @Test void emptyExplanationDistinguishesMissingEvidenceFromAnActualWrongColor(){
        var policy=new EffectiveColorPolicy(List.of(condition("GRAY",ColorConstraint.MatchScope.FAMILY)));
        try(var diagnostics=SearchFilterDiagnostics.open()){
            SearchFilterDiagnostics.colorRejected(policy,garment("BLUE",evidence("BLUE")));
            assertThat(SearchFilterDiagnostics.emptyColorExplanation()).isEmpty();
            SearchFilterDiagnostics.colorRejected(policy,garment("GRAY","{}"));
            assertThat(SearchFilterDiagnostics.emptyColorExplanation()).contains("颜色尚未核实");
        }
    }
    @Test void requiredToneUsesCatalogEvidenceButNotUnknownColors(){
        var dark=condition("DARK",ColorConstraint.MatchScope.TONE);
        assertThat(dark.evaluate(garment("NAVY",evidence("NAVY"))).verdict()).isEqualTo(ColorConstraint.Verdict.PASS);
        assertThat(dark.evaluate(garment("WHITE",evidence("WHITE"))).verdict()).isEqualTo(ColorConstraint.Verdict.REJECT);
    }
}
