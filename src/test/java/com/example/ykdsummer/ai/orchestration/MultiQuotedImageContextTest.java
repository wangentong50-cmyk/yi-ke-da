package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.fashion.application.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class MultiQuotedImageContextTest {
    @Test void backendBindsAllFourAuthorizedSourcesWithoutChangingChosenGarmentsOrGrantingForeignAssets(){
        var sources=List.of(image("a","CATALOG_ITEM",List.of(garment("top-a","TOP"))),image("b","CATALOG_ITEM",List.of(garment("pants-b","BOTTOM"))),image("c","CATALOG_ITEM",List.of(garment("top-c","TOP"))),image("d","CATALOG_ITEM",List.of(garment("pants-d","BOTTOM"))));
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var scope=QuotedImageContext.openAll(sources)){
            var original=plan(List.of(new LlmToolRoutePlanner.Reference("IMAGE_ASSET","a","a",2)));
            var bound=QuotedImageContext.bindImageReferences(original);
            assertThat(bound.references()).extracting(LlmToolRoutePlanner.Reference::assetId).containsExactly("a","b","c","d");
            assertThat(bound.constraints()).isEqualTo(original.constraints());assertThat(bound.selectedTools()).isEqualTo(original.selectedTools());assertThat(bound.generateImage()).isFalse();
            assertThat(QuotedImageContext.problem(bound)).isEmpty();
            for(var bad:List.of(new LlmToolRoutePlanner.Reference("IMAGE_ASSET","outside","outside",2),new LlmToolRoutePlanner.Reference("IMAGE_ASSET","a","a",99))){
                var foreign=plan(List.of(bad));assertThat(QuotedImageContext.bindImageReferences(foreign)).isSameAs(foreign);assertThat(QuotedImageContext.problem(foreign)).contains("未授权图片或错误版本");
            }
        }
    }
    @Test void conflictingPantsQuotesAskAboutTheRealChoicesRatherThanAnImaginaryTop(){
        var a=image("a","CATALOG_ITEM",List.of(garment("藏蓝运动裤","BOTTOM")));var b=image("b","CATALOG_ITEM",List.of(garment("炭灰休闲裤","BOTTOM")));
        try(var quote=QuotedImageContext.openAll(List.of(a,b))){assertThat(QuotedImageContext.selectionQuestion()).contains("裤子","图1的藏蓝运动裤","图2的炭灰休闲裤").doesNotContain("上衣还是裤子");assertThat(QuotedImageContext.selectionChoices()).extracting(QuotedImageContext.SelectionChoice::imageNumber).containsExactly(1,2);}
        try(var quote=QuotedImageContext.openAll(List.of(a,image("top","CATALOG_ITEM",List.of(garment("上衣","TOP")))))){assertThat(QuotedImageContext.selectionQuestion()).isEmpty();}
    }
    FashionSelectedOutfitStore.Garment garment(String id,String role){return new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE",0,id,id,role,role,"BLUE","public",id,1);}
    QuotedImageContext.Image image(String id,String kind,List<FashionSelectedOutfitStore.Garment> garments){return new QuotedImageContext.Image(kind,id,2,"hash","",id+"-turn","","owner","journey","组合这两件",garments,List.of());}
    LlmToolRoutePlanner.Plan plan(List<LlmToolRoutePlanner.Reference> refs){return new LlmToolRoutePlanner.Plan(LlmToolRoutePlanner.Decision.ROUTE,List.of("compose_quoted_outfit"),"","OUTFIT_BOARD","OUTFIT_BOARD",Set.of(),refs,"EXTERNAL_CANDIDATE","BOTTOM",LlmToolRoutePlanner.Constraints.empty(),List.of(),false,1);}
    @Test void mergedGarmentsKeepStableGlobalOrderAndRequireEveryExactImageReference(){
        var top=garment("top","TOP");var pants=garment("pants","BOTTOM");
        var a=image("photo-a","CATALOG_ITEM",List.of(top));var b=image("photo-b","RESULT_IMAGE",List.of(top,pants));
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var scope=QuotedImageContext.openAll(List.of(a,b))){
            assertThat(QuotedImageContext.current().garments()).containsExactly(top,pants);
            assertThat(QuotedImageContext.images()).containsExactly(a,b);
            assertThat(QuotedImageContext.sourceNumbers(top)).containsExactly(1,2);assertThat(QuotedImageContext.sourceNumbers(pants)).containsExactly(2);
            var first=new LlmToolRoutePlanner.Reference("IMAGE_ASSET","",a.assetId(),2);var second=new LlmToolRoutePlanner.Reference("IMAGE_ASSET","",b.assetId(),2);
            assertThat(QuotedImageContext.problem(plan(List.of(first)))).isNotBlank();
            assertThat(QuotedImageContext.problem(plan(List.of(first,new LlmToolRoutePlanner.Reference("IMAGE_ASSET","",b.assetId(),3))))).isNotBlank();
            assertThat(QuotedImageContext.problem(plan(List.of(first,second)))).isEmpty();
            assertThat(QuotedImageContext.permits("compose_quoted_outfit")).isTrue();
            assertThat(QuotedImageContext.permits("virtual_try_on_selected_outfit")).isFalse();
            assertThat(QuotedImageContext.permits("analyze_image_garments")).isFalse();
            assertThat(QuotedImageContext.facts()).contains("全局garments","不能给每张图从0重新编号");
        }
        assertThat(QuotedImageContext.current()).isNull();
    }
    @Test void ownPhotosAreSeparateFromGeneratedResultsAndOtherAssets(){
        var own=image("person","OWN_PHOTO",List.of());var result=image("tryon","RESULT_IMAGE",List.of(garment("pants","BOTTOM")));
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var scope=QuotedImageContext.openAll(List.of(result,own))){
            assertThat(QuotedImageContext.ownSource("person",2)).isTrue();assertThat(QuotedImageContext.ownSource("person",1)).isFalse();
            assertThat(QuotedImageContext.ownSource("tryon",2)).isFalse();assertThat(QuotedImageContext.matches("other",2)).isFalse();
            assertThat(QuotedImageContext.permits("analyze_image_garments")).isTrue();
        }
    }
    @Test void mixedOwnerOrJourneyAndExcessiveSelectionAreRejected(){
        var a=image("a","CATALOG_ITEM",List.of());
        for(String[] identity:List.of(new String[]{"foreign","journey"},new String[]{"owner","foreign"})){
            var b=new QuotedImageContext.Image("CATALOG_ITEM","b",1,"hash","","source","",identity[0],identity[1],a.prompt(),List.of(),List.of());
            assertThatThrownBy(()->QuotedImageContext.openAll(List.of(a,b))).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->QuotedImageContext.openAll(Collections.nCopies(5,a))).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void nestedScopesRestoreBothSourcesAndAssembledOutfit(){
        var old=image("old","RESULT_IMAGE",List.of(garment("pants","BOTTOM")));
        try(var owner=RecommendationPreferenceContext.open("owner","journey","request");var prior=QuotedImageContext.open(old)){
            var option=new FashionSelectedOutfitStore.Option(1,old.garments(),"old","test",List.of());QuotedImageContext.bind(option);
            try(var next=QuotedImageContext.openAll(List.of(image("a","CATALOG_ITEM",List.of()),image("b","OWN_PHOTO",List.of())))){assertThat(QuotedImageContext.assembled()).isNull();}
            assertThat(QuotedImageContext.current()).isSameAs(old);assertThat(QuotedImageContext.assembled()).isSameAs(option);
        }
    }
}
