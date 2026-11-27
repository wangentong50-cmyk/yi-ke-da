package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.assertj.core.api.Assertions.*;

class FashionColorAlternativeSelectionTest {
    FashionExternalCandidate item(String id,String color,double score){
        return new FashionExternalCandidate(id,id,"TOP","T_SHIRT","UNISEX",color,List.of(),List.of(),List.of(),List.of(),
            "REGULAR","SOLID",0,id,1,1,score,"image-"+id,1,"image/png","","hash-"+id)
            .withColorMatch(FashionColorMatch.exact(color,color));
    }
    List<FashionExternalCandidate> items(String color,int size,double score){return IntStream.range(0,size).mapToObj(n->item(color+n,color,score)).toList();}
    EffectiveColorPolicy colors(String... colors){return new EffectiveColorPolicy(Arrays.stream(colors).map(c->new ColorConstraint("TOP",c,
        ColorConstraint.Operation.INCLUDE,ColorConstraint.Strength.HARD,ColorConstraint.MatchScope.FAMILY,ColorConstraint.Coverage.PRIMARY,
        ColorConstraint.Lifetime.TARGET,c,ColorConstraint.Requirement.PREFERRED,true,List.of(),"","TOP_COLORS")).toList());}

    @ParameterizedTest @ValueSource(ints={2,3,4,6,12,20})
    void twentyBlueAndTwoLowerScoringRedMustSurviveMergeAndExpertTruncation(int limit){
        var blue=items("BLUE",20,.95);var red=items("RED",2,.01);
        var merged=FashionColorAlternativeSelection.merge(List.of(blue,red),20);
        assertThat(merged).hasSize(20).containsAll(red).doesNotHaveDuplicates();
        var onlyBlue=blue.subList(0,Math.min(6,blue.size()));
        var ranked=new ArrayList<>(onlyBlue);merged.stream().filter(c->!ranked.contains(c)).forEach(ranked::add);
        var page=FashionColorAlternativeSelection.balance(ranked,colors("BLUE","RED"),"TOP",limit);
        assertThat(page).hasSize(limit).doesNotHaveDuplicates();
        assertThat(page).anyMatch(c->c.colorPrimary().equals("RED")).anyMatch(c->c.colorPrimary().equals("BLUE"));
    }
    @ParameterizedTest @ValueSource(strings={"RED,GREEN","BLUE,PINK","YELLOW,PURPLE"})
    void coverageUsesAllColorFamiliesAndNotOnlyTheReportedPair(String pair){
        var c=pair.split(",");var ranked=new ArrayList<>(items(c[0],12,.9));ranked.addAll(items(c[1],3,.01));
        var page=FashionColorAlternativeSelection.balance(ranked,colors(c),"TOP",6);
        assertThat(page.stream().filter(x->x.colorPrimary().equals(c[0]))).hasSize(3);
        assertThat(page.stream().filter(x->x.colorPrimary().equals(c[1]))).hasSize(3);
    }
    @Test void exactPrimaryAlwaysPrecedesSecondaryDecorationEvenIfThatLeavesOneBranchUnrepresented(){
        var blue=items("BLUE",20,.1);
        var print=item("print","WHITE",100).withColorMatch(new FashionColorMatch("SECONDARY","RED","WHITE","CATALOG_LABEL",null,"红色图案",FashionColorTaxonomy.VERSION));
        var result=FashionColorAlternativeSelection.merge(List.of(blue,List.of(print)),6);
        assertThat(result).containsExactlyElementsOf(blue.subList(0,6));
        var ranked=new ArrayList<>(blue);ranked.add(print);
        assertThat(FashionColorAlternativeSelection.balance(ranked,colors("BLUE","RED"),"TOP",6)).doesNotContain(print);
        assertThat(FashionColorAlternativeSelection.merge(List.of(blue,List.of(print)),21).getLast()).isEqualTo(print);
    }
    @Test void sharedCandidatesAndEmptyBranchesDoNotCreateDuplicatesOrInventGarments(){
        var shared=item("shared","BLUE",.9);var red=item("red","RED",.1);
        assertThat(FashionColorAlternativeSelection.merge(List.of(List.of(shared),List.of(shared,red),List.of()),6)).containsExactly(shared,red);
        assertThat(FashionColorAlternativeSelection.merge(List.of(List.of(),List.of(red)),6)).containsExactly(red);
    }
    @Test void aSingleResultUsesBestQualifiedMatchAndZeroMeansEmpty(){
        var red=item("red","RED",.1);var blue=item("blue","BLUE",.9);
        assertThat(FashionColorAlternativeSelection.merge(List.of(List.of(red),List.of(blue)),1)).containsExactly(blue);
        assertThat(FashionColorAlternativeSelection.merge(List.of(List.of(red)),0)).isEmpty();
    }
    @Test void unrelatedCategoryAndSingleColorPreserveThePriorOrder(){
        var ranked=items("BLUE",8,.8);
        assertThat(FashionColorAlternativeSelection.balance(ranked,colors("RED","BLUE"),"BOTTOM",6)).containsExactlyElementsOf(ranked.subList(0,6));
        assertThat(FashionColorAlternativeSelection.balance(ranked,EffectiveColorPolicy.empty(),"TOP",6)).containsExactlyElementsOf(ranked.subList(0,6));
    }
}
