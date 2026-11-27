package com.example.ykdsummer.fashion.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Stable business identity for confirming one candidate into one user's wardrobe. */
public final class WardrobeConfirmationOperationIds {
    private static final String OPERATION_TYPE = "CONFIRM_WARDROBE_CANDIDATE";

    private WardrobeConfirmationOperationIds() { }

    public static String forCandidate(String externalUserId, String candidateId) {
        String user = required(externalUserId, "externalUserId");
        String candidate = required(candidateId, "candidateId");
        String input = OPERATION_TYPE + '\u0000' + user + '\u0000' + candidate;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public static String operationType() {
        return OPERATION_TYPE;
    }

    private static String required(String value, String field) {
        String cleaned = value == null ? "" : value.strip();
        if (cleaned.isBlank()) throw new IllegalArgumentException(field + " is required");
        return cleaned;
    }
}
