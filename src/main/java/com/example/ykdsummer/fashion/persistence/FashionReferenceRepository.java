package com.example.ykdsummer.fashion.persistence;

import com.example.ykdsummer.fashion.domain.FashionReferenceIndexJob;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

/** Persistence boundary for platform-owned outfit references and their indexing outbox. */
public interface FashionReferenceRepository {
    Optional<FashionReferenceLook> findByReferenceCode(String referenceCode);
    Optional<FashionReferenceLook> findBySha256(String sha256);
    Optional<FashionReferenceLook> findById(long id);
    default List<FashionReferenceLook> findActiveByGarmentSha256(String sha256) { return List.of(); }
    List<FashionReferenceLook> findActiveByIds(List<Long> ids);
    FashionReferenceLook upsert(FashionReferenceLook draft);
    List<FashionReferenceLook> activeLooks(int limit);
    default boolean supportsFilteredSearch(){return false;}
    default List<FashionReferenceLook> activeHardMatches(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria criteria,int limit){throw new UnsupportedOperationException();}
    default FashionReferenceSearchPage activeHardMatchesPage(com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria criteria,int limit){
        return new FashionReferenceSearchPage(activeHardMatches(criteria,limit),FashionReferenceSearchPage.Completion.LEGACY_SNAPSHOT,0,0,0);
    }
    List<FashionReferenceIndexJob> claimPendingIndexJobs(int limit, Duration lease, int maxAttempts);
    void completeIndexJob(long jobId, String contentHash);
    default void completeIndexJob(FashionReferenceIndexJob job,String hash){completeIndexJob(job.id(),hash);}
    void retryIndexJob(long jobId, String failureSummary, int maxAttempts, Duration delay);
    default void retryIndexJob(FashionReferenceIndexJob job,String failure,int maxAttempts,Duration delay){retryIndexJob(job.id(),failure,maxAttempts,delay);}
    default void requestReindex(long lookId) { }
}
