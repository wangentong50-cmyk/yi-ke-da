package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.filter.Filter;

class FashionQdrantFiltersTest {
    @Test void nativeConverterKeepsCategoryUnionAndSourceBoundary() throws Exception {
        var filter=convert("scope == 'PUBLIC_REFERENCE' && entityType == 'REFERENCE_GARMENT' && ((categoryCode == 'TOP' || subCategoryCode == 'SHIRT') || (subCategoryCode == 'POLO' || subCategoryCode == 'POLO_SHIRT'))");
        assertThat(matches(filter, Map.of("scope","PUBLIC_REFERENCE","entityType","REFERENCE_GARMENT","categoryCode","TOP","subCategoryCode","T_SHIRT"))).isTrue();
        assertThat(matches(filter, Map.of("scope","PUBLIC_REFERENCE","entityType","REFERENCE_GARMENT","categoryCode","BOTTOM","subCategoryCode","TROUSERS"))).isFalse();
        assertThat(matches(filter, Map.of("scope","PRIVATE_WARDROBE","entityType","REFERENCE_GARMENT","categoryCode","TOP","subCategoryCode","SHIRT"))).isFalse();
    }

    @Test void groupedNegativeAndColorAlternativesKeepTheirMeaning() throws Exception {
        var filter=convert("scope == 'PUBLIC_REFERENCE' && (colorPrimary == 'WHITE' || colorPrimary == 'OFF_WHITE') && NOT (subCategoryCode == 'SHORTS' || subCategoryCode == 'DENIM_SHORTS')");
        assertThat(matches(filter, Map.of("scope","PUBLIC_REFERENCE","colorPrimary","WHITE","subCategoryCode","SHIRT"))).isTrue();
        assertThat(matches(filter, Map.of("scope","PUBLIC_REFERENCE","colorPrimary","OFF_WHITE","subCategoryCode","SHORTS"))).isFalse();
        assertThat(matches(filter, Map.of("scope","PUBLIC_REFERENCE","colorPrimary","BLACK","subCategoryCode","SHIRT"))).isFalse();
    }

    private static io.qdrant.client.grpc.Points.Filter convert(String text) throws Exception {
        // Exercise the exact installed Spring AI converter, including its wire
        // filter structure, rather than testing only our expression text.
        var type=Class.forName("org.springframework.ai.vectorstore.qdrant.QdrantFilterExpressionConverter");
        var constructor=type.getDeclaredConstructor(); constructor.setAccessible(true);
        var method=type.getDeclaredMethod("convertExpression",Filter.Expression.class); method.setAccessible(true);
        return (io.qdrant.client.grpc.Points.Filter)method.invoke(constructor.newInstance(),FashionQdrantFilters.expression(text));
    }

    private static boolean matches(io.qdrant.client.grpc.Points.Filter filter, Map<String,String> payload) {
        return filter.getMustList().stream().allMatch(c->condition(c,payload))
            && (filter.getShouldCount()==0 || filter.getShouldList().stream().anyMatch(c->condition(c,payload)))
            && filter.getMustNotList().stream().noneMatch(c->condition(c,payload));
    }
    private static boolean condition(io.qdrant.client.grpc.Points.Condition condition,Map<String,String> payload) {
        if(condition.hasFilter())return matches(condition.getFilter(),payload);
        if(condition.hasField())return condition.getField().getMatch().getKeyword().equals(payload.get(condition.getField().getKey()));
        throw new AssertionError("Unexpected wire condition: "+condition);
    }
}
