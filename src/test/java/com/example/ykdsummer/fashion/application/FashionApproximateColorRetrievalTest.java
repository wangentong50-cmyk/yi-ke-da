package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class FashionApproximateColorRetrievalTest {
    @Test void knownExtraColorsSurviveConversionAndNegativeIntentGate() {
        var refs=mock(FashionReferenceService.class);
        var g=garment(1,"BLUE","COAT",List.of(),"{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\",\"extraSignificantColors\":[\"LIGHT_PINK\"]}}");
        var only=look(1,g);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        var conditions=new VisualTargetConditions(Map.of("category","OUTERWEAR","excluded",Map.of("COLOR",List.of("PINK"))));
        assertThat(conditions.accepts(g)).isFalse();
        var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,1),"蓝色大衣",List.of(),Set.of());
        assertThat(result.candidates()).hasSize(1);assertThat(result.candidates().getFirst().secondaryColors()).contains("LIGHT_PINK");
        assertThat(conditions.accepts(result.candidates().getFirst())).isFalse();
    }
    @Test void scopedHardNegativeNeedsCompleteEvidenceUnlessOverridden() {
        var g=garment(1,"BLUE","COAT",List.of(),"{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"PARTIAL\"}}");
        var explicit=new FashionUserPreference(1,"COLOR","PINK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","COAT",0);
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(g,true,List.of(explicit),Set.of())).isFalse();
        var fineG=garment(2,"PINK","COAT",List.of(),"{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"PARTIAL\"}}");
        var p=new FashionUserPreference(1,"COLOR","DARK_PINK","NEGATIVE",BigDecimal.ONE,BigDecimal.ONE,"MEMBER_CONFIRMED","",null,null,"CATEGORY","COAT",0);
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(fineG,false,List.of(p),Set.of())).isFalse();
        assertThat(FashionRecommendationPolicy.colorEvidenceAccepts(fineG,false,List.of(p),Set.of(VisualRecommendationContext.key(p)))).isTrue();
        var refs=mock(FashionReferenceService.class);var only=look(2,fineG);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        assertThat(service(refs).searchForStyling(new FashionProductSearch("","COAT","PINK",null,null,null,null,null,null,1),"粉色大衣",List.of(p),Set.of()).candidates()).isEmpty();
    }
    @Test void softStyleWishDoesNotBecomeAnExtraHardGateForNearColors() {
        var refs=mock(FashionReferenceService.class);var cyan=garment(1,"CYAN","COAT",List.of(),"{}");
        when(cyan.styleTags()).thenReturn(List.of("CASUAL"));
        var only=look(1,cyan);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
        var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE","COMMUTE",null,null,null,null,null,1),"蓝色大衣",List.of(),Set.of());
        assertThat(result.candidates()).hasSize(1).allMatch(FashionExternalCandidate::approximateColor);
    }
    @Test void expiredSharedBudgetIsReportedAndNeverBecomesAClaimOfNoColorInventory() {
        var refs=mock(FashionReferenceService.class);var cyan=garment(1,"CYAN","COAT",List.of(),"{}");
        var only=look(1,cyan);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        var budget=mock(com.example.ykdsummer.ai.orchestration.AgentExecutionBudget.class);
        when(budget.remainingTimeMillis()).thenReturn(0L);
        try(var scope=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.open(budget)) {
            var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,1),"蓝色大衣",List.of(),Set.of());
            assertThat(result.candidates()).isEmpty();assertThat(result.structuredBudgetLimited()).isTrue();
            verify(refs,times(1)).searchHard(any(),anyInt());verify(refs,never()).garmentImage(anyString(),anyInt());
        }
    }
    @Test void nearCandidatesAreRankedBeforeOnlyNeededImagesAreRead() {
        var refs=mock(FashionReferenceService.class);var looks=new ArrayList<FashionReferenceLook>();
        for(int i=1;i<=30;i++)looks.add(look(i,garment(i,"CYAN","COAT",List.of(),"{}")));
        when(refs.searchHard(any(),anyInt())).thenReturn(looks);
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
        var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,2),"蓝色大衣",List.of(),Set.of());
        assertThat(result.candidates()).hasSize(2).allMatch(FashionExternalCandidate::approximateColor);
        verify(refs,times(2)).garmentImage(anyString(),anyInt());
    }
    @Test void missingImagesStopAtBudgetAndDoNotClaimTheCatalogWasExhausted() {
        var refs=mock(FashionReferenceService.class);var looks=new ArrayList<FashionReferenceLook>();
        for(int i=1;i<=30;i++)looks.add(look(i,garment(i,"CYAN","COAT",List.of(),"{}")));
        when(refs.searchHard(any(),anyInt())).thenReturn(looks);
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.empty());
        var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,1),"蓝色大衣",List.of(),Set.of());
        assertThat(result.candidates()).isEmpty();assertThat(result.structuredBudgetLimited()).isTrue();
        verify(refs,times(20)).garmentImage(anyString(),anyInt());
    }
    @Test void multipleRequiredColorsAreNotSilentlyReplacedByOneApproximateSwatch() {
        var refs=mock(FashionReferenceService.class);var cyan=garment(10,"CYAN","COAT",List.of(),"{}");
        var only=look(10,cyan);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
        var blue=new ColorConstraint("COAT","BLUE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"只要蓝色",ColorConstraint.Requirement.REQUIRED,true);
        var red=new ColorConstraint("COAT","RED",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.SIGNIFICANT_COLORS,ColorConstraint.Lifetime.TARGET,"只要红色",ColorConstraint.Requirement.REQUIRED,true);
        try(var scope=EffectiveColorContext.open(new EffectiveColorPolicy(List.of(blue,red)))) {
            var result=service(refs).searchForStyling(new FashionProductSearch("蓝色和红色的大衣","COAT","BLUE",null,null,null,null,null,null,2),
                "蓝色和红色的大衣",List.of(),Set.of());
            assertThat(result.candidates()).isEmpty();
        }
    }
    private FashionReferenceGarment garment(long id,String color,String sub,List<String> secondary,String attributes) {
        var g=mock(FashionReferenceGarment.class);
        when(g.referenceLookId()).thenReturn(id);when(g.itemIndex()).thenReturn(1);when(g.displayName()).thenReturn(color+" coat");
        when(g.categoryCode()).thenReturn("OUTERWEAR");when(g.subCategoryCode()).thenReturn(sub);when(g.targetGender()).thenReturn("UNISEX");
        when(g.colorPrimary()).thenReturn(color);when(g.secondaryColors()).thenReturn(secondary);if("{}".equals(attributes))attributes="{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\",\"sourceType\":\"ORIGINAL_REGION_PIXELS\",\"colorSpace\":\"sRGB_D65\",\"primaryHex\":\""+FashionColorTaxonomy.hex(color)+"\"}}";
        when(g.attributesJson()).thenReturn(attributes);
        when(g.cutoutAssetId()).thenReturn("image-"+id);when(g.cutoutAssetVersion()).thenReturn(1);when(g.cutoutAssetMediaType()).thenReturn("image/png");
        when(g.cutoutSha256()).thenReturn(String.format("%064x",id));when(g.confidence()).thenReturn(BigDecimal.ONE);return g;
    }
    private FashionReferenceLook look(long id,FashionReferenceGarment g){var l=mock(FashionReferenceLook.class);when(l.id()).thenReturn(id);when(l.referenceCode()).thenReturn("look-"+id);when(l.garments()).thenReturn(List.of(g));return l;}
    private FashionDatasetCandidateService service(FashionReferenceService refs){ObjectProvider<FashionReferenceSemanticSearchService> p=mock(ObjectProvider.class);return new FashionDatasetCandidateService(refs,p);}
    @Test void cyanSurvivesIntentGateAndPostRetrievalCandidateGateWithMarkAndExactFirst()throws Exception {
        var refs=mock(FashionReferenceService.class);var blue=garment(1,"BLUE","COAT",List.of(),"{}");var cyan=garment(2,"CYAN","COAT",List.of(),"{}");
        var wrong=garment(3,"CYAN","JACKET",List.of(),"{}");var red=garment(4,"RED","COAT",List.of(),"{}");
        var looks=List.of(look(1,blue),look(2,cyan),look(3,wrong),look(4,red));
        when(refs.searchHard(any(),anyInt())).thenReturn(looks);
        for(var l:looks)when(refs.activeById(l.id())).thenReturn(Optional.of(l));
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
        var conditions=new VisualTargetConditions(Map.of("category","COAT","color","BLUE"));
        try(var context=VisualRecommendationContext.open(new VisualRecommendationContext.State(Set.of(),conditions::accepts,"",
                VisualRecommendationContext.Facts.empty(),conditions.withoutPositiveColor()::accepts))) {
            var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,2),"蓝色大衣",List.of(),Set.of());
            assertThat(result.candidates()).extracting(FashionExternalCandidate::colorPrimary).containsExactly("BLUE","CYAN");
            var near=result.candidates().get(1);assertThat(near.approximateColor()).isTrue();
            assertThat(conditions.accepts(near)).isTrue();
            assertThat(new FashionCompanionFilters("BLUE","","","","",Map.of(),Map.of()).accepts(near)).isTrue();
            assertThat(near.displayLabel()).contains("近似色","青色");assertThat(near.colorMatch().targetColor()).isEqualTo("BLUE");
            var evidence=AgentExpertEvidence.fact(near);assertThat((Map<?,?>)evidence.visualFacts().get("colorMatch")).extracting(m->m.get("mode")).isEqualTo("APPROXIMATE");
            var decoded=new ObjectMapper().readValue(new ObjectMapper().writeValueAsString(near),FashionExternalCandidate.class);
            assertThat(decoded.colorMatch()).isEqualTo(near.colorMatch());assertThat(conditions.accepts(decoded)).isTrue();
        }
    }
    @Test void negativeSecondaryColorsWrongCategoryUnknownEvidenceAndSeenItemsNeverReenter() {
        var refs=mock(FashionReferenceService.class);
        var blocked=garment(1,"CYAN","COAT",List.of("LIGHT_PINK"),"{}");
        var seen=garment(2,"CYAN","COAT",List.of(),"{}");var uncertain=garment(3,"CYAN","COAT",List.of(),"{\"colorProfile\":{\"status\":\"CONFLICT\"}}");
        var looks=List.of(look(1,blocked),look(2,seen),look(3,uncertain));
        when(refs.searchHard(any(),anyInt())).thenReturn(looks);
        when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
        var exclusions=new FashionSearchExclusions(Set.of(),Set.of("PINK"),Set.of());
        var request=new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,3,exclusions);
        var result=service(refs).searchForStyling(request,"蓝色大衣不要粉色",List.of(),Set.of("DATASET-look-2-1"));
        assertThat(result.candidates()).isEmpty();
    }
    @Test void cherryAndDiamondPinkRetrieveDarkerPinkWithoutCallingItExact() {
        for(String target:List.of("CHERRY_BLOSSOM_PINK","DIAMOND_PINK")){
            var refs=mock(FashionReferenceService.class);var pink=garment(9,"DARK_PINK","COAT",List.of(),"{}");
            var pinkLook=look(9,pink);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(pinkLook));
            when(refs.garmentImage(anyString(),anyInt())).thenReturn(Optional.of(new byte[]{1}));
            var result=service(refs).searchForStyling(new FashionProductSearch("","COAT",target,null,null,null,null,null,null,1),target,List.of(),Set.of());
            assertThat(result.candidates()).hasSize(1);assertThat(result.exactColorCount()).isZero();assertThat(result.approximateColorCount()).isEqualTo(1);
        }
    }
    @Test void enoughExactResultsDoNotTriggerBroaderColorScan() {
        var refs=mock(FashionReferenceService.class);var g=garment(1,"NAVY","COAT",List.of(),"{}");
        var only=look(1,g);when(refs.searchHard(any(),anyInt())).thenReturn(List.of(only));
        var result=service(refs).searchForStyling(new FashionProductSearch("","COAT","BLUE",null,null,null,null,null,null,1),"蓝色大衣",List.of(),Set.of());
        assertThat(result.candidates()).hasSize(1);assertThat(result.approximateColorCount()).isZero();
        verify(refs,times(1)).searchHard(any(),anyInt());
    }
}
