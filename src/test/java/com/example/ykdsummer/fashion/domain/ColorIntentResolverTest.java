package com.example.ykdsummer.fashion.domain;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class ColorIntentResolverTest {
    @Test void everyPublishedColorKeepsItsFullNameAndNegation(){
        for(var e:FashionColorTaxonomy.shades().entrySet()) {
            var positive=ColorIntentResolver.resolve("想要"+e.getValue().label()+"衬衫");
            assertThat(positive.needsClarification()).as(e.getKey()).isFalse();
            assertThat(positive.mentions()).anySatisfy(m->{assertThat(m.code()).isEqualTo(e.getKey());assertThat(m.operation()).isEqualTo("INCLUDE");});
            var negative=ColorIntentResolver.resolve("不要"+e.getValue().label()+"衬衫");
            assertThat(negative.mentions()).singleElement().satisfies(m->{assertThat(m.code()).isEqualTo(e.getKey());assertThat(m.operation()).isEqualTo("EXCLUDE");});
        }
    }
    @Test void unsupportedModifiersNeverCollapseToTheirBaseColor(){
        for(String word:List.of("浅红","淡红","浅橙","莫兰迪绿","一点点蓝")) {
            var result=ColorIntentResolver.resolve("不要"+word+"色衬衫");
            assertThat(result.needsClarification()).as(word).isTrue();assertThat(result.mentions()).isEmpty();
        }
    }
    @Test void longTermMultiColorAndSoftStrengthAreKept(){
        var result=ColorIntentResolver.resolve("以后不要推荐深蓝色、酒红色的衣服");
        assertThat(result.longTerm()).isTrue();assertThat(result.mentions()).hasSize(2).allSatisfy(m->{assertThat(m.operation()).isEqualTo("EXCLUDE");assertThat(m.lifetime()).isEqualTo("LONG_TERM");});
        assertThat(ColorIntentResolver.resolve("以后灰色裤子少推荐").mentions()).singleElement().satisfies(m->assertThat(m.strength()).isEqualTo("SOFT"));
    }
    @Test void requiredPreferredAndQuotesAreDistinct(){
        assertThat(ColorIntentResolver.resolve("必须藏青外套").mentions().getFirst().requirement()).isEqualTo("REQUIRED");
        assertThat(ColorIntentResolver.resolve("想要藏青外套").mentions().getFirst().requirement()).isEqualTo("PREFERRED");
        assertThat(ColorIntentResolver.resolve("朋友说以后不要酒红色").needsClarification()).isTrue();
        assertThat(ColorIntentResolver.resolve("不是不要红色").needsClarification()).isTrue();
    }
    @Test void validModelCodeCannotReverseNegationOrDropAColor(){
        var c=new ColorConstraint("SHIRT","BLUE",ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"蓝色");
        assertThatThrownBy(()->ColorIntentResolver.validate("不要蓝色衬衫",List.of(c))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->ColorIntentResolver.validate("蓝色和白色衬衫",List.of(c))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void approvedPaletteExtensionImmediatelyReachesRulesAndParser(){
        var old=FashionColorTaxonomy.snapshot();try{
            var shades=new LinkedHashMap<>(old.shades());shades.put("BRICK_RED",new FashionColorTaxonomy.Shade("RED","#9A493E","砖红色"));
            var aliases=new LinkedHashMap<>(old.aliases());aliases.put("砖红色","BRICK_RED");aliases.put("砖红","BRICK_RED");aliases.put("BRICK_RED","BRICK_RED");
            FashionColorTaxonomy.install(new FashionColorTaxonomy.Palette("test-palette-v2",shades,aliases));
            assertThat(ColorIntentResolver.resolve("不要砖红色衬衫").mentions()).singleElement().satisfies(m->assertThat(m.code()).isEqualTo("BRICK_RED"));
            assertThat(FashionColorTaxonomy.code("砖红色")).isEqualTo("BRICK_RED");
            assertThatCode(()->ColorIntentResolver.validate("不要砖红色衬衫",List.of(new ColorConstraint("SHIRT","BRICK_RED",ColorConstraint.Operation.EXCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.SHADE,ColorConstraint.Coverage.PRIMARY,ColorConstraint.Lifetime.TARGET,"砖红色")))).doesNotThrowAnyException();
        }finally{FashionColorTaxonomy.install(old);}
    }
    @Test void neighboringColorsKeepTheirOwnCategories(){
        var result=ColorIntentResolver.resolve("不要黑色裤子和白色衬衫");
        assertThat(result.mentions()).extracting(ColorIntentResolver.Mention::category).containsExactly("PANTS","SHIRT");
    }
    @Test void explicitCurrentAndFutureClausesRemainSeparate(){
        var result=ColorIntentResolver.resolve("这次不要蓝色衬衫，以后酒红色衬衫少推荐");
        assertThat(result.mentions()).extracting(ColorIntentResolver.Mention::lifetime).containsExactly("TARGET","LONG_TERM");
    }
    @Test void longTailNamedColorsAreNotSilentlyReducedToBlue(){
        for(String name:List.of("海军蓝","雾霾蓝","孔雀蓝"))assertThat(ColorIntentResolver.resolve("想要"+name+"衬衫").needsClarification()).isTrue();
    }
    @Test void unknownFullColorWordsNeverBecomeKnownSuffixColors(){
        for(String name:List.of("靛蓝色","电光蓝色","葡萄紫色","石榴红色","琥珀黄色","孔雀绿色")) {
            var result=ColorIntentResolver.resolve("帮我找一个"+name+"的上衣");
            assertThat(result.needsClarification()).as(name).isTrue();
            assertThat(result.mentions()).as(name).isEmpty();
            assertThat(result.unresolved()).contains(name);
            assertThatThrownBy(()->ColorIntentResolver.validate("帮我找一个"+name+"的上衣",List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void garmentAndSentenceContextIsNotMistakenForAnUnknownColorQualifier(){
        for(String prefix:List.of("帮我找一个","必须","想要短款","推荐连帽","找宽松纯棉","找通勤长袖","帮我找一件短款连帽的")) {
            var result=ColorIntentResolver.resolve(prefix+"蓝色上衣");
            assertThat(result.needsClarification()).as(prefix).isFalse();
            assertThat(result.mentions()).singleElement().satisfies(m->assertThat(m.code()).isEqualTo("BLUE"));
        }
    }
}
