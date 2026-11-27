package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class OutfitRecommendationRequestTest {
    @Test
    void preservesUserFacingTenAndCapsInternalExpansionAtFifty() {
        assertThat(request(10).maxResults()).isEqualTo(10);
        assertThat(request(50).maxResults()).isEqualTo(50);
        assertThat(request(51).maxResults()).isEqualTo(50);
    }

    private static OutfitRecommendationRequest request(int limit) {
        return new OutfitRecommendationRequest(
                "user", 0L, List.of(), List.of(), "", List.of(), "", limit);
    }
}
