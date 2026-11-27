package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FashionRequestIntentTest {
    @Test
    void recognizesExtractionRegardlessOfChineseWordOrder() {
        assertThat(FashionRequestIntent.parse("提取裤子"))
                .isEqualTo(new FashionRequestIntent(FashionRequestIntent.Action.EXTRACT,
                        FashionRequestIntent.Entity.BOTTOM));
        assertThat(FashionRequestIntent.parse("把这个裤子提取出来"))
                .isEqualTo(new FashionRequestIntent(FashionRequestIntent.Action.EXTRACT,
                        FashionRequestIntent.Entity.BOTTOM));
        assertThat(FashionRequestIntent.parse("把那条牛仔裤弄出来"))
                .isEqualTo(new FashionRequestIntent(FashionRequestIntent.Action.EXTRACT,
                        FashionRequestIntent.Entity.BOTTOM));
    }

    @Test
    void keepsPairingAndExtractionAsDifferentActions() {
        assertThat(FashionRequestIntent.parse("给这件上衣搭配深色裤子").action())
                .isEqualTo(FashionRequestIntent.Action.PAIR);
        assertThat(FashionRequestIntent.parse("把上衣抠出来").action())
                .isEqualTo(FashionRequestIntent.Action.EXTRACT);
    }

    @Test
    void recognizesDescriptionOfTheGarmentInTheCurrentImage() {
        assertThat(FashionRequestIntent.parse("多描述一下这个衣服呗").action())
                .isEqualTo(FashionRequestIntent.Action.INSPECT);
    }

    @Test
    void partialReplacementPrefersTheRequestedSlotOverThePreservedGarment() {
        FashionRequestIntent intent = FashionRequestIntent.parse(
                "我选第二套。保留现在的裤子，只把上衣换成我衣橱里更适合今天通勤的那件。");

        assertThat(intent.entity()).isEqualTo(FashionRequestIntent.Entity.TOP);
    }

    @Test
    void modificationOfTheLowestRatedOutfitTopWinsOverPreservedBottom() {
        FashionRequestIntent intent = FashionRequestIntent.parse(
                "只修改刚才评分最低的第2套上衣，换成我衣橱里正式度更高的衬衫或Polo；"
                        + "裤子、鞋子、人物动作和背景都保持不变，再给我一张效果图。");

        assertThat(intent.entity()).isEqualTo(FashionRequestIntent.Entity.TOP);
    }
}
