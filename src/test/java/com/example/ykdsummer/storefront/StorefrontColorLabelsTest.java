package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import java.util.Map;
import org.junit.jupiter.api.Test;

class StorefrontColorLabelsTest {
    @Test void fineColorTagsAndFeedbackNamesUseUnderstandableChineseLabels() {
        Map.of("CHERRY_BLOSSOM_PINK","樱花粉","DIAMOND_PINK","钻石粉","DARK_PINK","深粉色",
            "CYAN","青色","BRIGHT_RED","大红色","LIGHT_PURPLE","浅紫色").forEach((code,label)->
            assertThat(StorefrontCandidateFeedbackService.label("COLOR",code)).isEqualTo(label));
        assertThat(StorefrontCandidateFeedbackService.label("COLOR","BLUE")).isEqualTo("蓝色");
        assertThat(StorefrontCandidateFeedbackService.label("COLOR","EXACT_BLUE")).isEqualTo("蓝色");
    }
}
