package com.example.ykdsummer.ai.memory;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Durable queue for rebuilding conversation summaries outside the user request.
 * Jobs contain only lookup coordinates and lease state; raw conversation text is
 * always read from ConversationMemoryStore at execution time.
 */
public interface ConversationSummaryJobStore {
    record Job(long conversationId, String userId, long epoch, long userMessageId, String turnKey,
            String status, String leaseToken, Instant leaseUntil, Instant nextAttemptAt, int attempts,
            String lastErrorCode) {
        public ConversationMemoryStore.Turn turn() {
            return new ConversationMemoryStore.Turn(conversationId, epoch, userMessageId, turnKey);
        }
    }

    void enqueue(Job job);

    List<Job> claimDue(Instant now, int limit, Duration lease);

    void complete(Job job);

    void retry(Job job, Instant nextAttemptAt, String errorCode);

    static ConversationSummaryJobStore noop() {
        return new ConversationSummaryJobStore() {
            @Override public void enqueue(Job job) { }
            @Override public List<Job> claimDue(Instant now, int limit, Duration lease) { return List.of(); }
            @Override public void complete(Job job) { }
            @Override public void retry(Job job, Instant nextAttemptAt, String errorCode) { }
        };
    }
}
