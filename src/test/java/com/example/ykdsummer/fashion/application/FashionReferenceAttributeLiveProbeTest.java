package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Read-only live probe for the structured attributes used by exact retrieval. */
@EnabledIfEnvironmentVariable(named = "FASHION_RECALL_EVAL", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionReferenceAttributeLiveProbeTest {
    @Autowired private FashionReferenceRepository repository;

    @Test
    void reportsSilhouetteAndLengthValuesWithoutWritingTheDatabase() {
        var garments = repository.activeLooks(2000).stream()
                .flatMap(look -> look.garments().stream()).toList();
        Map<String, Long> silhouettes = garments.stream().map(FashionReferenceGarment::silhouetteCode)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        Map<String, Long> lengths = garments.stream().map(FashionReferenceGarment::lengthCode)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        long straightBottoms = garments.stream()
                .filter(garment -> "BOTTOM".equals(garment.categoryCode()))
                .filter(garment -> "STRAIGHT".equals(garment.silhouetteCode()))
                .count();
        System.err.printf("[fashion-attributes] garments=%d silhouettes=%s lengths=%s straightBottoms=%d%n",
                garments.size(), silhouettes, lengths, straightBottoms);
        assertThat(garments).isNotEmpty();
    }
}
