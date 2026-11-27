package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SoftColorAlternativeContractTest {
    ColorConstraint color(String code){return new ColorConstraint("BOTTOM",code,ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"最好蓝色或者白色，其他也可以",ColorConstraint.Requirement.PREFERRED,true,List.of(),"","BOTTOM_COLOR");}
    FashionReferenceGarment garment(String primary){var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn("BOTTOM");when(g.subCategoryCode()).thenReturn("CASUAL_PANTS");when(g.colorPrimary()).thenReturn(primary);when(g.secondaryColors()).thenReturn(List.of());when(g.attributesJson()).thenReturn("{}");return g;}
    @Test void optionalBlueOrWhiteRanksBothButDoesNotFilterOtherColorsOrOverrideHardExclusion(){
        var policy=new EffectiveColorPolicy(List.of(color("BLUE"),color("WHITE")));
        for(String c:List.of("BLUE","WHITE","RED","GRAY"))assertThat(policy.accepts(garment(c))).as(c).isTrue();
        assertThat(policy.adjustment(garment("BLUE"))).isEqualTo(policy.adjustment(garment("WHITE"))).isGreaterThan(policy.adjustment(garment("RED")));
        var noBlack=new ColorConstraint("BOTTOM","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"本轮不要黑色");
        var attributes="{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}";var black=garment("BLACK");when(black.attributesJson()).thenReturn(attributes);
        assertThat(policy.merge(new EffectiveColorPolicy(List.of(noBlack))).accepts(black)).isFalse();
    }
    @Test void overlappingSoftBranchesCountAsOnePreference(){
        var shade=new ColorConstraint("BOTTOM","LIGHT_BLUE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"蓝色或浅蓝色",ColorConstraint.Requirement.PREFERRED,true,List.of(),"","BOTTOM_COLOR");
        assertThat(new EffectiveColorPolicy(List.of(color("BLUE"),shade)).adjustment(garment("LIGHT_BLUE"))).isEqualTo(new EffectiveColorPolicy(List.of(color("BLUE"))).adjustment(garment("LIGHT_BLUE")));
    }
    @ParameterizedTest @ValueSource(strings={"REQUIRED","EXCLUDE","SIGNIFICANT_COLORS","MIXED_GROUP"})
    void softAlternativesCannotWeakenHardConditions(String fault){
        if(fault.equals("MIXED_GROUP")){
            var hard=new ColorConstraint("BOTTOM","WHITE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"必须白色",ColorConstraint.Requirement.REQUIRED,true,List.of(),"","BOTTOM_COLOR");
            assertThatThrownBy(()->new EffectiveColorPolicy(List.of(color("BLUE"),hard))).isInstanceOf(IllegalArgumentException.class);
        }else assertThatThrownBy(()->new ColorConstraint("BOTTOM","BLUE",fault.equals("EXCLUDE")?ColorConstraint.Operation.EXCLUDE:ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.SOFT,ColorConstraint.MatchScope.FAMILY,
            fault.equals("SIGNIFICANT_COLORS")?ColorConstraint.Coverage.SIGNIFICANT_COLORS:ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"最好蓝色或者白色",fault.equals("REQUIRED")?ColorConstraint.Requirement.REQUIRED:ColorConstraint.Requirement.PREFERRED,true,List.of(),"","BOTTOM_COLOR")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void realRepairedGuideContractDeserializesWithoutChangingPreferenceStrength()throws Exception{
        var json=new ObjectMapper();var node=json.valueToTree(List.of(color("BLUE"),color("WHITE")));
        var parsed=PlannedColorPolicy.read(node,json);assertThat(parsed).hasSize(2).allSatisfy(c->{assertThat(c.strength()).isEqualTo(ColorConstraint.Strength.SOFT);assertThat(c.requirement()).isEqualTo(ColorConstraint.Requirement.PREFERRED);assertThat(c.anyOfGroup()).isEqualTo("BOTTOM_COLOR");});
    }
}
