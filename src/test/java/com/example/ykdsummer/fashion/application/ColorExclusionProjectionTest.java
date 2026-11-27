package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import com.example.ykdsummer.storefront.StorefrontVisualGuideService;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class ColorExclusionProjectionTest {
    static EffectiveColorPolicy primary(String category,String color){return new EffectiveColorPolicy(List.of(new ColorConstraint(category,color,
        ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,
        ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"主色不要"+color)));}
    static Map<String,Object> query(String category,String color){return Map.of("category",category,"excluded",Map.of("COLOR",List.of(color)));}
    @Test void bottomPrimaryRuleCoversThePersistedPantsQueryWithoutAddingASignificantColorRule(){
        var policy=primary("BOTTOM","BLACK");
        try(var colors=EffectiveColorContext.open(policy);var visual=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",
            new VisualRecommendationContext.Facts(query("PANTS","BLACK"),null,false)))){
            assertThat(EffectiveColorContext.effective().constraints()).containsExactlyElementsOf(policy.constraints());
        }
    }
    @ParameterizedTest @ValueSource(strings={"BOTTOM","PANTS"})
    void realNegativeCandidateSearchRetainsNonBlackPrimaryWithBlackAccentsAndRejectsBlackPrimary(String scope){
        var references=mock(FashionReferenceService.class);var semantic=mock(FashionReferenceSemanticSearchService.class);
        ObjectProvider<FashionReferenceSemanticSearchService> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(semantic);
        var white=PrimaryColorPreferencePolicyTest.garment(201,"WHITE",List.of("BLACK"),"{}");
        var black=PrimaryColorPreferencePolicyTest.garment(202,"BLACK",List.of(),"{}");var matches=new ArrayList<SemanticReferenceGarmentMatch>();
        for(var garment:List.of(white,black)){
            when(garment.categoryCode()).thenReturn("BOTTOM");when(garment.subCategoryCode()).thenReturn("JEANS");
            long id=garment.referenceLookId();var look=mock(FashionReferenceLook.class);when(look.id()).thenReturn(id);
            when(look.referenceCode()).thenReturn("look-"+id);when(look.garments()).thenReturn(List.of(garment));
            matches.add(new SemanticReferenceGarmentMatch(look,garment,.9));
        }
        when(semantic.searchQualifiedGarments(anyString(),any(),anyInt())).thenReturn(new FashionReferenceSemanticSearchService.GarmentSearchResult(matches,matches,2,true));
        try(var colors=EffectiveColorContext.open(primary(scope,"BLACK"));var visual=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),g->true,"",
            new VisualRecommendationContext.Facts(query("PANTS","BLACK"),null,false)))){
            var result=new FashionDatasetCandidateService(references,provider).searchForStyling(new FashionProductSearch("","BOTTOM","",null,null,null,null,null,null,6,
                new FashionSearchExclusions(Set.of(),Set.of("BLACK"),Set.of())),"用本人的上衣搭配非黑色裤子",List.of(),Set.of());
            assertThat(result.candidates()).extracting(FashionExternalCandidate::colorPrimary).containsExactly("WHITE");
        }
    }
    @ParameterizedTest @CsvSource({"BOTTOM,PANTS,JEANS,BLACK,WHITE","TOP,T_SHIRT,T_SHIRT,BLUE,WHITE","OUTERWEAR,JACKET,JACKET,RED,BEIGE"})
    void guideAndPhotoTargetUseTheTypedPrimaryScopeWithoutRecheckingSecondary(String parent,String target,String sub,String excluded,String actual){
        var policy=primary(parent,excluded);var facts=query(target,excluded);
        var garment=PrimaryColorPreferencePolicyTest.garment(301,actual,List.of(excluded),"{}");
        when(garment.categoryCode()).thenReturn(parent);when(garment.subCategoryCode()).thenReturn(sub);
        var q=new StorefrontVisualGuideService.Query(target,"","","","","","",false,false,"",Map.of("COLOR",List.of(excluded)));
        try(var colors=EffectiveColorContext.open(policy)){
            assertThat(EffectiveColorPolicy.fromQuery(facts).constraints()).isEmpty();
            assertThat(new VisualTargetConditions(policy.projectLegacyQuery(facts)).accepts(garment)).isTrue();
            assertThat(ReflectionTestUtils.<Boolean>invokeMethod(StorefrontVisualGuideService.class,"exact",q,garment)).isTrue();
            assertThat(ReflectionTestUtils.<Boolean>invokeMethod(StorefrontVisualGuideService.class,"colorEvidenceAccepts",q,garment,List.of(),Set.of())).isTrue();
            when(garment.colorPrimary()).thenReturn(excluded);
            assertThat(ReflectionTestUtils.<Boolean>invokeMethod(StorefrontVisualGuideService.class,"exact",q,garment)).isFalse();
            assertThat(EffectiveColorContext.current().hash()).isEqualTo(policy.hash());
            assertThat(facts).containsEntry("excluded",Map.of("COLOR",List.of(excluded)));
        }
    }
    @Test void explicitSignificantExclusionStillFailsClosedAndOtherSlotsAreNotDelegated(){
        var base=primary("BOTTOM","BLACK").constraints().getFirst();
        var significant=new ColorConstraint(base.category(),base.value(),base.operation(),base.strength(),base.matchScope(),ColorConstraint.Coverage.SIGNIFICANT_COLORS,base.lifetime(),base.evidence());
        var policy=new EffectiveColorPolicy(List.of(significant));var garment=PrimaryColorPreferencePolicyTest.garment(401,"WHITE",List.of("BLACK"),"{}");
        when(garment.categoryCode()).thenReturn("BOTTOM");when(garment.subCategoryCode()).thenReturn("JEANS");
        var q=new StorefrontVisualGuideService.Query("PANTS","","","","","","",false,false,"",Map.of("COLOR",List.of("BLACK")));
        try(var colors=EffectiveColorContext.open(policy)){
            assertThat(EffectiveColorPolicy.fromQuery(query("PANTS","BLACK")).constraints()).isEmpty();
            assertThat(ReflectionTestUtils.<Boolean>invokeMethod(StorefrontVisualGuideService.class,"exact",q,garment)).isFalse();
            assertThat(policy.coversLegacyExclusion("TOP","BLACK")).isFalse();assertThat(policy.coversLegacyExclusion("","BLACK")).isFalse();
            assertThat(EffectiveColorPolicy.fromQuery(query("TOP","BLACK")).constraints()).singleElement()
                .extracting(ColorConstraint::coverage).isEqualTo(ColorConstraint.Coverage.SIGNIFICANT_COLORS);
        }
        try(var colors=EffectiveColorContext.open(EffectiveColorPolicy.empty())){
            assertThat(EffectiveColorPolicy.fromQuery(query("PANTS","BLACK")).constraints()).singleElement()
                .extracting(ColorConstraint::coverage).isEqualTo(ColorConstraint.Coverage.SIGNIFICANT_COLORS);
        }
    }
}
