package com.example.ykdsummer.fashion.application;
import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
class FashionAnnotationGovernanceTest {
    private final ObjectMapper json=new ObjectMapper();
    @Test void conflictsAreReviewOnlyWhilePoloAliasIsSafe() throws Exception {
        assertThat(FashionAnnotationGovernance.issues(json.readTree("{\"garments\":[{\"categoryCode\":\"TOP\",\"subCategoryCode\":\"WINDBREAKER\"}]}"))).contains("1:CATEGORY_CONFLICT");
        assertThat(FashionAnnotationGovernance.issues(json.readTree("{\"garments\":[{\"categoryCode\":\"TOP\",\"subCategoryCode\":\"POLO_SHIRT\"}]}"))).isEmpty();
    }
    @Test void compositionGuessCannotBecomeVerifiedFact() throws Exception {
        assertThat(FashionAnnotationGovernance.issues(json.readTree("{\"garments\":[{\"categoryCode\":\"TOP\",\"subCategoryCode\":\"T_SHIRT\",\"composition\":\"100% cotton\"}]}"))).contains("1:UNVERIFIED_COMPOSITION");
        assertThat(FashionAnnotationGovernance.issues(json.readTree("{\"garments\":[]}"))).contains("INVALID_GARMENT_COUNT");
    }
}
