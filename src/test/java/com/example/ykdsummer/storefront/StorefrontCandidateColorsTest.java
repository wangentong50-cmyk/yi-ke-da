package com.example.ykdsummer.storefront;
import com.example.ykdsummer.fashion.domain.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class StorefrontCandidateColorsTest {
    FashionExternalCandidate item(String primary,List<String> secondary){return new FashionExternalCandidate("A","fixture","TOP","SHIRT","UNISEX",primary,secondary,List.of(),List.of(),List.of(),"REGULAR","STRIPED",0,"look",1,1,.8,"asset",1,"image/png","path","hash",List.of(),Map.of(),Map.of("estimatedHex","#FF6677","confidence",.95));}
    @Test void primaryAndCatalogAuxiliariesAreSeparatedAndDeduplicated(){var v=StorefrontCandidateColors.of(item("BLACK",List.of("BLACK","WHITE","RED","UNKNOWN")));assertThat(v.swatches().stream().map(StorefrontCandidateColors.Swatch::code)).containsExactly("BLACK","WHITE","RED");assertThat(v.swatches().getFirst().role()).isEqualTo("PRIMARY");assertThat(v.swatches().get(1).role()).isEqualTo("SECONDARY");assertThat(v.swatches().getFirst().hex()).isEqualTo(FashionColorTaxonomy.hex("BLACK")).isNotEqualTo("#FF6677");assertThat(v.target()).isNull();}
    @Test void nearTargetAndActualNeverReplaceEachOther(){var c=item("CYAN",List.of()).withColorMatch(new FashionColorMatch("APPROXIMATE","BLUE","CYAN","LAB_DISTANCE",18d,"偏青",FashionColorTaxonomy.VERSION));var v=StorefrontCandidateColors.of(c);assertThat(v.target().code()).isEqualTo("BLUE");assertThat(v.swatches().getFirst().code()).isEqualTo("CYAN");assertThat(c.colorMatch().mode()).isEqualTo("APPROXIMATE");}
    @Test void unknownColorsAreOmittedAndCustomTargetOnlyUsesValidatedHex(){assertThat(StorefrontCandidateColors.of(item("UNKNOWN",List.of("not a color"))).swatches()).isEmpty();assertThat(StorefrontCandidateColors.swatch("EXACT:#12ABEF","TARGET").hex()).isEqualTo("#12ABEF");assertThat(StorefrontCandidateColors.swatch("url(https://bad.test)","TARGET")).isNull();}
    @Test void allKnownColorNamesHaveReferenceSwatches(){for(var code:FashionColorTaxonomy.shades().keySet()){var s=StorefrontCandidateColors.swatch(code,"PRIMARY");assertThat(s).isNotNull();assertThat(s.hex()).matches("#[0-9A-Fa-f]{6}");assertThat(s.label()).isNotBlank();}}
}
