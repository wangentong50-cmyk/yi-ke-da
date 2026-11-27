package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class FashionFollowUpIntentTest {

    @Test
    void recognizesNaturalQuantifiedReplacementAndPreviousResultRejection() {
        assertThat(FashionFollowUpIntent.requestsReplacement(
                "这几套我不太喜欢，还是从我的衣柜里换3套别的，刚才看过的不要再给我。"))
                .isTrue();
        assertThat(FashionFollowUpIntent.requestsReplacement("再给我找三套其他的"))
                .isTrue();
        assertThat(FashionFollowUpIntent.requestsReplacement("重新推荐两套"))
                .isTrue();
        assertThat(FashionFollowUpIntent.requestsReplacement("之前展示过的不要重复"))
                .isTrue();
    }

    @Test
    void doesNotTreatStatusQuestionsOrGenericDislikesAsReplacement() {
        assertThat(FashionFollowUpIntent.requestsReplacement("刚才那套换装结果怎么样？"))
                .isFalse();
        assertThat(FashionFollowUpIntent.requestsReplacement("重新开始个人衣柜三套测试"))
                .isFalse();
        assertThat(FashionFollowUpIntent.requestsReplacement("我不喜欢牛仔裤"))
                .isFalse();
    }

    @Test
    void recognizesNaturalSlotReplacementWording() {
        assertThat(FashionFollowUpIntent.requestsReplacement(
                "人物动作和裤子都保留，只把上衣换成我衣柜里的灰色格纹Polo衫"))
                .isTrue();
        assertThat(FashionFollowUpIntent.requestsReplacement(
                "这次只换下装，其他部分保持上一张不变"))
                .isTrue();
    }
}
