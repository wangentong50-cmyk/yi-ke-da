package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;

/** Canonical workflow binding shared by storefront turns and uploaded-photo drafts. */
public final class StorefrontOutfitIdentity {
    private StorefrontOutfitIdentity() { }

    public static String fingerprint(String userId, String actionCode,
                                     FashionSelectedOutfitStore selectedOutfits,
                                     TemporaryGarmentReferenceStore temporaryReferences,
                                     LocalImageAssetStore images) {
        if ("TRY_ON_TEMPORARY_OUTFIT".equals(actionCode)) {
            if (temporaryReferences == null || images == null) return "";
            return temporaryReferences.selectedOutfitIdentity(userId, images)
                    .map(StorefrontTurnStore::fingerprint).orElse("");
        }
        if (selectedOutfits == null) return "";
        return selectedOutfits.selected(userId).map(FashionSelectedOutfitStore::identityKey)
                .map(StorefrontTurnStore::fingerprint).orElse("");
    }
}
