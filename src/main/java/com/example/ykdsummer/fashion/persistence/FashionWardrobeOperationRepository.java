package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.WardrobeConfirmationOperation;
import java.time.Instant;
import java.util.Optional;

/** Durable receipts for idempotent wardrobe confirmation operations. */
public interface FashionWardrobeOperationRepository {
    Optional<WardrobeConfirmationOperation> findByOperationId(String externalUserId, String operationId);

    Optional<WardrobeConfirmationOperation> findByCandidate(String externalUserId, String candidateId);

    Optional<WardrobeConfirmationOperation> findByCandidateForUpdate(String externalUserId, String candidateId);

    Optional<WardrobeConfirmationOperation> findLatest(String externalUserId, Instant createdAfter);

    void saveSuccessful(String externalUserId, WardrobeConfirmationOperation operation);
}
