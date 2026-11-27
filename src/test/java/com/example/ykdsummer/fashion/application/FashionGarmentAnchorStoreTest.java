package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.fashion.persistence.FashionGarmentAnchorRepository.Anchor;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FashionGarmentAnchorStoreTest {
    @Test
    void keepsPersonalIdentityAndSourceBoundaryInWorkflowContext() {
        FashionGarmentAnchorStore store = new FashionGarmentAnchorStore();
        store.select("user-a", new Anchor(
                "PERSONAL_WARDROBE", 42L, "", "灰色短袖", "TOP", "T_SHIRT", "GRAY",
                "user-a", "img-42", 2, "abc123", Instant.now(), Instant.now().plusSeconds(1800)));

        assertThat(store.current("user-a")).get().satisfies(anchor -> {
            assertThat(anchor.wardrobeItemId()).isEqualTo(42L);
            assertThat(anchor.assetId()).isEqualTo("img-42");
            assertThat(anchor.assetVersion()).isEqualTo(2);
        });
        assertThat(store.contextFor("user-a"))
                .contains("来源=PERSONAL_WARDROBE", "wardrobeItemId=42", "角色=TOP", "abc123")
                .contains("未指定来源时先从个人衣柜找互补角色");
        assertThat(store.currentByImageSha("user-a", "ABC123")).get()
                .extracting(Anchor::wardrobeItemId).isEqualTo(42L);
        assertThat(store.currentByImageSha("user-a", "other-sha")).isEmpty();
        assertThat(store.contextFor("user-b")).isEmpty();
    }
}
