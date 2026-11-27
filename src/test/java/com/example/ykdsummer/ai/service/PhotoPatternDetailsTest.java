package com.example.ykdsummer.ai.service;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class PhotoPatternDetailsTest{
 @Test void colorConfirmationPreservesStripesAndIndependentOverlay()throws Exception{var json=new ObjectMapper();var details=PhotoPatternDetails.read(json.readTree("{\"direction\":\"HORIZONTAL\",\"density\":\"FINE\",\"overlayPatterns\":[\"PRINTED\"],\"overlayDescription\":\"红白图案\",\"confidence\":0.9}"),"STRIPED");var e=new PhotoGarmentEvidence("BLACK","TOP","LOOSE","",BigDecimal.ONE,BigDecimal.ONE,List.of(),"MODEL",null,"NEEDS_CONFIRMATION","","UNRESOLVED").patterns(details);assertThat(e.decided("USER_CONFIRMED","颜色确认").patternDetails()).isEqualTo(details);assertThat(PhotoPatternDetails.describe(e.patternDetails())).contains("横向细条纹","红白图案");}
 @Test void unrecognizedDirectionAndWeakPrintCannotBecomeRecommendationFact()throws Exception{var details=PhotoPatternDetails.read(new ObjectMapper().readTree("{\"direction\":\"invented\",\"overlayPatterns\":[\"hidden-brand\"],\"confidence\":0.2}"),"STRIPED");assertThat(details.path("direction").asText()).isEqualTo("UNKNOWN");assertThat(PhotoPatternDetails.describe(details)).isEmpty();}
}
