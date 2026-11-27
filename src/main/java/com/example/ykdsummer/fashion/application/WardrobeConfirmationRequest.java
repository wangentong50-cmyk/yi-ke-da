package com.example.ykdsummer.fashion.application;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** References only, never proof of success. Owned by the outer chat request, including error handling.
 * Confirmation tools execute synchronously on that request thread. */
public final class WardrobeConfirmationRequest implements AutoCloseable {
    private static final ThreadLocal<WardrobeConfirmationRequest> CURRENT = new ThreadLocal<>();
    private final WardrobeConfirmationRequest previous;
    private final String userId;
    private final String requestId;
    private final Set<Attempt> attempts = new LinkedHashSet<>();
    private boolean closed;

    private WardrobeConfirmationRequest(String userId) {
        this.userId = userId;
        this.requestId = UUID.randomUUID().toString();
        previous = CURRENT.get();
        CURRENT.set(this);
    }

    public static WardrobeConfirmationRequest open(String userId) {
        return new WardrobeConfirmationRequest(userId);
    }

    public static void record(String userId, String candidateId, Integer version) {
        WardrobeConfirmationRequest request = CURRENT.get();
        if (request == null || !Objects.equals(request.userId, userId)) return;
        String operationId = WardrobeConfirmationOperationIds.forCandidate(userId, candidateId);
        request.attempts.add(new Attempt(operationId, candidateId,
                version == null || version < 1 ? null : version, request.requestId));
    }

    public static List<Attempt> attempts(String userId) {
        WardrobeConfirmationRequest request = CURRENT.get();
        return request == null || !Objects.equals(request.userId, userId)
                ? List.of() : List.copyOf(request.attempts);
    }

    public List<Attempt> attemptsSnapshot() {
        return List.copyOf(attempts);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (previous == null) CURRENT.remove(); else CURRENT.set(previous);
    }

    public record Attempt(String operationId, String candidateId, Integer version, String requestId) {
        public Attempt(String operationId, String candidateId, Integer version) {
            this(operationId, candidateId, version, "");
        }

        public Attempt {
            operationId = operationId == null ? "" : operationId.strip();
            candidateId = candidateId == null ? "" : candidateId.strip();
            requestId = requestId == null ? "" : requestId.strip();
        }
    }
}
