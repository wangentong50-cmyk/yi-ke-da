package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.fashion.domain.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import static org.assertj.core.api.Assertions.*;

class PhotoPixelColorObserverTest {
    @Test void blackPatchIsCompatibleWithBlackWhiteStripedShirtAndRedPrint()throws Exception {
        var bytes=pixels("#191719");var base=garment("MULTICOLOR",region());var e=base.evidence();e=new PhotoGarmentEvidence(e.visionColor(),e.visionCategory(),e.visionFit(),e.subCategory(),e.colorConfidence(),e.categoryConfidence(),e.polygon(),e.regionSource(),null,e.state(),e.reason(),e.effectiveSource(),"BLACK",List.of("WHITE","RED"),null);
        var g=new TemporaryGarmentImageAnalyzer.Garment("g","TOP","MULTICOLOR","STRIPED","黑白条纹，红色图案","",BigDecimal.ONE,"LOOSE",new BigDecimal(".7"),e);var observed=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),g,false);
        assertThat(observed.color()).isEqualTo("BLACK");assertThat(observed.pattern()).isEqualTo("STRIPED");assertThat(observed.evidence().state()).isEqualTo("READY");assertThat(observed.evidence().visionSecondaryColors()).containsExactly("WHITE","RED");assertThat(observed.evidence().confirmationFields()).isEmpty();assertThat(observed.evidence().effectiveSource()).isEqualTo("VISION_WITH_PARTIAL_PIXEL_SUPPORT");
    }
    @Test void statedPaletteCannotExcuseAnUnrelatedBrownBackgroundPatch()throws Exception {
        var bytes=pixels(FashionColorTaxonomy.hex("BROWN"));var base=garment("MULTICOLOR",region());var e=base.evidence();e=new PhotoGarmentEvidence(e.visionColor(),e.visionCategory(),e.visionFit(),e.subCategory(),e.colorConfidence(),e.categoryConfidence(),e.polygon(),e.regionSource(),null,e.state(),e.reason(),e.effectiveSource(),"BLUE",List.of("WHITE"),null);
        var g=new TemporaryGarmentImageAnalyzer.Garment("g","TOP","MULTICOLOR","STRIPED","蓝白条纹","",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,e);var observed=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),g,false);assertThat(observed.evidence().pending()).isTrue();assertThat(observed.evidence().confirmationFields()).containsExactly("COLOR");
    }
    @Test void unreliableCategoryDoesNotAskUserToReconfirmAnAgreedColor()throws Exception {
        var bytes=pixels(FashionColorTaxonomy.hex("BLUE"));var base=garment("BLUE",region());var e=base.evidence();e=new PhotoGarmentEvidence(e.visionColor(),"TOP",e.visionFit(),e.subCategory(),BigDecimal.ONE,new BigDecimal(".4"),e.polygon(),e.regionSource(),null,e.state(),e.reason(),e.effectiveSource());var g=new TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLUE","SOLID","上衣","",new BigDecimal(".4"),"REGULAR",BigDecimal.ONE,e);var observed=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),g,false);assertThat(observed.evidence().confirmationFields()).containsExactly("CATEGORY");assertThat(observed.color()).isEqualTo("BLUE");
    }
    static java.util.stream.Stream<String> colors(){return FashionColorTaxonomy.shades().keySet().stream();}
    static List<List<Double>> region(){return List.of(List.of(.1,.1),List.of(.8,.1),List.of(.8,.7),List.of(.1,.7));}
    static TemporaryGarmentImageAnalyzer.Garment garment(String color,List<List<Double>> points){
        var e=new PhotoGarmentEvidence(color,"TOP","REGULAR","SHIRT",new BigDecimal(".95"),new BigDecimal(".95"),points,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","","UNRESOLVED");
        return new TemporaryGarmentImageAnalyzer.Garment("g","TOP",color,"SOLID","衣物","",new BigDecimal(".95"),"REGULAR",new BigDecimal(".95"),e);
    }
    static byte[] pixels(String hex)throws Exception {var img=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);int rgb=Integer.parseInt(hex.substring(1),16);for(int y=0;y<100;y++)for(int x=0;x<100;x++)img.setRGB(x,y,rgb);var out=new ByteArrayOutputStream();ImageIO.write(img,"png",out);return out.toByteArray();}
    @ParameterizedTest @MethodSource("colors") void everyCanonicalShadeHasIndependentPixelEvidence(String color)throws Exception {
        var bytes=pixels(FashionColorTaxonomy.hex(color));var observed=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment(color,region()),false);
        assertThat(observed.evidence().state()).isEqualTo("READY");assertThat(observed.color()).isEqualTo(color);
        assertThat(observed.evidence().pixels().path("primaryHex").asText()).isEqualTo(FashionColorTaxonomy.hex(color));
        assertThat(observed.evidence().regionSource()).isEqualTo("MODEL_PROPOSED_REGION");
        assertThat(observed.evidence().pixels().path("sourceSha256").asText()).isEqualTo(LocalImageAssetStore.sha256(bytes));
    }
    @Test void basicBlueAcceptsReliableNavyWithinTheSameFamilyAndExplainsTone()throws Exception {var bytes=pixels(FashionColorTaxonomy.hex("NAVY"));var g=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("BLUE",region()),false);assertThat(g.evidence().state()).isEqualTo("READY");assertThat(g.color()).isEqualTo("BLUE");assertThat(g.evidence().reason()).contains("色族");}
    @Test void cyanPixelsCannotSilentlyOverrideVisionBlue()throws Exception {var bytes=pixels(FashionColorTaxonomy.hex("CYAN"));var g=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("BLUE",region()),false);assertThat(g.color()).isEqualTo("BLUE");assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().pixels().path("observedNearestCode").asText()).isEqualTo("CYAN");}
    @Test void missingHugeCrossingAndOutOfBoundsRegionsDoNotBecomeFullImageColor()throws Exception {
        var bytes=pixels("#386CC7");for(var points:List.of(List.<List<Double>>of(),List.of(List.of(0d,0d),List.of(1d,0d),List.of(1d,1d),List.of(0d,1d)),List.of(List.of(.1,.1),List.of(.8,.8),List.of(.1,.8),List.of(.8,.1)),List.of(List.of(-.1,.1),List.of(.3,.1),List.of(.3,.3)))){
            var g=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("BLUE",points),false);assertThat(g.evidence().pending()).isTrue();assertThat(g.evidence().pixels().has("primaryHex")).isFalse();
        }
    }
    @Test void damagedImageAndClippedWhitePixelsRequireAChoice()throws Exception {for(var bytes:List.of(new byte[]{1,2,3},pixels("#FFFFFF"))){var g=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("WHITE",region()),false);assertThat(g.evidence().pending()).isTrue();}}
    @Test void overlappingGarmentsCannotBothAcquireReliableColor()throws Exception {var bytes=pixels("#386CC7");var a=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("BLUE",region()),false);var b=new TemporaryGarmentImageAnalyzer.Garment("other","BOTTOM",a.color(),a.pattern(),"","",a.confidence(),a.fit(),a.fitConfidence(),a.evidence());assertThat(PhotoPixelColorObserver.checkOverlaps(List.of(a,b))).allSatisfy(g->assertThat(g.evidence().pending()).isTrue());}
    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void shadingIsNotMistakenForMultipleColorFamilies(boolean trulyMulticolor)throws Exception {
        var image=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);for(int y=0;y<100;y++)for(int x=0;x<100;x++)image.setRGB(x,y,x<45?(trulyMulticolor?0xC93B3B:0x888888):(trulyMulticolor?0x386CC7:0x505050));var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);var bytes=out.toByteArray();var g=PhotoPixelColorObserver.observe(bytes,LocalImageAssetStore.sha256(bytes),garment("MULTICOLOR",region()),false);assertThat(g.evidence().pending()).isEqualTo(!trulyMulticolor);
    }
    @Test void legacyGarmentCannotAcquireAnInventedPixelQualification(){var legacy=new TemporaryGarmentImageAnalyzer.Garment("g","TOP","BLUE","SOLID","","",BigDecimal.ONE);assertThat(PhotoPixelColorObserver.observe(new byte[]{1},"a".repeat(64),legacy,false).evidence()).isNull();}
}
