package com.example.ykdsummer.fashion.domain;

import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.assertj.core.api.Assertions.*;

class FashionCompoundCategoryContractTest {
    @ParameterizedTest @ValueSource(strings={"OUTFIT","FULL_OUTFIT","FULL_LOOK"})
    void aggregateModeLabelsNeverReplaceTheValidatedPerGarmentCategories(String label) {
        var slots=List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),new FashionGarmentRequirement("BOTTOM","JEANS","牛仔裤",List.of()));
        var constraints=new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints(label,Set.of(),Set.of(),List.of(),slots);
        assertThat(constraints.category()).isEmpty();assertThat(constraints.garments()).isEqualTo(slots);
        assertThatThrownBy(()->new com.example.ykdsummer.ai.service.LlmToolRoutePlanner.Constraints(label,Set.of(),Set.of(),List.of(),List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @ParameterizedTest @ValueSource(strings={"POLO","POLO_SHIRT","POLO_FAMILY"})
    void poloVocabularyAllowsEquivalentSpecificCodesWithoutBroadeningToAllTops(String category) {
        var slot=new FashionGarmentRequirement("TOP",category,"白色Polo衫",List.of());
        assertThatCode(()->slot.validateEvidence("白色Polo衫配牛仔裤")).doesNotThrowAnyException();
        var broad=new FashionGarmentRequirement("TOP","TOP","白色Polo衫",List.of());
        assertThatThrownBy(()->broad.validateEvidence("白色Polo衫配牛仔裤")).isInstanceOf(IllegalArgumentException.class);
    }
    @ParameterizedTest @ValueSource(strings={"牛仔裤","丹宁裤","牛仔长裤","丹宁长裤","牛仔九分裤","丹宁九分裤","牛仔七分裤","丹宁七分裤"})
    void specificDenimCategorySurvivesLengthWordsAndOutfitValidation(String word) {
        var query=new FashionProductSearch(word,null,null,null,null,null,null,null,null,3);
        var result=FashionQueryIntentResolver.resolve(query,FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(result.criteria().categoryCodes()).containsExactly("JEANS");
        var slots=List.of(new FashionGarmentRequirement("TOP","TOP","上衣",List.of()),new FashionGarmentRequirement("BOTTOM","JEANS",word,List.of()));
        assertThatCode(()->FashionGarmentRequirement.validateContract("白色上衣配"+word,slots,Set.of(word),List.of())).doesNotThrowAnyException();
        var wrong=List.of(slots.getFirst(),new FashionGarmentRequirement("BOTTOM","PANTS",word,List.of()));
        assertThatThrownBy(()->FashionGarmentRequirement.validateContract("白色上衣配"+word,wrong,Set.of(word),List.of())).isInstanceOf(IllegalArgumentException.class);
    }
}
