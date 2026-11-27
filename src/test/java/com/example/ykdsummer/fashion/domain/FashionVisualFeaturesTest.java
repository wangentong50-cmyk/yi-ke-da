package com.example.ykdsummer.fashion.domain;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class FashionVisualFeaturesTest {
    @Test void physicalPropertiesDoNotBecomeVisualEvidence(){
        assertThat(FashionVisualFeatures.appearance("{\"materialCodes\":[\"COTTON\"],\"fabricProperties\":{\"breathability\":\"HIGH\",\"stretch\":\"HIGH\",\"thickness\":\"THIN\"}}" )).isEmpty();
    }
    @Test void knownObservableAnnotationIsReusable(){
        assertThat(FashionVisualFeatures.appearance("{\"fabricProperties\":{\"texture\":[\"DENIM_TEXTURE\"],\"sheen\":\"MATTE\",\"drape\":\"LOW\"}}"))
                .containsExactly("DENIM_LOOK","MATTE","STRUCTURED");
    }
    @Test void uncertainAndUnknownAreNotInvented(){
        assertThat(FashionVisualFeatures.appearance("{\"fabricProperties\":{\"texture\":[\"KNITTED\"],\"sheen\":\"MATTE\"},\"uncertainFields\":[\"fabricProperties\"]}" )).isEmpty();
        assertThat(FashionVisualFeatures.appearance("not-json")).isEmpty();
    }
    @Test void explicitEmptyAnnotationDoesNotFallBackToOlderInference(){
        assertThat(FashionVisualFeatures.appearance("{\"fabricAppearanceTags\":[],\"fabricProperties\":{\"sheen\":\"MATTE\"}}" )).isEmpty();
    }
    @Test void malformedLegacyLengthCannotCreateAnInvalidFeedbackAttribute(){
        var garment=org.mockito.Mockito.mock(FashionReferenceGarment.class);
        org.mockito.Mockito.when(garment.categoryCode()).thenReturn("TOP");
        org.mockito.Mockito.when(garment.lengthCode()).thenReturn("LONG_SLEEVE");
        org.mockito.Mockito.when(garment.sleeveCode()).thenReturn("LONG_SLEEVE");
        org.mockito.Mockito.when(garment.silhouetteCode()).thenReturn("H_LINE");
        assertThat(FashionVisualFeatures.shape(garment)).doesNotContainKey("LENGTH").containsEntry("SLEEVE","LONG_SLEEVE").containsEntry("SILHOUETTE","H_LINE");
    }
}
