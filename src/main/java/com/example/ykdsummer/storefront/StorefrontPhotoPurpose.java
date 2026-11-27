package com.example.ykdsummer.storefront;

/** Upload intent is supplied by a deliberate UI action, never inferred from generated images. */
public enum StorefrontPhotoPurpose {
    AUTO, REPLACE_PERSON, TRY_ON;

    static StorefrontPhotoPurpose parse(String value) {
        return value == null || value.isBlank() ? AUTO : valueOf(value);
    }
}
