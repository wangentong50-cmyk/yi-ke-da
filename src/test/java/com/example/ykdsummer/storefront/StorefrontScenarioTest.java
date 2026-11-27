package com.example.ykdsummer.storefront;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorefrontScenarioTest {
    @Test
    void structuredEntryKeepsTargetCategoryAndPhotoRequirement() {
        assertFalse(StorefrontScenario.TOPS.requiresImage());
        assertFalse(StorefrontScenario.BOTTOMS.requiresImage());
        assertTrue(StorefrontScenario.MATCH_TOP.requiresImage());
        assertTrue(StorefrontScenario.MATCH_BOTTOM.requiresImage());
        assertTrue(StorefrontScenario.MY_CLOTHES.requiresImage());
        assertTrue(StorefrontScenario.MATCH_TOP.instruction().contains("下装候选"));
        assertTrue(StorefrontScenario.MATCH_BOTTOM.instruction().contains("上衣候选"));
    }
}
