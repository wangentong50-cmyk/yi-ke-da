package com.example.ykdsummer.fashion.tool;

import com.example.ykdsummer.storefront.StorefrontQuotedOutfitService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class QuotedOutfitPreparationFailureTest {
    @Test void anUnavailableAppearanceReviewStopsWithoutRequestingDifferentToolsOrGarments()throws Exception {
        var service=mock(StorefrontQuotedOutfitService.class);
        when(service.searchCompanions(3,false)).thenThrow(new StorefrontQuotedOutfitService.OriginalGarmentPreparationUnavailable("原衣物外观核对暂不可用"));
        var result=new ObjectMapper().readTree(new QuotedOutfitTools(service).search(3,false));
        assertThat(result.path("error").asText()).isEqualTo("ORIGINAL_GARMENT_PREPARATION_UNAVAILABLE");
        assertThat(result.path("recovery").asText()).isEqualTo("STOP");
        assertThat(result.path("executed").asBoolean()).isFalse();
        assertThat(result.path("message").asText()).contains("外观核对");
        assertThat(result.toString()).doesNotContain("resolve_quoted_garments","REQUEST_REPLAN");
        verify(service).searchCompanions(3,false);verifyNoMoreInteractions(service);
    }
}
