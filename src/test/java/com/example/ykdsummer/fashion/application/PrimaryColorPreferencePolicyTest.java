package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.fashion.domain.*;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;

class PrimaryColorPreferencePolicyTest {
    static FashionUserPreference preference(String color,String source) {
        return new FashionUserPreference(1,"COLOR",color,"NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,source,"",null,null,"CATEGORY","TOP",1);
    }
    static FashionReferenceGarment garment(long id,String primary,List<String> secondary,String attrs) {
        var g=mock(FashionReferenceGarment.class);
        when(g.referenceLookId()).thenReturn(id);when(g.itemIndex()).thenReturn(1);when(g.displayName()).thenReturn(primary+" shirt");
        when(g.categoryCode()).thenReturn("TOP");when(g.subCategoryCode()).thenReturn("T_SHIRT");
        when(g.colorPrimary()).thenReturn(primary);when(g.secondaryColors()).thenReturn(secondary);when(g.attributesJson()).thenReturn(attrs);
        when(g.targetGender()).thenReturn("UNISEX");when(g.fitCode()).thenReturn("REGULAR");when(g.patternCode()).thenReturn("SOLID");
        when(g.cutoutAssetId()).thenReturn("asset-"+id);when(g.cutoutAssetVersion()).thenReturn(1);
        when(g.cutoutAssetMediaType()).thenReturn("image/png");when(g.cutoutSha256()).thenReturn(String.format("%064x",id));
        return g;
    }
    static FashionExternalCandidate candidate(String primary,List<String> secondary) {
        return new FashionExternalCandidate("c","shirt","TOP","T_SHIRT","UNISEX",primary,secondary,List.of(),List.of(),List.of(),
                "REGULAR","SOLID",0,"look",1,1,1,"asset",1,"image/png","","hash");
    }
    @ParameterizedTest @CsvSource({"BLACK,WHITE", "BLUE,WHITE", "RED,GRAY", "GREEN,BEIGE", "BURGUNDY,BLUE"})
    void secondaryAndUnrecordedAccentsDoNotMatchAPersonalPrimaryExclusion(String excluded,String primary) {
        var p=preference(excluded,"USER_DECLARED");
        var g=garment(1,primary,List.of(excluded),"{\"colorProfile\":{\"status\":\"ACCEPTED\",\"extraSignificantColors\":[\""+excluded+"\"]}}");
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(g,false,List.of(p),Set.of())).isTrue();
        assertThat(FashionVisualFeatures.matches(g,p)).isFalse();
        assertThat(FashionRecommendationPreferences.matches(candidate(primary,List.of(excluded)),p)).isFalse();
        assertThat(FashionRecommendationPreferences.adjustment(candidate(primary,List.of(excluded)),List.of(p))).isZero();
    }
    @ParameterizedTest @CsvSource({"BLACK,BLACK", "BLUE,NAVY", "RED,BURGUNDY", "GREEN,MINT_GREEN"})
    void excludedPrimaryMatchesAcrossEveryColorFamily(String excluded,String primary) {
        var p=preference(excluded,"USER_DECLARED");
        assertThat(FashionVisualFeatures.matches(garment(1,primary,List.of(),"{}"),p)).isTrue();
        assertThat(FashionRecommendationPreferences.matches(candidate(primary,List.of()),p)).isTrue();
    }
    @Test void knownPrimaryWithoutSecondaryCoverageIsUsableButUnknownOrConflictIsNot() {
        var prefs=List.of(preference("BLACK","USER_DECLARED"));
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"WHITE",List.of(),"{}"),false,prefs,Set.of())).isTrue();
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"GRAY",List.of(),"{}"),false,prefs,Set.of())).isTrue();
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"UNKNOWN",List.of(),"{}"),false,prefs,Set.of())).isFalse();
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"BLACK_WHITE",List.of(),"{}"),false,prefs,Set.of())).isFalse();
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"WHITE",List.of(),"{\"colorProfile\":{\"status\":\"CONFLICT\"}}"),false,prefs,Set.of())).isFalse();
    }
    @Test void explicitSignificantColorExclusionStillRequiresSecondaryEvidenceAndRejectsBlackPrints() {
        var p=preference("BLACK","USER_DECLARED");
        var legacy=garment(1,"WHITE",List.of(),"{}");
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(legacy,true,List.of(p),Set.of())).isFalse();
        var whiteWithBlack=garment(1,"WHITE",List.of("BLACK"),"{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}");
        var explicit=new ColorConstraint("TOP","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,
            ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.SIGNIFICANT_COLORS,ColorConstraint.Lifetime.TARGET,"不能有黑色图案");
        assertThat(explicit.evaluate(whiteWithBlack).verdict()).isEqualTo(ColorConstraint.Verdict.REJECT);
        assertThat(FashionVisualFeatures.matches(whiteWithBlack,p)).isFalse();
    }
    @Test void softPreferenceOnlyPenalizesThePrimaryAndParentScopeDoesNotLeak() {
        var soft=preference("BLACK","USER_DECLARED_SOFT");
        assertThat(FashionRecommendationPreferences.adjustment(candidate("WHITE",List.of("BLACK")),List.of(soft))).isZero();
        assertThat(FashionRecommendationPreferences.adjustment(candidate("BLACK",List.of()),List.of(soft))).isNegative();
        var bottom=garment(1,"BLACK",List.of(),"{}");when(bottom.categoryCode()).thenReturn("BOTTOM");when(bottom.subCategoryCode()).thenReturn("JEANS");
        assertThat(FashionVisualFeatures.matches(bottom,soft)).isFalse();
    }
    @Test void finePrimaryUncertaintyCannotBeFixedByIgnoringItsEvidence() {
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(garment(1,"RED",List.of(),
            "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"precision\":\"FAMILY_ONLY\"}}"),false,
            List.of(preference("BURGUNDY","USER_DECLARED")),Set.of())).isFalse();
    }
    @Test void realCandidateSearchRetainsLegacyWhiteWithBlackSecondaryAndFiltersBlackPrimary() {
        var references=mock(FashionReferenceService.class);var semantic=mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(semantic);
        var matches=new ArrayList<SemanticReferenceGarmentMatch>();
        var white=garment(101,"WHITE",List.of("BLACK"),"{}");var black=garment(102,"BLACK",List.of(),"{}");
        for(var g:List.of(white,black)) {
            long id=g.referenceLookId();
            var look=mock(FashionReferenceLook.class);when(look.id()).thenReturn(id);
            when(look.referenceCode()).thenReturn("look-"+id);when(look.garments()).thenReturn(List.of(g));
            matches.add(new SemanticReferenceGarmentMatch(look,g,.9));
        }
        when(semantic.searchQualifiedGarments(anyString(),any(),anyInt())).thenReturn(
            new FashionReferenceSemanticSearchService.GarmentSearchResult(matches,matches,2,true));
        try(var color=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(primaryExclusion())))) {
        var result=new FashionDatasetCandidateService(references,provider).searchForStyling(
            new FashionProductSearch(null,"TOP",null,null,null,null,null,null,4),"找上衣",List.of(preference("BLACK","USER_DECLARED")),Set.of());
        assertThat(result.candidates()).extracting(FashionExternalCandidate::colorPrimary).containsExactly("WHITE");
        assertThat(result.candidates().getFirst().secondaryColors()).contains("BLACK");
        }
    }
    private static ColorConstraint primaryExclusion() {
        return new ColorConstraint("TOP","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,
            ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"主色不要黑色");
    }
    @Test void aPlannedPrimaryConstraintAgreesWithTheSavedPreferenceEvenOnLegacyRows() {
        var c=primaryExclusion();
        assertThat(c.evaluate(garment(1,"WHITE",List.of("BLACK"),"{}")).verdict()).isEqualTo(ColorConstraint.Verdict.PASS);
        assertThat(c.evaluate(garment(1,"BLACK",List.of(),"{}")).verdict()).isEqualTo(ColorConstraint.Verdict.REJECT);
        assertThat(c.evaluate(garment(1,"UNKNOWN",List.of(),"{}")).verdict()).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
        assertThat(c.evaluate(garment(1,"WHITE",List.of(),"{\"colorProfile\":{\"status\":\"CONFLICT\"}}")).verdict()).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
    }
    @Test void wardrobeOutfitScoringAlsoIgnoresSecondaryBlack() {
        var white=mock(WardrobeItem.class);when(white.parentCategoryCode()).thenReturn("TOP");when(white.categoryCode()).thenReturn("T_SHIRT");
        when(white.colorPrimary()).thenReturn("WHITE");when(white.secondaryColors()).thenReturn(List.of("BLACK"));
        Double score=org.springframework.test.util.ReflectionTestUtils.invokeMethod(OutfitRecommendationEngine.class,
            "preferenceMatch",List.of(white),List.of(preference("BLACK","USER_DECLARED")));
        assertThat(score).isEqualTo(1d);
    }
}
