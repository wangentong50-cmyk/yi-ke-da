package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import com.example.ykdsummer.persistence.JdbcConversationHistoryStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled"}, havingValue = "true")
public class JdbcConversationMemoryStore implements ConversationMemoryStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final JdbcConversationHistoryStore conversations;
    private final ConversationMemoryProperties properties;
    private final Clock clock;

    @Autowired
    public JdbcConversationMemoryStore(JdbcTemplate jdbc, TransactionTemplate transactions,
            JdbcConversationHistoryStore conversations, ConversationMemoryProperties properties) {
        this(jdbc, transactions, conversations, properties, Clock.systemUTC());
    }

    JdbcConversationMemoryStore(JdbcTemplate jdbc, TransactionTemplate transactions,
            JdbcConversationHistoryStore conversations, ConversationMemoryProperties properties, Clock clock) {
        this.jdbc = jdbc; this.transactions = transactions; this.conversations = conversations;
        this.properties = properties; this.clock = clock;
    }

    private Instant cutoff() { return clock.instant().minus(Duration.ofDays(properties.getRetentionDays())); }
    private static Timestamp ts(Instant value) { return Timestamp.from(value); }

    @Override
    public Turn begin(String userId, String turnKey, String input) {
        if (turnKey == null || !turnKey.matches("[A-Za-z0-9_-]{1,64}")) throw new IllegalArgumentException("Invalid turn key");
        return transactions.execute(tx -> {
            long conversationId = conversations.ensureConversation(userId);
            long epoch = lock(userId, conversationId);
            List<Message> existing = jdbc.query("""
                    SELECT id, memory_turn_key, role, content, created_at, memory_status FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND memory_turn_key = ? AND role = 'USER'
                    """, this::message, conversationId, epoch, turnKey);
            if (!existing.isEmpty()) {
                Message prior = existing.getFirst();
                if (prior.createdAt().isBefore(cutoff())) {
                    return new Turn(conversationId, epoch, prior.id(), turnKey,
                            "该消息已超过聊天保留期限，无法恢复其原文结果；请重新发送新的请求。");
                }
                if (!prior.text().equals(input)) throw new IllegalArgumentException("Turn key payload conflict");
                List<String> replies = jdbc.query("""
                        SELECT content FROM chat_messages WHERE conversation_id = ? AND memory_epoch = ?
                            AND memory_turn_key = ? AND role = 'ASSISTANT'
                        """, (rs, row) -> rs.getString(1), conversationId, epoch, turnKey);
                return new Turn(conversationId, epoch, prior.id(), turnKey, replies.isEmpty()
                        ? "该消息已接收，但尚未确认处理结果；不会重复执行，请稍后查询原操作结果。" : replies.getFirst());
            }
            // A crashed request is UNKNOWN, never FAILED/SUCCEEDED. Do not block all future summaries forever.
            jdbc.update("""
                    UPDATE chat_messages SET memory_status = 'UNKNOWN' WHERE conversation_id = ? AND memory_epoch = ?
                        AND memory_status = 'PENDING' AND created_at < ?
                    """, conversationId, epoch, ts(clock.instant().minus(Duration.ofMinutes(15))));
            jdbc.update("""
                    INSERT INTO chat_messages(conversation_id, role, content, direction, message_kind,
                        memory_epoch, memory_turn_key, memory_status, created_at)
                    VALUES (?, 'USER', ?, 'INBOUND', 'TEXT', ?, ?, 'PENDING', ?)
                    ON DUPLICATE KEY UPDATE id = id
                    """, conversationId, input, epoch, turnKey, ts(clock.instant()));
            Message saved = jdbc.queryForObject("""
                    SELECT id, memory_turn_key, role, content, created_at, memory_status FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND memory_turn_key = ? AND role = 'USER'
                    """, this::message, conversationId, epoch, turnKey);
            if (saved == null || !saved.text().equals(input)) throw new IllegalArgumentException("Turn key payload conflict");
            return new Turn(conversationId, epoch, saved.id(), turnKey);
        });
    }

    @Override
    public boolean finish(String userId, Turn turn, String output, boolean successful) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            if (lock(userId, turn.conversationId()) != turn.epoch()) return false;
            int changed = jdbc.update("""
                    UPDATE chat_messages SET memory_status = ? WHERE id = ? AND conversation_id = ?
                        AND memory_epoch = ? AND memory_status = 'PENDING' AND role = 'USER'
                    """, successful ? "COMPLETE" : "UNKNOWN", turn.userMessageId(), turn.conversationId(), turn.epoch());
            if (changed == 0) return false;
            jdbc.update("""
                    INSERT INTO chat_messages(conversation_id, role, content, direction, message_kind,
                        memory_epoch, memory_turn_key, memory_status, created_at)
                    VALUES (?, 'ASSISTANT', ?, 'OUTBOUND', 'TEXT', ?, ?, ?, ?)
                    """, turn.conversationId(), output, turn.epoch(), turn.key(),
                    successful ? "COMPLETE" : "UNKNOWN", ts(clock.instant()));
            return true;
        }));
    }

    @Override
    public Snapshot snapshot(String userId, Turn current, int limit) {
        return transactions.execute(tx -> {
            long epoch = lock(userId, current.conversationId());
            if (epoch != current.epoch()) throw new IllegalStateException("Conversation was cleared");
            Long revision = jdbc.queryForObject("SELECT summary_revision FROM chat_conversations WHERE id = ?",
                    Long.class, current.conversationId());
            List<Summary> summaries = jdbc.query("""
                    SELECT covered_message_id, summary_json, oldest_source_at FROM chat_context_summaries
                    WHERE conversation_id = ? AND memory_epoch = ? AND oldest_source_at >= ?
                    """, (rs, row) -> new Summary(rs.getLong(1), rs.getString(2), rs.getTimestamp(3).toInstant()),
                    current.conversationId(), epoch, ts(cutoff()));
            Summary summary = summaries.isEmpty() ? null : summaries.getFirst();
            List<Message> messages = new ArrayList<>(jdbc.query("""
                    SELECT id, memory_turn_key, role, content, created_at, memory_status FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND id > ? AND id <> ? AND created_at >= ?
                    ORDER BY id DESC LIMIT ?
                    """, this::message, current.conversationId(), epoch, summary == null ? 0 : summary.coveredMessageId(),
                    current.userMessageId(), ts(cutoff()), limit + 1));
            Collections.reverse(messages);
            boolean incomplete = messages.size() > limit;
            if (incomplete) {
                // Keep the prompt bounded and make the missing prefix explicit. A later
                // rebuild can recover it; silently summarizing only the tail would advance
                // coverage over messages that were never supplied to the compactor.
                messages = new ArrayList<>(messages.subList(messages.size() - limit, messages.size()));
            }
            return new Snapshot(current.conversationId(), epoch, revision == null ? 0 : revision,
                    summary, List.copyOf(messages), incomplete);
        });
    }

    @Override
    public Optional<MemoryVersion> currentVersion(String userId) {
        if (userId == null || userId.isBlank()) return Optional.empty();
        try {
            return Optional.ofNullable(jdbc.queryForObject("""
                    SELECT memory_epoch, summary_revision
                    FROM chat_conversations
                    WHERE external_user_id = ?
                    ORDER BY id ASC
                    LIMIT 1
                    """, (rs, row) -> new MemoryVersion(
                    rs.getLong("memory_epoch"), rs.getLong("summary_revision")), userId));
        } catch (org.springframework.dao.EmptyResultDataAccessException ignored) {
            return Optional.empty();
        }
    }

    @Override
    public List<Message> compactionBatch(String userId, Turn current, long afterMessageId,
            int maxBatchMessages, int keepMessages) {
        int batchLimit = Math.max(1, Math.min(1000, maxBatchMessages));
        int recentKeep = Math.max(1, Math.min(1000, keepMessages));
        return transactions.execute(tx -> {
            long epoch = lock(userId, current.conversationId());
            if (epoch != current.epoch()) throw new IllegalStateException("Conversation was cleared");
            List<Message> candidates = jdbc.query("""
                    SELECT id, memory_turn_key, role, content, created_at, memory_status FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND id > ? AND id <> ?
                        AND created_at >= ? AND memory_status <> 'PENDING'
                    ORDER BY id LIMIT ?
                    """, this::message, current.conversationId(), epoch, Math.max(0L, afterMessageId),
                    current.userMessageId(), ts(cutoff()), batchLimit + recentKeep + 1);
            if (candidates.size() <= recentKeep) return List.of();
            int end = Math.min(batchLimit, candidates.size() - recentKeep);
            return List.copyOf(candidates.subList(0, end));
        });
    }

    @Override
    public boolean saveSummary(String userId, Snapshot expected, Summary summary) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            if (lock(userId, expected.conversationId()) != expected.epoch()) return false;
            Integer covered = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND id = ?
                        AND created_at >= ? AND memory_status <> 'PENDING'
                    """, Integer.class, expected.conversationId(), expected.epoch(), summary.coveredMessageId(),
                    ts(cutoff()));
            Integer pending = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM chat_messages
                    WHERE conversation_id = ? AND memory_epoch = ? AND id <= ? AND memory_status = 'PENDING'
                    """, Integer.class, expected.conversationId(), expected.epoch(), summary.coveredMessageId());
            if (covered == null || covered == 0 || (pending != null && pending > 0)) {
                throw new IllegalArgumentException("Invalid summary coverage");
            }
            if (summary.oldestSourceAt().isBefore(cutoff())) return false;
            int changed = jdbc.update("""
                    UPDATE chat_conversations SET summary_revision = summary_revision + 1
                    WHERE id = ? AND external_user_id = ? AND memory_epoch = ? AND summary_revision = ?
                    """, expected.conversationId(), userId, expected.epoch(), expected.revision());
            if (changed == 0) return false;
            jdbc.update("DELETE FROM chat_context_summaries WHERE conversation_id = ?", expected.conversationId());
            jdbc.update("""
                    INSERT INTO chat_context_summaries(conversation_id, memory_epoch, revision,
                        covered_message_id, oldest_source_at, summary_json)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, expected.conversationId(), expected.epoch(), expected.revision() + 1,
                    summary.coveredMessageId(), ts(summary.oldestSourceAt()), summary.json());
            return true;
        }));
    }

    @Override
    public List<Evidence> search(String userId, String query, int limit) {
        List<String> terms = ConversationRecallRanking.terms(query);
        if (terms.isEmpty()) return List.of();
        String condition = String.join(" OR ", terms.stream().map(t -> "m.content LIKE ? ESCAPE '!'").toList());
        List<Object> args = new ArrayList<>(List.of(userId, ts(cutoff())));
        terms.forEach(term -> args.add("%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"));
        List<Message> candidates = jdbc.query("""
                SELECT m.id, m.memory_turn_key, m.role, m.content, m.created_at, m.memory_status
                FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                WHERE c.external_user_id = ? AND m.created_at >= ? AND m.memory_epoch = c.memory_epoch
                    AND m.memory_status <> 'PENDING' AND (
                """ + condition + ") ORDER BY m.id DESC LIMIT 100", this::message, args.toArray());
        return ConversationRecallRanking.rank(candidates, terms).stream().limit(Math.max(1, Math.min(20, limit)))
                .map(m -> read(userId, Long.toString(m.id()))).flatMap(Optional::stream).toList();
    }

    @Override
    public List<Evidence> search(String userId, ConversationMemoryQuery query) {
        if (query == null) return List.of();
        List<String> terms = ConversationRecallRanking.terms(query.text());
        StringBuilder sql = new StringBuilder("""
                SELECT m.id, m.memory_turn_key, m.role, m.content, m.created_at, m.memory_status
                FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                WHERE c.external_user_id = ? AND m.created_at >= ? AND m.memory_epoch = c.memory_epoch
                    AND m.memory_status <> 'PENDING'""");
        List<Object> args = new ArrayList<>(List.of(userId, ts(cutoff())));
        if (query.from() != null) {
            sql.append(" AND m.created_at >= ?");
            args.add(ts(query.from()));
        }
        if (query.toExclusive() != null) {
            sql.append(" AND m.created_at < ?");
            args.add(ts(query.toExclusive()));
        }
        if (!query.turnKey().isBlank()) {
            sql.append(" AND m.memory_turn_key = ?");
            args.add(query.turnKey());
        }
        if (!terms.isEmpty()) {
            sql.append(" AND (")
                    .append(String.join(" OR ", terms.stream().map(t -> "m.content LIKE ? ESCAPE '!'").toList()))
                    .append(")");
            terms.forEach(term -> args.add("%" + term.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"));
        }
        sql.append(" ORDER BY m.id DESC LIMIT 100");
        List<Message> candidates = jdbc.query(sql.toString(), this::message, args.toArray());
        List<Message> ranked = terms.isEmpty() ? candidates : ConversationRecallRanking.rank(candidates, terms);
        return ranked.stream().limit(query.limit())
                .map(m -> read(userId, Long.toString(m.id()))).flatMap(Optional::stream).toList();
    }

    @Override
    public Optional<Evidence> read(String userId, String evidenceId) {
        if (evidenceId == null || !evidenceId.matches("[0-9]{1,18}")) return Optional.empty();
        List<Message> hits = jdbc.query("""
                SELECT m.id, m.memory_turn_key, m.role, m.content, m.created_at, m.memory_status
                FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                WHERE c.external_user_id = ? AND m.id = ? AND m.created_at >= ?
                    AND m.memory_epoch = c.memory_epoch AND m.memory_status <> 'PENDING'
                """, this::message, userId, Long.parseLong(evidenceId), ts(cutoff()));
        if (hits.isEmpty()) return Optional.empty();
        Message hit = hits.getFirst();
        if (hit.turnKey() == null) return Optional.of(new Evidence(evidenceId, hits));
        List<Message> pair = jdbc.query("""
                SELECT m.id, m.memory_turn_key, m.role, m.content, m.created_at, m.memory_status
                FROM chat_messages m JOIN chat_conversations c ON c.id = m.conversation_id
                WHERE c.external_user_id = ? AND m.memory_turn_key = ? AND m.created_at >= ?
                    AND m.memory_epoch = c.memory_epoch AND m.memory_status <> 'PENDING'
                ORDER BY m.id LIMIT 4
                """, this::message, userId, hit.turnKey(), ts(cutoff()));
        return pair.isEmpty() ? Optional.empty() : Optional.of(new Evidence(evidenceId, pair));
    }

    @Override
    public String preferences(String userId) {
        return String.join("\n", jdbc.query("""
                SELECT p.dimension_code, p.value_code, p.polarity,p.scope_type,p.scope_code,p.source FROM fashion_user_preferences p
                JOIN app_users u ON u.id = p.app_user_id WHERE u.external_user_id = ? AND p.scope_type<>'UNSCOPED_LEGACY'
                ORDER BY p.updated_at DESC LIMIT 20
                """, (rs, row) -> rs.getString(4)+"/"+rs.getString(5)+" "+rs.getString(1) + ":" + rs.getString(2) + ":" + rs.getString(3)
                    + ("USER_DECLARED_SOFT".equals(rs.getString(6))?":SOFT":"NEGATIVE".equals(rs.getString(3))?":EXCLUDE":""), userId));
    }

    @Override
    public void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity) {
        rememberPreference(userId,turn,dimension,value,polarity,"");
    }

    @Override
    public void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity, String category) {
        rememberPreference(userId,turn,dimension,value,polarity,category,"NEGATIVE".equals(code(polarity))?"EXCLUDE":"PREFER");
    }

    @Override
    public void rememberPreference(String userId, Turn turn, String dimension, String value, String polarity,
            String category, String strength) {
        String d = code(dimension), v = code(value), p = code(polarity);
        String scopeCode=com.example.ykdsummer.fashion.domain.FashionPreferenceScope.category(category);
        String scopeType=scopeCode.isBlank()?"EXPLICIT_GLOBAL":"CATEGORY";
        com.example.ykdsummer.fashion.domain.FashionPreferenceScope.key(scopeType,scopeCode);
        if (!Set.of("COLOR", "STYLE", "FIT", "MATERIAL", "CATEGORY").contains(d)
                || !Set.of("POSITIVE", "NEGATIVE").contains(p)) throw new IllegalArgumentException("Unsupported preference");
        if (!("NEGATIVE".equals(p) && Set.of("SOFT", "EXCLUDE").contains(strength)
                || "POSITIVE".equals(p) && "PREFER".equals(strength)))
            throw new IllegalArgumentException("Invalid preference strength");
        String source="SOFT".equals(strength)?"USER_DECLARED_SOFT":"USER_DECLARED";
        transactions.executeWithoutResult(tx -> {
            if (lock(userId, turn.conversationId()) != turn.epoch())
                throw new PreferenceWriteRejectedException(PreferenceWriteRejectedException.Reason.TURN_CHANGED);
            List<String> original = jdbc.query("""
                    SELECT content FROM chat_messages WHERE id = ? AND conversation_id = ? AND memory_epoch = ?
                        AND role = 'USER' AND memory_status = 'PENDING' AND created_at >= ?
                    """, (rs, row) -> rs.getString(1), turn.userMessageId(), turn.conversationId(), turn.epoch(), ts(cutoff()));
            if (original.isEmpty() || !PreferenceWriteAuthorization.allows(userId,original.getFirst(),d,v,p,scopeCode))
                throw new PreferenceWriteRejectedException(PreferenceWriteRejectedException.Reason.SOURCE_NOT_VERIFIED);
            Long appUserId = jdbc.queryForObject("SELECT id FROM app_users WHERE external_user_id = ?", Long.class, userId);
            jdbc.update("DELETE FROM fashion_user_preferences WHERE app_user_id = ? AND scope_type=? AND scope_code=? AND dimension_code = ? AND value_code = ? AND polarity <> ?", appUserId,scopeType,scopeCode,d,v,p);
            jdbc.update("""
                    INSERT INTO fashion_user_preferences(app_user_id, dimension_code, value_code, polarity,
                        weight, confidence, source, last_evidence, source_message_id, source_expires_at,scope_type,scope_code)
                    VALUES (?, ?, ?, ?, 1, 1, ?, '', ?, ?,?,?)
                    ON DUPLICATE KEY UPDATE weight = 1, confidence = 1, source = VALUES(source),
                        last_evidence = '', source_message_id = VALUES(source_message_id),
                        source_expires_at = VALUES(source_expires_at), updated_at = CURRENT_TIMESTAMP
                    """, appUserId, d, v, p, source, turn.userMessageId(), ts(clock.instant().plus(Duration.ofDays(properties.getRetentionDays()))),scopeType,scopeCode);
            jdbc.update("DELETE FROM fashion_visual_memory_state WHERE scoped_user_id=? AND preference_key=?",
                    userId,scopeType+":"+scopeCode+":"+d+":"+v);
        });
    }


    @Override
    public void forgetPreference(String userId, String dimension, String value) {
        String d = code(dimension), v = code(value);
        transactions.executeWithoutResult(tx -> {
            long id = conversations.ensureConversation(userId);
            lock(userId, id);
            Integer matches=jdbc.queryForObject("""
                SELECT COUNT(*) FROM fashion_user_preferences p JOIN app_users u ON u.id=p.app_user_id
                WHERE u.external_user_id=? AND p.dimension_code=? AND p.value_code=?
                """,Integer.class,userId,d,v);
            if(matches!=null&&matches>1) throw new IllegalArgumentException("Multiple preference scopes; select exact preference in account view");
            // Erase only this preference's known source turn, never unrelated user history.
            List<Long> sourceIds = jdbc.query("""
                    SELECT p.source_message_id FROM fashion_user_preferences p JOIN app_users u ON u.id = p.app_user_id
                    WHERE u.external_user_id = ? AND p.dimension_code = ? AND p.value_code = ?
                        AND p.source_message_id IS NOT NULL
                    """, (rs, row) -> rs.getLong(1), userId, d, v);
            for (Long sourceId : sourceIds) {
                List<String> keys = jdbc.query("SELECT memory_turn_key FROM chat_messages WHERE id = ? AND conversation_id = ?",
                        (rs, row) -> rs.getString(1), sourceId, id);
                if (!keys.isEmpty() && keys.getFirst() != null) {
                    jdbc.update("DELETE FROM chat_messages WHERE conversation_id = ? AND memory_turn_key = ?", id, keys.getFirst());
                } else {
                    jdbc.update("DELETE FROM chat_messages WHERE conversation_id = ? AND id = ?", id, sourceId);
                }
            }
            jdbc.update("DELETE FROM chat_context_summaries WHERE conversation_id = ?", id);
            jdbc.update("UPDATE chat_conversations SET summary_revision = summary_revision + 1 WHERE id = ?", id);
            jdbc.update("""
                    DELETE p FROM fashion_user_preferences p JOIN app_users u ON u.id = p.app_user_id
                    WHERE u.external_user_id = ? AND p.dimension_code = ? AND p.value_code = ?
                    """, userId, d, v);
        });
    }

    @Override
    public void clear(String userId, boolean includePreferences) {
        transactions.executeWithoutResult(tx -> {
            long id = conversations.ensureConversation(userId);
            lock(userId, id);
            // Fence vector recall in the same transaction as the epoch change.
            // Raw rows disappear immediately; the vector index is cleaned
            // asynchronously and must not serve stale history meanwhile.
            jdbc.update("""
                    UPDATE chat_memory_vector_jobs
                    SET status = 'DELETE_PENDING', next_attempt_at = CURRENT_TIMESTAMP(6),
                        updated_at = CURRENT_TIMESTAMP(6)
                    WHERE conversation_id = ? AND status <> 'DELETED'
                    """, id);
            jdbc.update("UPDATE chat_conversations SET memory_epoch = memory_epoch + 1, summary_revision = summary_revision + 1, memory_cleared_at = ? WHERE id = ?", ts(clock.instant()), id);
            jdbc.update("DELETE FROM chat_context_summaries WHERE conversation_id = ?", id);
            jdbc.update("DELETE FROM chat_messages WHERE conversation_id = ?", id);
            if (includePreferences) jdbc.update("DELETE p FROM fashion_user_preferences p JOIN app_users u ON u.id = p.app_user_id WHERE u.external_user_id = ?", userId);
        });
    }

    @Override
    public int purgeExpired() {
        return transactions.execute(tx -> {
            jdbc.update("DELETE FROM chat_context_summaries WHERE oldest_source_at < ?", ts(cutoff()));
            jdbc.update("UPDATE fashion_user_preferences SET last_evidence = '', source_message_id = NULL, updated_at = updated_at WHERE source_expires_at < ? OR (source_expires_at IS NULL AND updated_at < ?)", ts(clock.instant()), ts(cutoff()));
            return jdbc.update("DELETE FROM chat_messages WHERE created_at < ? LIMIT 1000", ts(cutoff()));
        });
    }

    private long lock(String userId, long conversationId) {
        Long epoch = jdbc.queryForObject("SELECT memory_epoch FROM chat_conversations WHERE id = ? AND external_user_id = ? FOR UPDATE", Long.class, conversationId, userId);
        if (epoch == null) throw new IllegalStateException("Conversation unavailable");
        return epoch;
    }

    private Message message(ResultSet rs, int row) throws SQLException {
        return new Message(rs.getLong("id"), rs.getString("memory_turn_key"),
                ConversationMessage.Role.valueOf(rs.getString("role")), rs.getString("content"),
                rs.getTimestamp("created_at").toInstant(), rs.getString("memory_status"));
    }

    private static String code(String value) {
        String result = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        if (!result.matches("[A-Z0-9_]{1,64}")) throw new IllegalArgumentException("Invalid preference code");
        return result;
    }
}
