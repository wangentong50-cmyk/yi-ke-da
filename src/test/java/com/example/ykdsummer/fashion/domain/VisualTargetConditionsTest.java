package com.example.ykdsummer.fashion.domain;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VisualTargetConditionsTest {
    @Test void pantsGroupUsesSubcategoryWithoutRejectingEveryBottomOrIncludingSkirtsAndShorts() {
        var target=new VisualTargetConditions(Map.of("category","PANTS"));
        assertThat(target.appliesTo("BOTTOM")).isTrue();
        assertThat(target.appliesTo("SHORTS")).as("same slot must retain restrictions even when a tool proposes a conflicting subtype").isTrue();
        assertThat(target.appliesTo("TOP")).isFalse();
        for(String sub:List.of("JEANS","CARGO_PANTS","TROUSERS","LEGGINGS")) {
            var c=mock(FashionExternalCandidate.class);when(c.categoryCode()).thenReturn("BOTTOM");when(c.subCategoryCode()).thenReturn(sub);
            var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("BOTTOM");when(g.subCategoryCode()).thenReturn(sub);
            assertThat(target.accepts(c)).as(sub).isTrue();assertThat(target.accepts(g)).as(sub).isTrue();
        }
        for(String sub:List.of("SHORTS","DENIM_SHORTS","SKIRT","UNKNOWN_BOTTOM")) {
            var c=mock(FashionExternalCandidate.class);when(c.categoryCode()).thenReturn("BOTTOM");when(c.subCategoryCode()).thenReturn(sub);
            assertThat(target.accepts(c)).as(sub).isFalse();
            assertThat(new VisualTargetConditions(Map.of("category","BOTTOM")).accepts(c)).isTrue();
        }
    }
    @Test void sharedCardiganNameCannotCrossTopAndOuterwearParents() {
        var c=mock(FashionExternalCandidate.class);when(c.categoryCode()).thenReturn("OUTERWEAR");when(c.subCategoryCode()).thenReturn("CARDIGAN");
        assertThat(new VisualTargetConditions(Map.of("category","TOP")).accepts(c)).isFalse();
        assertThat(FashionAttributeCatalog.sameTarget("TOP","OUTERWEAR")).isFalse();
        assertThat(new VisualTargetConditions(Map.of("categories",List.of("JEANS","SHORTS"))).appliesTo("BOTTOM")).isTrue();
    }
    @Test void darkWineRedAndMissingOrUncertainHexCannotMasqueradeAsBrightRed() {
        assertThat(FashionVisualFeatures.paletteAccepts("LIVELY","RED",Map.of("estimatedHex","#A53D3D","confidence",.88))).isFalse();
        assertThat(FashionVisualFeatures.paletteAccepts("LIVELY","RED",Map.of("estimatedHex","#FA5566","confidence",.92))).isTrue();
        assertThat(FashionVisualFeatures.paletteAccepts("LIVELY","RED",Map.of())).isFalse();
        assertThat(FashionVisualFeatures.colorEvidence("{\"colors\":{\"estimatedHex\":\"#FA5566\"},\"confidence\":{\"color\":0.7}}")).isEmpty();
        assertThat(FashionVisualFeatures.colorEvidence("{\"colors\":{\"estimatedHex\":\"#FA5566\"},\"confidence\":{\"color\":0.92},\"uncertainFields\":[\"colors\"]}")).isEmpty();
    }
    @Test void feedbackChangesOnlyRejectedExactAttributeAndKeepsThePalette() {
        var conditions=new VisualTargetConditions(Map.of("category","TOP","palette","LIVELY","color","RED","fit","REGULAR"));
        var update=new FashionPreferenceUpdate("COLOR","RED","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,"CURRENT_JOURNEY","不喜欢红色").inCategory("SHIRT");
        var next=conditions.afterFeedback(List.of(update));
        assertThat(next.value("color")).isEmpty();assertThat(next.value("palette")).isEqualTo("LIVELY");assertThat(next.value("fit")).isEqualTo("REGULAR");
        assertThat(conditions.value("color")).isEqualTo("RED");
    }
    @Test void structuredConditionsApplyOnlyToTheTargetSlotAndFailClosedOnUnknownEvidence() {
        var conditions=new VisualTargetConditions(Map.of("category","SHIRT","palette","LIVELY","fit","REGULAR","shape",Map.of("SLEEVE","SHORT_SLEEVE")));
        assertThat(conditions.appliesTo("TOP")).isTrue();assertThat(conditions.appliesTo("BOTTOM")).isFalse();
        var c=mock(FashionExternalCandidate.class);when(c.categoryCode()).thenReturn("TOP");when(c.subCategoryCode()).thenReturn("SHIRT");
        when(c.visualColorEvidence()).thenReturn(Map.of("estimatedHex","#FFF18F","confidence",.95));
        when(c.colorPrimary()).thenReturn("LIGHT_YELLOW");when(c.fitCode()).thenReturn("REGULAR");when(c.visibleShapeFacts()).thenReturn(Map.of("SLEEVE","SHORT_SLEEVE"));
        assertThat(conditions.accepts(c)).isTrue();
        when(c.colorPrimary()).thenReturn("NAVY");assertThat(conditions.accepts(c)).isFalse();
        when(c.colorPrimary()).thenReturn("LIGHT_YELLOW");when(c.fitCode()).thenReturn("UNKNOWN");assertThat(conditions.accepts(c)).isFalse();
        when(c.fitCode()).thenReturn("REGULAR");when(c.visibleShapeFacts()).thenReturn(Map.of());assertThat(conditions.accepts(c)).isFalse();
    }
    @Test void alternativesAreUnionAndSoftWishesCannotChangeEligibility() {
        var conditions=new VisualTargetConditions(Map.of("category","TOP","categories",List.of("POLO","SHIRT"),"preferred",Map.of("STYLE","MINIMAL")));
        var c=mock(FashionExternalCandidate.class);when(c.categoryCode()).thenReturn("TOP");when(c.styleTags()).thenReturn(List.of("CASUAL"));
        when(c.subCategoryCode()).thenReturn("SHIRT");assertThat(conditions.accepts(c)).isTrue();assertThat(conditions.preferenceBonus(c)).isZero();
        when(c.styleTags()).thenReturn(List.of("MINIMAL"));assertThat(conditions.preferenceBonus(c)).isPositive();
        when(c.subCategoryCode()).thenReturn("POLO_SHIRT");assertThat(conditions.accepts(c)).isTrue();
        when(c.subCategoryCode()).thenReturn("T_SHIRT");assertThat(conditions.accepts(c)).isFalse();
    }
    @Test void primaryColorContractMatchesCatalogAndNegativeColorAlsoChecksSecondary() {
        var c=mock(FashionReferenceGarment.class);when(c.colorPrimary()).thenReturn("RED");when(c.secondaryColors()).thenReturn(List.of("WHITE"));
        assertThat(new VisualTargetConditions(Map.of("color","WHITE")).accepts(c)).isFalse();
        assertThat(new VisualTargetConditions(Map.of("excluded",Map.of("COLOR",List.of("WHITE")))).accepts(c)).isFalse();
    }
}
