package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Authoritative, user-scoped persistence. Failures are exceptions, never empty successful results. */
public interface ConversationMemoryStore {
    /**
     * Version of the authoritative conversation memory visible to a running
     * Agent. Children must not continue using a snapshot after either value
     * changes (for example, after the user clears memory or a summary commit
     * wins a concurrent CAS update).
     */
    record MemoryVersion(long memoryEpoch, long summaryRevision) {
        public MemoryVersion {
            memoryEpoch = Math.max(0L, memoryEpoch);
            summaryRevision = Math.max(0L, summaryRevision);
        }
    }

    record Message(long id, String turnKey, ConversationMessage.Role role, String text, Instant createdAt, String status) {
        public ConversationMessage conversationMessage() {
            return new ConversationMessage(role, "COMPLETE".equals(status) ? text : "[此轮状态：" + status + "，不代表业务成功] " + text);
        }
    }
    record Turn(long conversationId, long epoch, long userMessageId, String key, String replayReply) {
        public Turn(long conversationId, long epoch, long userMessageId, String key) {
            this(conversationId, epoch, userMessageId, key, null);
        }
    }
    record Summary(long coveredMessageId, String json, Instant oldestSourceAt) { }
    record Snapshot(
            long conversationId,
            long epoch,
            long revision,
            Summary summary,
            List<Message> messages,
            boolean historyIncomplete
    ) {
        public Snapshot(long conversationId, long epoch, long revision, Summary summary, List<Message> messages) {
            this(conversationId, epoch, revision, summary, messages, false);
        }
    }
    record Evidence(String evidenceId, List<Message> messages) { }

    Turn begin(String userId, String turnKey, String input);
    boolean finish(String userId, Turn turn, String output, boolean successful);
    Snapshot snapshot(String userId, Turn current, int limit);

    /** Returns the current authoritative version without creating a conversation. */
    default Optional<MemoryVersion> currentVersion(String userId) {
        return Optional.empty();
    }

    /**
     * Returns the next bounded, chronological batch that can be folded into the
     * durable summary. Implementations should leave the newest keepMessages
     * messages out of the batch so the prompt still retains a recent window.
     */
    default List<Message> compactionBatch(String userId, Turn current, long afterMessageId,
            int maxBatchMessages, int keepMessages) {
        return List.of();
    }

    boolean saveSummary(String userId, Snapshot expected, Summary summary);
    List<Evidence> search(String userId, String query, int limit);
    /** Backend-only exact lookup; legacy adapters keep bounded text semantics. */
    default List<Evidence> search(String userId, ConversationMemoryQuery query) {
        if (query == null) return List.of();
        if (query.from() != null || query.toExclusive() != null || !query.turnKey().isBlank()) {
            // Never silently drop a caller's exact boundary and return a broad
            // unfiltered history from an old adapter.
            throw new UnsupportedOperationException("Typed history lookup is not supported");
        }
        return search(userId, query.text(), query.limit());
    }
    Optional<Evidence> read(String userId, String evidenceId);
    String preferences(String userId);
    void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity);
    default void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity, String category) {
        if (category != null && !category.isBlank()) throw new IllegalStateException("Scoped memory unsupported");
        rememberPreference(userId, turn, dimension, value, polarity);
    }
    default void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity,
            String category, String strength) {
        if (!("NEGATIVE".equals(polarity) && "EXCLUDE".equals(strength)
                || "POSITIVE".equals(polarity) && "PREFER".equals(strength)))
            throw new IllegalStateException("Preference strength unsupported");
        rememberPreference(userId, turn, dimension, value, polarity, category);
    }
    void forgetPreference(String userId, String dimension, String value);
    void clear(String userId, boolean includePreferences);
    int purgeExpired();
}
