package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class StorefrontGuideUiPolicyTest {
    @Test void verifiedComplementKeepsWholeTrialAndOffersPreciselyNamedSingleTrial() {
        var actions=StorefrontGuideUiPolicy.afterBoard(true,"BOTTOM");
        assertThat(actions).extracting(a->a.id()).contains("TRY_ON","TRY_ON_SINGLE","BACK_TO_CANDIDATES");
        assertThat(actions.getFirst().id()).isEqualTo("TRY_ON");
        assertThat(actions.getFirst().label()).isEqualTo("试穿这套");
        assertThat(actions.getLast().id()).isEqualTo("TRY_ON_SINGLE");
        assertThat(actions).filteredOn(a->a.id().equals("TRY_ON_SINGLE")).extracting(a->a.label()).containsExactly("只试这件下装");
        assertThat(actions).filteredOn(a->a.id().equals("BACK_TO_CANDIDATES")).extracting(a->a.label()).containsExactly("换件下装");
        assertThat(actions).filteredOn(a->a.id().equals("MORE_OPTIONS")).extracting(a->a.label()).containsExactly("再推荐一批下装");
        assertThat(StorefrontGuideUiPolicy.afterBoard(true,"BOTTOM",false)).extracting(a->a.id()).doesNotContain("TRY_ON_SINGLE");
        assertThat(StorefrontGuideUiPolicy.afterBoard(false,"TOP")).extracting(a->a.id()).contains("TRY_ON_PHOTO","TRY_ON_SINGLE").doesNotContain("TRY_ON");
        assertThat(StorefrontGuideUiPolicy.afterBoard(false,"TOP").getFirst().label()).isEqualTo("拍照试穿这套");
        assertThat(StorefrontGuideUiPolicy.afterBoard(true,"UNKNOWN")).extracting(a->a.id()).doesNotContain("TRY_ON_SINGLE");
        assertThat(StorefrontCandidateFeedbackService.label("CATEGORY","TROUSERS")).isEqualTo("西裤");
    }
}
