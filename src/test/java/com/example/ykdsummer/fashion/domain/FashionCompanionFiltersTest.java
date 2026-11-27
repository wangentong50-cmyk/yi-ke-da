package com.example.ykdsummer.fashion.domain;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class FashionCompanionFiltersTest {
    @Test void broadBlueExclusionRejectsCatalogShadesWithoutBroadeningSpecificShadeFeedback(){
        var f=new FashionCompanionFilters("","","","","",Map.of("COLOR",List.of("BLUE")),Map.of());
        for(String color:List.of("BLUE","NAVY","DARK_BLUE","LIGHT_BLUE","SKY_BLUE","BLUE_GRAY","DENIM_BLUE"))
            assertThat(f.accepts(garment(color,"REGULAR","CASUAL","SOLID","DENIM_LOOK"))).as(color).isFalse();
        assertThat(f.accepts(garment("GRAY","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isTrue();
        assertThat(new FashionCompanionFilters("","","","","",Map.of("COLOR",List.of("NAVY")),Map.of())
            .accepts(garment("LIGHT_BLUE","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isTrue();
    }
    FashionExternalCandidate garment(String color,String fit,String style,String pattern,String appearance){
        return new FashionExternalCandidate("code","裤子","BOTTOM","JEANS","UNISEX",color,List.of(),List.of(style),List.of("SPRING"),List.of(),fit,pattern,0,"look",1,1,.9,"asset",1,"image/png","","hash",List.of(appearance),Map.of("LEG_SHAPE","STRAIGHT"));
    }
    @Test void allExplicitVisibleConditionsMustHoldTogether(){
        var f=new FashionCompanionFilters("BLUE","REGULAR","CASUAL","SOLID","DENIM_LOOK",Map.of("COLOR_TONE",List.of("LIGHT")),Map.of("LEG_SHAPE","STRAIGHT"));
        assertThat(f.accepts(garment("BLUE","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isTrue();
        assertThat(f.accepts(garment("BLACK","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isFalse();
        assertThat(f.accepts(garment("BLUE","LOOSE","CASUAL","SOLID","DENIM_LOOK"))).isFalse();
        assertThat(f.accepts(garment("BLUE","REGULAR","FORMAL","SOLID","DENIM_LOOK"))).isFalse();
        assertThat(f.accepts(garment("BLUE","REGULAR","CASUAL","PRINTED","DENIM_LOOK"))).isFalse();
        assertThat(f.accepts(garment("BLUE","REGULAR","CASUAL","SOLID","GLOSSY"))).isFalse();
    }
    @Test void unseenPhysicalPropertiesAreNotAcceptedAsAppearance(){
        assertThatThrownBy(()->new FashionCompanionFilters("","","","","COTTON",Map.of(),Map.of())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void negativeColorConditionsCannotBeVerifiedAgainstUnknownColors(){
        for(String dimension:List.of("COLOR","COLOR_TONE")){
            var f=new FashionCompanionFilters("","","","","",Map.of(dimension,List.of("COLOR".equals(dimension)?"BLACK":"DARK")),Map.of());
            assertThat(f.accepts(garment("UNKNOWN","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isFalse();
            assertThat(f.accepts(garment("BLUE","REGULAR","CASUAL","SOLID","DENIM_LOOK"))).isTrue();
        }
    }
}
