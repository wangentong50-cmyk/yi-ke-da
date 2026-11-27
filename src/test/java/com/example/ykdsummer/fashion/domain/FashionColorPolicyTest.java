package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.Test;

class FashionColorPolicyTest {
    @Test void commonSpokenCharcoalSpellingKeepsTheSameShadeWithoutRewritingCustomerTranscript() {
        assertThat(FashionColorTaxonomy.code("碳灰色")).isEqualTo("CHARCOAL");
        assertThat(FashionColorTaxonomy.code("炭灰")).isEqualTo("CHARCOAL");
        assertThat(FashionAttributeNormalizer.token("碳灰")).isEqualTo("CHARCOAL");
        assertThat(FashionColorTaxonomy.code("深灰色")).isEqualTo("DARK_GRAY");
    }
    @Test void ciede2000MatchesEveryOriginalSharmaReferencePair() throws Exception {
        try(var input=getClass().getResourceAsStream("/fashion/ciede2000-sharma-test-data.txt")) {
            assertThat(input).isNotNull();int checked=0;
            for(String line:new String(input.readAllBytes(),StandardCharsets.UTF_8).split("\\R")) {
                if(line.isBlank())continue;
                double[] v=Arrays.stream(line.trim().split("\\s+")).mapToDouble(Double::parseDouble).toArray();
                assertThat(FashionColorDistance.deltaE(new double[]{v[0],v[1],v[2]},new double[]{v[3],v[4],v[5]}))
                    .as("official reference pair %s",++checked).isCloseTo(v[6],within(.0001));
            }
            assertThat(checked).isEqualTo(34);
        }
    }
    @Test void srgbConversionUsesD65AndDoesNotTreatEightBitLabAsPhysicalCoordinates() {
        assertThat(FashionColorDistance.lab("#FFFFFF")[0]).isCloseTo(100,within(.001));
        assertThat(FashionColorDistance.lab("#000000")[0]).isZero();
        assertThat(FashionColorDistance.deltaE("#386CC7","#386CC7")).isZero();
        assertThatThrownBy(()->FashionColorDistance.lab("blue")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void allBasicFamiliesIncludeTheirShadesAndNamedShadesRemainSpecific() {
        Map.of("RED","BURGUNDY","YELLOW","MUSTARD","BLUE","NAVY","WHITE","OFF_WHITE","PURPLE","LIGHT_PURPLE",
            "PINK","CHERRY_BLOSSOM_PINK","BLACK","BLACK","GREEN","OLIVE").forEach((base,shade)->{
                assertThat(FashionColorTaxonomy.matches(base,shade)).as(base).isTrue();
                assertThat(FashionVisualFeatures.excludedColorMatches(base,shade)).as("exclude "+base).isTrue();
            });
        assertThat(FashionColorTaxonomy.matches("NAVY","LIGHT_BLUE")).isFalse();
        assertThat(FashionColorTaxonomy.matches("LIGHT_BLUE","BLUE")).isFalse();
        assertThat(FashionColorTaxonomy.matches("EXACT:BLUE","NAVY")).isFalse();
        assertThat(FashionAttributeNormalizer.token("樱花粉")).isEqualTo("CHERRY_BLOSSOM_PINK");
        assertThat(FashionAttributeNormalizer.token("钻石粉")).isEqualTo("DIAMOND_PINK");
        assertThat(FashionAttributeNormalizer.token("大红")).isEqualTo("BRIGHT_RED");
    }
    @Test void cyanAndPinkAlternativesCarryExplicitProvenanceAndWrongFamiliesStayOut() {
        String cyanEvidence="{\"colorProfile\":{\"status\":\"ACCEPTED\",\"sourceType\":\"ORIGINAL_REGION_PIXELS\",\"colorSpace\":\"sRGB_D65\",\"primaryHex\":\"#4C96AA\"}}";
        var cyan=FashionColorPolicy.approximate("BLUE","CYAN",cyanEvidence,30).orElseThrow();
        assertThat(cyan.approximate()).isTrue();assertThat(cyan.basis()).isEqualTo("ORIGINAL_REGION_PIXELS_TO_PALETTE_REFERENCE");
        assertThat(cyan.forTarget("BLUE")).isTrue();assertThat(cyan.forTarget("RED")).isFalse();
        assertThat(FashionColorPolicy.approximate("CHERRY_BLOSSOM_PINK","DARK_PINK","{}",30)).isEmpty();
        assertThat(FashionColorPolicy.approximate("DIAMOND_PINK","DARK_PINK","{}",30)).isEmpty();
        assertThat(FashionColorPolicy.approximate("BLUE","RED","{}",50)).isEmpty();
        assertThat(FashionColorPolicy.approximate("BLACK","WHITE","{}",50)).isEmpty();
        assertThat(FashionColorPolicy.approximate("BLUE","CYAN","{}",.1)).isEmpty();
        assertThat(FashionColorPolicy.approximate("BLUE","UNKNOWN","{}",30)).isEmpty();
    }
    @Test void uncertaintyAndIncompleteSecondaryEvidenceCannotBecomeHardPass() {
        assertThat(FashionColorPolicy.evidenceUsable("{\"colorProfile\":{\"status\":\"CONFLICT\"}}")).isFalse();
        assertThat(FashionColorPolicy.negativeEvidenceUsable("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"UNKNOWN\"}}")).isFalse();
        assertThat(FashionColorPolicy.negativeEvidenceUsable("{\"colorProfile\":{\"status\":\"ACCEPTED\",\"secondaryCoverage\":\"CONFIRMED_EMPTY\"}}")).isTrue();
        assertThat(FashionColorPolicy.approximate("BLUE","CYAN","{\"colorProfile\":{\"status\":\"CONFLICT\"}}",30)).isEmpty();
    }
}
