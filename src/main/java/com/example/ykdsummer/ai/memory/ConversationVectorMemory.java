package com.example.ykdsummer.ai.memory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Durable, bounded index maintenance; raw text is read at execution time, never copied into jobs. */
@Service
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled", "app.ai.memory.semantic-enabled", "app.fashion.semantic.enabled"}, havingValue = "true")
public class ConversationVectorMemory implements ConversationSemanticRecall {
    private static final Logger log = LoggerFactory.getLogger(ConversationVectorMemory.class);
    private final JdbcTemplate jdbc;
    private final VectorStore vectors;
    private final ConversationMemoryStore store;
    private final ConversationMemoryProperties properties;
    private record Job(long messageId, String vectorId, String userId, String status) { }
    public ConversationVectorMemory(JdbcTemplate jdbc, @Qualifier("conversationHistoryVectorStore") VectorStore vectors,
            ConversationMemoryStore store, ConversationMemoryProperties properties) {
        this.jdbc = jdbc; this.vectors = vectors; this.store = store; this.properties = properties;
    }

    @Override
    public List<String> candidates(String userId, String query, int limit) {
        if (query == null || query.isBlank()) return List.of();
        return vectors.similaritySearch(SearchRequest.builder().query(query).topK(Math.max(1, Math.min(20, limit)))
                        .filterExpression("scope == 'CHAT_HISTORY' && ownerKey == '" + ownerKey(userId) + "'").build()).stream()
                .map(doc -> String.valueOf(doc.getMetadata().get("sourceMessageId"))).toList();
    }

    @Scheduled(fixedDelayString = "${app.ai.memory.index-interval:30s}", initialDelayString = "${app.ai.memory.index-initial-delay:1m}")
    public void maintain() {
        try { maintainBatch(); }
        catch (RuntimeException failure) { log.warn("History vector maintenance unavailable: {}", failure.getClass().getSimpleName()); }
    }

    void maintainBatch() {
        Instant now = Instant.now();
        Timestamp cutoff = Timestamp.from(now.minus(Duration.ofDays(properties.getRetentionDays())));
        jdbc.update("""
                INSERT IGNORE INTO chat_memory_vector_jobs(source_message_id, conversation_id, memory_epoch, vector_id)
                SELECT m.id, m.conversation_id, m.memory_epoch, UUID()
                FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                LEFT JOIN chat_memory_vector_jobs j ON j.source_message_id = m.id
                WHERE j.source_message_id IS NULL AND m.role = 'USER' AND m.memory_status <> 'PENDING'
                    AND m.created_at >= ? AND m.memory_epoch = c.memory_epoch
                ORDER BY m.id LIMIT 50
                """, cutoff);
        jdbc.update("""
                UPDATE chat_memory_vector_jobs j SET status = 'DELETE_PENDING', next_attempt_at = CURRENT_TIMESTAMP(6)
                WHERE j.status IN ('PENDING', 'INDEXED') AND NOT EXISTS (
                    SELECT 1 FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                    WHERE m.id = j.source_message_id AND m.created_at >= ? AND m.memory_epoch = c.memory_epoch)
                """, cutoff);
        List<Job> jobs = jdbc.query("""
                SELECT j.source_message_id, j.vector_id, c.external_user_id, j.status
                FROM chat_memory_vector_jobs j LEFT JOIN chat_conversations c ON c.id = j.conversation_id
                WHERE j.status IN ('PENDING', 'DELETE_PENDING') AND j.next_attempt_at <= ?
                    AND (j.lease_until IS NULL OR j.lease_until < ?)
                ORDER BY j.next_attempt_at, j.source_message_id LIMIT 10
                """, (rs, row) -> new Job(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4)),
                Timestamp.from(now), Timestamp.from(now));
        for (Job job : jobs) process(job);
        // Tombstones carry no conversation text and outlive in-flight leases before eventual removal.
        jdbc.update("DELETE FROM chat_memory_vector_jobs WHERE status = 'DELETED' AND updated_at < ? LIMIT 1000",
                Timestamp.from(now.minus(Duration.ofDays(7))));
    }

    private void process(Job job) {
        String lease = UUID.randomUUID().toString();
        Instant now = Instant.now();
        if (jdbc.update("""
                UPDATE chat_memory_vector_jobs SET lease_token = ?, lease_until = ?, attempts = attempts + 1
                WHERE source_message_id = ? AND status IN ('PENDING', 'DELETE_PENDING')
                    AND next_attempt_at <= ? AND (lease_until IS NULL OR lease_until < ?)
                """, lease, Timestamp.from(now.plusSeconds(120)), job.messageId(), Timestamp.from(now), Timestamp.from(now)) == 0) return;
        try {
            var evidence = job.userId() == null ? java.util.Optional.<ConversationMemoryStore.Evidence>empty()
                    : store.read(job.userId(), Long.toString(job.messageId()));
            if (evidence.isEmpty() || "DELETE_PENDING".equals(job.status())) {
                vectors.delete(List.of(job.vectorId()));
                mark(job, lease, "DELETED");
                return;
            }
            String text = evidence.get().messages().stream().map(m -> m.role() + " state=" + m.status() + ": " + m.text())
                    .collect(java.util.stream.Collectors.joining("\n"));
            if (text.length() > 6000) text = text.substring(0, 6000); // Lexical search still covers the full raw source.
            vectors.add(List.of(new Document(job.vectorId(), text, Map.of("scope", "CHAT_HISTORY",
                    "ownerKey", ownerKey(job.userId()), "sourceMessageId", Long.toString(job.messageId())))));
            if (store.read(job.userId(), Long.toString(job.messageId())).isEmpty()) {
                vectors.delete(List.of(job.vectorId()));
                mark(job, lease, "DELETED");
            } else mark(job, lease, "INDEXED");
        } catch (RuntimeException failure) {
            jdbc.update("""
                    UPDATE chat_memory_vector_jobs SET lease_token = NULL, lease_until = NULL,
                        next_attempt_at = ?, last_error_code = ?, updated_at = CURRENT_TIMESTAMP(6)
                    WHERE source_message_id = ? AND lease_token = ?
                    """, Timestamp.from(Instant.now().plusSeconds(60)), failure.getClass().getSimpleName(), job.messageId(), lease);
        }
    }
    private void mark(Job job, String lease, String status) {
        jdbc.update("""
                UPDATE chat_memory_vector_jobs SET status = ?, lease_token = NULL, lease_until = NULL,
                    last_error_code = NULL, updated_at = CURRENT_TIMESTAMP(6)
                WHERE source_message_id = ? AND lease_token = ?
                """, status, job.messageId(), lease);
    }
    static String ownerKey(String userId) {
        if (userId == null || userId.isBlank() || "unknown".equals(userId) || "anonymous".equals(userId)) {
            throw new IllegalArgumentException("Authenticated user required");
        }
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(userId.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
