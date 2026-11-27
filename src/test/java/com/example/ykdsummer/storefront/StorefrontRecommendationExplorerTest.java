package com.example.ykdsummer.storefront;

import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontRecommendationExplorerTest {
    @Test void explorationKeepsNearColorsWhenExactIsShortButNeverDisplacesEnoughExactMatches() {
        var exact=candidate(1,.1,"BLUE").withColorMatch(com.example.ykdsummer.fashion.domain.FashionColorMatch.exact("BLUE","BLUE"));
        var near=candidate(2,100,"CYAN").withColorMatch(new com.example.ykdsummer.fashion.domain.FashionColorMatch("APPROXIMATE","BLUE","CYAN",
            "PALETTE_REFERENCE",18d,"偏青",com.example.ykdsummer.fashion.domain.FashionColorTaxonomy.VERSION));
        assertThat(StorefrontRecommendationExplorer.select(List.of(near,exact),Set.of(),"request",2)).containsExactly(exact,near);
        assertThat(StorefrontRecommendationExplorer.select(List.of(near,exact),Set.of(),"request",1)).containsExactly(exact);
    }
    FashionExternalCandidate candidate(int n,double score) {
        return candidate(n,score,n%3==0?"BLUE":n%3==1?"BLACK":"GREEN");
    }
    FashionExternalCandidate candidate(int n,double score,String color) {
        return new FashionExternalCandidate("c"+n,"衣服"+n,"TOP",n%2==0?"SHIRT":"T_SHIRT","UNISEX",
            color,List.of(),List.of(),List.of(),List.of(),"REGULAR","SOLID",0,"look"+n,n,1,score,"asset"+n,1,"image/png","","hash"+n);
    }
    List<FashionExternalCandidate> pool(){return java.util.stream.IntStream.range(0,20).mapToObj(n->candidate(n,.8)).toList();}
    @Test void retriesHaveIdenticalIdentityOrderAndDifferentRequestsExploreDifferentItems() {
        var first=StorefrontRecommendationExplorer.select(pool(),Set.of(),"request-1",6);
        assertThat(first).isEqualTo(StorefrontRecommendationExplorer.select(pool(),Set.of(),"request-1",6));
        var another=StorefrontRecommendationExplorer.select(pool(),Set.of(),"request-2",6);
        assertThat(another.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet()))
            .isNotEqualTo(first.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet()));
        assertThat(first).hasSize(6).doesNotHaveDuplicates();
    }
    @Test void recentExposureMovesEquallySuitableAlternativesAheadWithoutIntroducingUnqualifiedItems() {
        var first=StorefrontRecommendationExplorer.select(pool(),Set.of(),"first",6);
        var seen=first.stream().map(FashionExternalCandidate::candidateCode).collect(java.util.stream.Collectors.toSet());
        var next=StorefrontRecommendationExplorer.select(pool(),seen,"second",6);
        assertThat(next.stream().map(FashionExternalCandidate::candidateCode)).doesNotContainAnyElementsOf(seen);
        assertThat(pool()).containsAll(next);
    }
    @Test void explorationKeepsClearlyInferiorScoresOutAndPreservesSubcategoryVariety() {
        var values=new ArrayList<>(pool());values.add(candidate(99,.1));
        var result=StorefrontRecommendationExplorer.select(values,Set.of(),"request",6);
        assertThat(result.stream().map(FashionExternalCandidate::candidateCode)).doesNotContain("c99");
        assertThat(result.stream().map(FashionExternalCandidate::subCategoryCode).distinct()).hasSize(2);
    }
    @Test void personalRankingScoresTakePrecedenceOverRawVectorScore() {
        var good=candidate(1,.1);var bad=candidate(2,.9);
        assertThat(StorefrontRecommendationExplorer.select(List.of(good,bad),Set.of(),"request",1,Map.of("c1",.95,"c2",.4)))
            .containsExactly(good);
    }
    @Test void insufficientPoolNeverInventsCandidates() {
        assertThat(StorefrontRecommendationExplorer.select(List.of(candidate(1,.8)),Set.of(),"request",6)).hasSize(1);
        assertThat(StorefrontRecommendationExplorer.select(List.of(),Set.of(),"request",6)).isEmpty();
    }
}
