package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class EffectiveColorPolicyTest {
    @Test void currentShirtCanOverrideParentPreferenceWithoutChangingTheDurableScope(){
        var p=new FashionUserPreference(1,"COLOR","BLACK","NEGATIVE",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,
            "USER_DECLARED","",null,null,"CATEGORY","TOP",1);
        var include=new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,
            ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"这次要黑色衬衫");
        assertThat(new EffectiveColorPolicy(List.of(include)).overrides(p)).isTrue();
        var other=new ColorConstraint("JEANS","BLACK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,
            ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"这次要黑色牛仔裤");
        assertThat(new EffectiveColorPolicy(List.of(other)).overrides(p)).isFalse();
        assertThat(p.scopeCode()).isEqualTo("TOP");
    }
    static final String COMPLETE="{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}";
    static FashionReferenceGarment garment(String parent,String category,String primary,List<String> secondary,String attrs){
        var g=mock(FashionReferenceGarment.class);when(g.categoryCode()).thenReturn(parent);when(g.subCategoryCode()).thenReturn(category);
        when(g.colorPrimary()).thenReturn(primary);when(g.secondaryColors()).thenReturn(secondary);when(g.attributesJson()).thenReturn(attrs);return g;
    }
    static ColorConstraint exclude(String category,String color,ColorConstraint.MatchScope scope,ColorConstraint.Strength strength){
        return new ColorConstraint(category,color,ColorConstraint.Operation.EXCLUDE,strength,scope,ColorConstraint.Coverage.SIGNIFICANT_COLORS,ColorConstraint.Lifetime.JOURNEY,"不要这个颜色");
    }
    @Test void darkRedAliasIsSpecificWhileRedFamilyCoversWineRed(){
        assertThat(FashionColorTaxonomy.code("暗红色")).isEqualTo("DARK_RED");
        var shade=exclude("SHIRT","暗红色",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD);
        assertThat(shade.evaluate(garment("TOP","SHIRT","DARK_RED",List.of(),COMPLETE)).verdict()).isEqualTo(ColorConstraint.Verdict.REJECT);
        assertThat(shade.evaluate(garment("TOP","SHIRT","BURGUNDY",List.of(),COMPLETE)).verdict()).isEqualTo(ColorConstraint.Verdict.PASS);
        assertThat(exclude("SHIRT","RED",ColorConstraint.MatchScope.FAMILY,ColorConstraint.Strength.HARD).evaluate(garment("TOP","SHIRT","BURGUNDY",List.of(),COMPLETE)).verdict()).isEqualTo(ColorConstraint.Verdict.REJECT);
    }
    @Test void grayAndCharcoalRemainAllowedWhenBlackIsBanned(){
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.FAMILY,ColorConstraint.Strength.HARD)));
        for(String color:List.of("GRAY","DARK_GRAY","CHARCOAL"))assertThat(p.accepts(garment("TOP","SHIRT",color,List.of(),COMPLETE))).as(color).isTrue();
    }
    @Test void secondaryBlackCannotHideBehindWhitePrimary(){
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)));
        assertThat(p.accepts(garment("TOP","SHIRT","WHITE",List.of("BLACK"),COMPLETE))).isFalse();
    }
    @Test void unknownAndLegacyEvidenceNeverPassAHardExclusion(){
        var c=exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD);
        for(String attrs:List.of("{}","{\"colorProfile\":{\"status\":\"CONFLICT\"}}","{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"PARTIAL\"}}"))
            assertThat(c.evaluate(garment("TOP","SHIRT","WHITE",List.of(),attrs)).verdict()).isEqualTo(ColorConstraint.Verdict.UNKNOWN);
    }
    @Test void outfitEvaluatesEveryApplicableItemWithoutBanningBlackTrousers(){
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)));
        var trousers=garment("BOTTOM","TROUSERS","BLACK",List.of(),"{}");
        assertThat(p.acceptsOutfit(List.of(garment("TOP","SHIRT","WHITE",List.of(),COMPLETE),trousers))).isTrue();
        assertThat(p.acceptsOutfit(List.of(garment("TOP","SHIRT","BLACK",List.of(),COMPLETE),trousers))).isFalse();
    }
    @Test void includeRequiresTargetToExistInAnOutfit(){
        var c=new ColorConstraint("SHIRT","WHITE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"要白衬衫");
        assertThat(new EffectiveColorPolicy(List.of(c)).acceptsOutfit(List.of(garment("BOTTOM","TROUSERS","BLACK",List.of(),COMPLETE)))).isFalse();
    }
    @Test void softAvoidanceLowersScoreWithoutDeletingCandidates(){
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.SOFT)));
        var g=garment("TOP","SHIRT","BLACK",List.of(),COMPLETE);assertThat(p.accepts(g)).isTrue();assertThat(p.adjustment(g)).isNegative();
    }
    @Test void queryAdapterPreservesScopeAndDoesNotIgnoreUnknownExclusions(){
        var p=EffectiveColorPolicy.fromQuery(Map.of("category","SHIRT","excluded",Map.of("COLOR",List.of("暗红色"))));
        assertThat(p.constraints()).singleElement().extracting(ColorConstraint::value).isEqualTo("DARK_RED");
        assertThatThrownBy(()->EffectiveColorPolicy.fromQuery(Map.of("category","SHIRT","excluded",Map.of("COLOR",List.of("未知颜色"))))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void nestedScopesRestoreAndDoNotLeakBetweenRequests(){
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)));
        assertThat(EffectiveColorContext.current().constraints()).isEmpty();
        try(var outer=EffectiveColorContext.open(p)){try(var inner=EffectiveColorContext.open(EffectiveColorPolicy.empty())){assertThat(EffectiveColorContext.current().constraints()).isEmpty();}assertThat(EffectiveColorContext.current()).isEqualTo(p);}
        assertThat(EffectiveColorContext.current().constraints()).isEmpty();
    }
    @Test void canonicalHashIsOrderIndependentButScopeSensitive(){
        var a=exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD);
        var b=exclude("PANTS","RED",ColorConstraint.MatchScope.FAMILY,ColorConstraint.Strength.HARD);
        assertThat(new EffectiveColorPolicy(List.of(a,b)).hash()).isEqualTo(new EffectiveColorPolicy(List.of(b,a)).hash());
        assertThat(new EffectiveColorPolicy(List.of(a)).hash()).isNotEqualTo(new EffectiveColorPolicy(List.of(b)).hash());
    }
    @Test void invalidCategoryOrMissingEvidenceCannotBecomeAnInertConstraint(){
        assertThatThrownBy(()->exclude("NOT_A_CATEGORY","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void asynchronousRecommendationRestoresBothColorAndVisualScopes()throws Exception {
        var p=new EffectiveColorPolicy(List.of(exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD)));
        var black=garment("TOP","SHIRT","BLACK",List.of(),COMPLETE);
        try(var scope=EffectiveColorContext.open(p);var owner=RecommendationPreferenceContext.open("user","journey","request");var executor=java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()){
            var wrapped=RecommendationPreferenceContext.wrap(()->EffectiveColorContext.accepts(black));
            assertThat(executor.submit(()->wrapped.get()).get()).isFalse();
        }
        assertThat(EffectiveColorContext.current().constraints()).isEmpty();
    }
    @Test void contradictoryHardRequirementsAreRejectedBeforeRetrieval(){
        var no=exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD);
        var yes=new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.JOURNEY,"必须黑色衬衫");
        assertThatThrownBy(()->new EffectiveColorPolicy(List.of(no,yes))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void explicitTargetExceptionDoesNotDeleteAJourneyRestriction(){
        var no=exclude("SHIRT","BLACK",ColorConstraint.MatchScope.SHADE,ColorConstraint.Strength.HARD);
        var yes=new ColorConstraint("SHIRT","BLACK",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"这次想要黑色衬衫");
        var black=garment("TOP","SHIRT","BLACK",List.of(),COMPLETE);
        assertThat(new EffectiveColorPolicy(List.of(no,yes)).accepts(black)).isTrue();
        assertThat(new EffectiveColorPolicy(List.of(no)).accepts(black)).isFalse();
    }
}
