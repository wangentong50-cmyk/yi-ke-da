package com.example.ykdsummer.ai.model;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Stable channel event identity for persisted browser requests. */
public final class LocalRequestIdentity {
    private LocalRequestIdentity() { }
    public static long messageId(String user, String request) {
        return UUID.nameUUIDFromBytes((user + "\n" + request).getBytes(StandardCharsets.UTF_8))
                .getMostSignificantBits() & Long.MAX_VALUE;
    }
}
