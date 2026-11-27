package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FashionSourceBoundaryTest {

    @Test
    void treatsNegatedExternalLanguageAsPersonalWardrobe() {
        assertThat(FashionSourceBoundary.explicitScope(
                "从我的个人衣柜找3套出游搭配，不要使用外部候选"))
                .isEqualTo(FashionSearchScope.PERSONAL_WARDROBE);
        assertThat(FashionSourceBoundary.hasExternalSignal("不要使用外部候选"))
                .isFalse();
    }

    @Test
    void treatsNegatedPersonalLanguageAsExternalCandidate() {
        assertThat(FashionSourceBoundary.explicitScope(
                "不要我衣柜里的，改从外部候选找3套约会穿搭"))
                .isEqualTo(FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(FashionSourceBoundary.hasPersonalSignal("不要我衣柜里的"))
                .isFalse();
    }

    @Test
    void leavesSourceFreeSearchAmbiguous() {
        assertThat(FashionSourceBoundary.explicitScope("帮我找3套约会穿搭"))
                .isEqualTo(FashionSearchScope.AMBIGUOUS);
    }

    @Test
    void recognizesNaturalPersonalGarmentReferences() {
        assertThat(FashionSourceBoundary.hasPersonalSignal("保留我的裤子，再换外部上衣"))
                .isTrue();
        assertThat(FashionSourceBoundary.hasPersonalSignal("用我的上衣配一条外部裤子"))
                .isTrue();
    }

    @Test
    void recognizesNaturalNegationOfThePersonalWardrobe() {
        assertThat(FashionSourceBoundary.explicitScope(
                "我不想用衣柜里的，帮我找外面的夏装"))
                .isEqualTo(FashionSearchScope.EXTERNAL_CANDIDATE);
        assertThat(FashionSourceBoundary.hasPersonalSignal("我不想用衣柜里的"))
                .isFalse();
    }

    @Test
    void recognizesPublicMaterialLibraryAsPublicReference() {
        assertThat(FashionSourceBoundary.explicitScope("公共服装库里的周末搭配"))
                .isEqualTo(FashionSearchScope.PUBLIC_REFERENCE);
        assertThat(FashionSourceBoundary.explicitScope("公共素材库里的白衬衫"))
                .isEqualTo(FashionSearchScope.PUBLIC_REFERENCE);
    }

    @Test
    void negatedPublicReferenceDoesNotForcePublicSearch() {
        assertThat(FashionSourceBoundary.hasPublicReferenceSignal(
                "只看浅色上衣，不要把公共参考算进来。")).isFalse();
    }
}
