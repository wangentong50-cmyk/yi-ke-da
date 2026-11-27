package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.config.FashionSemanticProperties;
import com.example.ykdsummer.fashion.domain.SemanticWardrobeMatch;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.persistence.FashionCoreRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

class FashionSemanticSearchServiceTest {

    @Test
    void fillsHardFilteredMatchesOutsideTheSemanticTopKWindow() {
        FashionCoreRepository wardrobe = mock(FashionCoreRepository.class);
        VectorStore vectors = mock(VectorStore.class);
        FashionSemanticSearchService service = new FashionSemanticSearchService(
                wardrobe, vectors, new FashionSemanticProperties());
        String user = "large-wardrobe-user";
        WardrobeSearchCriteria criteria = WardrobeSearchCriteria.from(
                "裤子", "黑色", List.of(), null, null, List.of(), List.of(), null);
        WardrobeItem vectorMatch = wardrobe(901L, "黑色西裤", "TROUSERS", "BLACK");
        WardrobeItem outsideTopK = wardrobe(900L, "黑色宽松长裤", "CASUAL_PANTS", "BLACK");
        WardrobeItem hardMismatch = wardrobe(902L, "白色西裤", "TROUSERS", "WHITE");

        when(wardrobe.resolveUser(user)).thenReturn(new FashionUserScope(77L, user, "instance", null));
        when(wardrobe.activeWardrobeItems(user, 1000))
                .thenReturn(List.of(vectorMatch, outsideTopK, hardMismatch));
        when(vectors.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                new Document("vector-match", "black trousers", Map.of("wardrobeItemId", 901L)),
                new Document("hard-mismatch", "white trousers", Map.of("wardrobeItemId", 902L))));

        List<SemanticWardrobeMatch> result = service.search(user, "黑色裤子", criteria, 2);

        assertThat(result).extracting(match -> match.item().id()).containsExactly(901L, 900L);
        assertThat(result.get(0).score()).isGreaterThanOrEqualTo(0d);
        assertThat(result.get(1).score()).isEqualTo(-1d);
    }

    private static WardrobeItem wardrobe(long id, String name, String category, String color) {
        Instant now = Instant.now();
        return new WardrobeItem(id, 77L, "instance", name, "BOTTOM", category, color,
                List.of(), List.of("CASUAL"), "REGULAR", "SOLID", List.of("SUMMER"),
                List.of("COMMUTE"), "COTTON", "ACTIVE", "SUCCEEDED", 1, BigDecimal.ONE,
                "USER_CONFIRMED", "", "1.0.0", "{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"COMPLETE\"}}", now, now);
    }
}
