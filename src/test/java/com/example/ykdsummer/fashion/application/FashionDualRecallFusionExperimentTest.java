package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.SemanticReferenceGarmentMatch;
import java.util.List;
import org.junit.jupiter.api.Test;

class FashionDualRecallFusionExperimentTest {
    @Test
    void rrfAdmissionChangesMembershipButPreservesOriginalVectorScore() {
        var resolved = FashionQueryIntentResolver.resolve(
                new FashionProductSearch(null, "TOP", null, null, null, null, null, null, 2),
                FashionSearchScope.EXTERNAL_CANDIDATE);
        var a = match(1, "TOP", .90);
        var bOriginal = match(2, "TOP", .85);
        var c = match(3, "TOP", .80);
        var bKnowledge = new SemanticReferenceGarmentMatch(bOriginal.look(), bOriginal.garment(), .95);
        var d = match(4, "TOP", .93);
        var wrongCategory = match(5, "BOTTOM", .99);

        var result = FashionDualRecallFusionExperiment.shortlist(
                List.of(a, bOriginal, c), List.of(bKnowledge, d, wrongCategory), resolved, "TOP", 2);

        assertThat(result.eligibleUnion()).isEqualTo(4);
        assertThat(result.trimmed()).isEqualTo(2);
        assertThat(result.overlapAdmitted()).isEqualTo(1);
        assertThat(result.admitted()).extracting(m -> m.look().id()).containsExactly(2L, 1L);
        assertThat(result.admitted().getFirst().score()).isEqualTo(.85);
        assertThat(result.ranking().getFirst().originalRank()).isEqualTo(2);
        assertThat(result.ranking().getFirst().knowledgeRank()).isEqualTo(1);
        assertThat(result.ranking().getFirst().rrfScore()).isEqualTo(1d / 62d + 1d / 61d);
        assertThat(result.ranking().getFirst().businessVectorScore()).isEqualTo(.85);
        assertThat(result.ranking().get(2).businessVectorScore()).isEqualTo(.93 * .95);
        assertThat(result.ranking().get(2).admitted()).isFalse();
        assertThat(FashionDualRecallFusionExperiment.shortlist(
                List.of(a, bOriginal, c), List.of(bKnowledge, d), resolved, "TOP", 4)
                .admitted()).extracting(m -> m.look().id()).containsExactly(2L, 1L, 4L, 3L);
    }

    private static SemanticReferenceGarmentMatch match(long id, String category, double score) {
        FashionReferenceLook look = mock(FashionReferenceLook.class);
        FashionReferenceGarment garment = mock(FashionReferenceGarment.class);
        when(look.id()).thenReturn(id);
        when(look.referenceCode()).thenReturn("look-" + id);
        when(garment.itemIndex()).thenReturn(1);
        when(garment.categoryCode()).thenReturn(category);
        when(garment.subCategoryCode()).thenReturn("TOP".equals(category) ? "SHIRT" : "TROUSERS");
        return new SemanticReferenceGarmentMatch(look, garment, score);
    }
}
