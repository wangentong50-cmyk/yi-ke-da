package com.example.ykdsummer.fashion.domain;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.assertj.core.api.Assertions.*;

class GarmentTaskContractTest {
    static FashionSelectedOutfitStore.Garment garment(String role,String id){return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,id,id,role,role.equals("TOP")?"POLO":"PANTS",role.equals("TOP")?"LIGHT_BLUE":"BLACK","public",id,1);}
    static LlmToolRoutePlanner.Constraints conditions(String target){return new LlmToolRoutePlanner.Constraints("",Set.of(),Set.of(),List.of(),List.of(new FashionGarmentRequirement(target,target,"",List.of())));}
    @ParameterizedTest @ValueSource(strings={"TOP","BOTTOM"})
    void exactRetainedIdentityIsRequiredForEitherRole(String role){
        var fixed=garment(role,"original");String other=role.equals("TOP")?"BOTTOM":"TOP";
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(fixed),conditions(other));
        var valid=new FashionSelectedOutfitStore.Option(1,List.of(fixed,garment(other,"new")),"","",List.of());task.verify(valid);
        var wrong=new FashionSelectedOutfitStore.Option(1,List.of(garment(role,"same-color-different-item"),garment(other,"new")),"","",List.of());
        assertThatThrownBy(()->task.verify(wrong)).as(role).hasMessageContaining("PRESERVED_GARMENT_CHANGED");
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            GarmentTaskContext.offer(task);assertThat(GarmentTaskContext.current()).isNull();GarmentTaskContext.bind(task);assertThatThrownBy(()->GarmentTaskContext.verify(wrong)).hasMessageContaining("PRESERVED_GARMENT_CHANGED");
        }
        assertThat(GarmentTaskContext.current()).isNull();
    }
    @Test void fixedRoleCannotBeRetrievedAgain(){assertThatThrownBy(()->new GarmentTaskContract("task",1,"user","journey","request",List.of(garment("TOP","original")),conditions("TOP"))).hasMessageContaining("PRESERVED_ROLE_RETRIEVED");}
    @Test void seenCandidatesAccumulateWithoutMutatingTheOriginalConditions(){
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(garment("TOP","original")),conditions("BOTTOM"));
        var next=task.withShown(List.of("first","second")).withShown(List.of("third"));
        assertThat(next.shownCandidates()).containsExactlyInAnyOrder("first","second","third");assertThat(task.shownCandidates()).isEmpty();assertThat(next.conditions()).isEqualTo(task.conditions());assertThat(next.preserved()).isEqualTo(task.preserved());
    }
    @Test void modelContextGetsSeenCountRatherThanAnEverGrowingHistoryOfProductIds(){
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(garment("TOP","original")),conditions("BOTTOM")).withShown(List.of("do-not-repeat-this-long-product-history"));
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var scope=GarmentTaskContext.open()){
            GarmentTaskContext.offer(task);assertThat(GarmentTaskContext.facts()).contains("shownCount=1","original").doesNotContain("do-not-repeat-this-long-product-history","sourceOwner","sourceHash");
        }
    }
    @Test void renderedCopyHasTheSameIdentityButNewVersionDoesNot(){
        var fixed=garment("TOP","original");var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(fixed),conditions("BOTTOM"));
        var copy=new FashionSelectedOutfitStore.Garment(fixed.scope(),0,fixed.candidateCode(),fixed.displayName(),fixed.role(),fixed.categoryCode(),fixed.colorPrimary(),"private-copy","copy",7,new FashionSelectedOutfitStore.GarmentOrigin("","","public","original",1,"hash","copyhash"));
        task.verify(new FashionSelectedOutfitStore.Option(1,List.of(copy,garment("BOTTOM","pants")),"","",List.of()));
        var stale=new FashionSelectedOutfitStore.Garment(fixed.scope(),0,fixed.candidateCode(),fixed.displayName(),fixed.role(),fixed.categoryCode(),fixed.colorPrimary(),fixed.assetOwner(),fixed.assetId(),2);
        assertThatThrownBy(()->task.verify(new FashionSelectedOutfitStore.Option(1,List.of(stale,garment("BOTTOM","pants")),"","",List.of()))).hasMessageContaining("PRESERVED_GARMENT_CHANGED");
    }
    @Test void foreignTaskAndNestedContextCannotLeak(){
        var task=new GarmentTaskContract("task",1,"user","journey","request",List.of(garment("TOP","original")),conditions("BOTTOM"));
        try(var owner=RecommendationPreferenceContext.open("other","journey","request");var scope=GarmentTaskContext.open()){
            GarmentTaskContext.offer(task);assertThat(GarmentTaskContext.available()).isNull();assertThatThrownBy(()->GarmentTaskContext.bind(task)).hasMessageContaining("FOREIGN_TASK");
        }
    }
}
