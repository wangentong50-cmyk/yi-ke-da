package com.example.ykdsummer.ai.service;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PhotoGarmentTargetSelectorTest {
    @Test void namedShadeBetweenDemonstrativeAndGarmentStillSelectsTheSource(){var result=PhotoGarmentTargetSelector.select(List.of(g("TOP"),g("BOTTOM")),"用这件酒红色的上衣搭配蓝色裤子");assertThat(result.getFirst().evidence().pending()).isTrue();assertThat(result.get(1).evidence().state()).isEqualTo("IGNORED");assertThat(PhotoGarmentTargetSelector.hasFineSourceColor(result.getFirst(),"找酒红裤子搭配这个上衣")).isFalse();assertThat(PhotoGarmentTargetSelector.hasFineSourceColor(result.getFirst(),"用这件酒红上衣搭配裤子")).isTrue();}
    private static TemporaryGarmentImageAnalyzer.Garment g(String category){var e=new PhotoGarmentEvidence("BLUE",category,"UNKNOWN","",BigDecimal.ONE,BigDecimal.ONE,List.of(),"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","区域不足","UNRESOLVED");return new TemporaryGarmentImageAnalyzer.Garment(category,category,"BLUE","SOLID","","",BigDecimal.ONE,"UNKNOWN",BigDecimal.ZERO,e);}
    @Test void matchingAnExplicitTopDoesNotAskAboutExistingPantsShoesOrBag(){var result=PhotoGarmentTargetSelector.select(List.of(g("TOP"),g("BOTTOM"),g("SHOES"),g("BAG")),"帮我给这个上衣搭配裤子");assertThat(result.getFirst().evidence().pending()).isTrue();assertThat(result.subList(1,4)).allSatisfy(g->assertThat(g.evidence().state()).isEqualTo("IGNORED"));assertThat(PhotoPixelColorObserver.checkOverlaps(result).subList(1,4)).allSatisfy(g->assertThat(g.evidence().state()).isEqualTo("IGNORED"));}
    @Test void desiredNewTopDoesNotOverrideExplicitExistingPants(){var result=PhotoGarmentTargetSelector.select(List.of(g("TOP"),g("BOTTOM")),"找蓝色上衣，搭配这条裤子");assertThat(result.getFirst().evidence().state()).isEqualTo("IGNORED");assertThat(result.get(1).evidence().pending()).isTrue();}
    @Test void unknownOrMultipleSourceGarmentsRequireTheOriginalChoice(){for(var prompt:List.of("找蓝色上衣","保留上衣和这条裤子","用这件连衣裙搭配")){var result=PhotoGarmentTargetSelector.select(List.of(g("TOP"),g("BOTTOM")),prompt);assertThat(result).allSatisfy(g->assertThat(g.evidence().pending()).isTrue());}assertThat(PhotoGarmentTargetSelector.sourceColor(g("TOP"),"用这件黑色上衣和这件白色上衣搭配裤子")).isEmpty();}
}
