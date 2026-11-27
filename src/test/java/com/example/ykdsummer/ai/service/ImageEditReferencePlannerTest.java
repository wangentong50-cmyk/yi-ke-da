package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class ImageEditReferencePlannerTest {

    @Test
    void movesExplicitPersonTemplateToProviderFirstWithoutChangingOrdinalMeaning() {
        List<String> assets = List.of("pants", "person", "top");

        ImageEditReferencePlanner.Plan plan = ImageEditReferencePlanner.plan(
                assets,
                "用第3张图片里的上衣，换到第2张图片的人物身上；第1张图片里的裤子保持不变。保持第2张图片的人物脸、动作和背景不变。");

        assertThat(plan.primaryOrdinal()).isEqualTo(2);
        assertThat(plan.primaryAssetId()).isEqualTo("person");
        assertThat(plan.providerAssetIds()).containsExactly("person", "pants", "top");
        assertThat(plan.manifest()).contains("供应商第1张=原始第2张").contains("主体/人物基准")
                .contains("供应商第2张=原始第1张").contains("供应商第3张=原始第3张");
    }

    @Test
    void keepsOriginalOrderWhenNoSubjectAnchorIsExplicit() {
        ImageEditReferencePlanner.Plan plan = ImageEditReferencePlanner.plan(
                List.of("first", "second"), "把两张图合成一张，保留两张图的主要内容");

        assertThat(plan.primaryOrdinal()).isZero();
        assertThat(plan.providerAssetIds()).containsExactly("first", "second");
        assertThat(plan.primaryAssetId()).isEqualTo("first");
    }

    @Test
    void recognizesPersonBaseRoleAfterModelRephrasesTheInstruction() {
        ImageEditReferencePlanner.Plan plan = ImageEditReferencePlanner.plan(
                List.of("pants", "person", "top"),
                "以第2张图片为人物底图，保持该人物身份不变，并换上第3张图片中的上衣");

        assertThat(plan.primaryOrdinal()).isEqualTo(2);
        assertThat(plan.providerAssetIds()).containsExactly("person", "pants", "top");
    }
}
