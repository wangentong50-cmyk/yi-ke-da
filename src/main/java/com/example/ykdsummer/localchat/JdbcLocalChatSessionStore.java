package com.example.ykdsummer.localchat;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcLocalChatSessionStore implements LocalChatSessionStore {
    private final JdbcTemplate jdbc;

    public JdbcLocalChatSessionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void create(String keyHash, String userId, Instant now, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO local_chat_sessions(session_key_hash, scoped_user_id, created_at, last_seen_at, expires_at)
                VALUES (?, ?, ?, ?, ?)
                """, keyHash, userId, Timestamp.from(now), Timestamp.from(now), Timestamp.from(expiresAt));
    }

    @Override
    public Optional<Session> active(String keyHash, Instant now) {
        return jdbc.query("""
                SELECT session_key_hash, scoped_user_id, created_at, last_seen_at, expires_at
                FROM local_chat_sessions
                WHERE session_key_hash = ? AND revoked_at IS NULL AND expires_at > ?
                """, JdbcLocalChatSessionStore::map, keyHash, Timestamp.from(now)).stream().findFirst();
    }

    @Override
    public boolean touch(String keyHash, Instant now, Instant expiresAt) {
        return jdbc.update("""
                UPDATE local_chat_sessions SET last_seen_at = ?, expires_at = ?
                WHERE session_key_hash = ? AND revoked_at IS NULL AND expires_at > ?
                """, Timestamp.from(now), Timestamp.from(expiresAt), keyHash, Timestamp.from(now)) == 1;
    }

    private static Session map(ResultSet rs, int row) throws SQLException {
        return new Session(rs.getString("session_key_hash"), rs.getString("scoped_user_id"),
                instant(rs.getTimestamp("created_at")), instant(rs.getTimestamp("last_seen_at")),
                instant(rs.getTimestamp("expires_at")));
    }

    private static Instant instant(Timestamp value) { return value == null ? Instant.EPOCH : value.toInstant(); }
}
