package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import org.junit.jupiter.api.Test;

class FashionSearchScopeResolverTest {
    private final FashionSearchScopeResolver resolver = new FashionSearchScopeResolver();

    @Test
    void validatesStructuredSourceArgumentsWithoutReadingNaturalLanguage() {
        assertThat(resolver.require(
                FashionSearchScope.PERSONAL_WARDROBE, "PERSONAL_WARDROBE")).isEmpty();
        assertThat(resolver.require(
                FashionSearchScope.EXTERNAL_CANDIDATE, "PERSONAL_WARDROBE"))
                .contains("sourceScope=EXTERNAL_CANDIDATE");
        assertThat(resolver.require(
                FashionSearchScope.PUBLIC_REFERENCE, "not-a-source"))
                .contains("sourceScope=PUBLIC_REFERENCE");
    }

    @Test
    void missingStructuredSourceDoesNotTriggerNaturalLanguageClarification() {
        assertThat(resolver.require(FashionSearchScope.EXTERNAL_CANDIDATE, ""))
                .contains("sourceScope=EXTERNAL_CANDIDATE")
                .doesNotContain("自己衣柜", "外部候选");
    }
}
