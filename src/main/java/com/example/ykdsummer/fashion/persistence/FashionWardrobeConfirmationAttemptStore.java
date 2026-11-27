package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest;
import java.time.Instant;
import java.util.List;

/**
 * Durable references to confirmation attempts. These are lookup hints only;
 * the successful operation receipt remains the authority for a committed write.
 */
public interface FashionWardrobeConfirmationAttemptStore {
    void recordPending(String externalUserId, WardrobeConfirmationRequest.Attempt attempt);

    List<WardrobeConfirmationRequest.Attempt> findRecent(
            String externalUserId, Instant createdAfter, int limit);

    void markResolved(String externalUserId, String operationId);

    static FashionWardrobeConfirmationAttemptStore noop() {
        return new FashionWardrobeConfirmationAttemptStore() {
            @Override public void recordPending(
                    String externalUserId, WardrobeConfirmationRequest.Attempt attempt) { }
            @Override public List<WardrobeConfirmationRequest.Attempt> findRecent(
                    String externalUserId, Instant createdAfter, int limit) { return List.of(); }
            @Override public void markResolved(String externalUserId, String operationId) { }
        };
    }
}
