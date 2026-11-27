package com.example.ykdsummer.storefront;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcStorefrontIdentityRepository implements StorefrontIdentityRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public JdbcStorefrontIdentityRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public Device provisionDevice(String storeCode, String storeName, String deviceId, String deviceCode,
                                  String deviceName, String tokenHash, Instant now) {
        return transactions.execute(status -> {
            jdbc.update("""
                    INSERT INTO storefront_stores(store_code, display_name, status, created_at, updated_at)
                    VALUES (?, ?, 'ACTIVE', ?, ?)
                    ON DUPLICATE KEY UPDATE display_name = VALUES(display_name), updated_at = VALUES(updated_at)
                    """, storeCode, storeName, ts(now), ts(now));
            long storeId = jdbc.queryForObject(
                    "SELECT id FROM storefront_stores WHERE store_code = ?", Long.class, storeCode);
            jdbc.update("""
                    INSERT INTO storefront_devices(id, store_id, device_code, display_name,
                        activation_token_hash, status, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, 'ACTIVE', ?, ?)
                    ON DUPLICATE KEY UPDATE display_name = VALUES(display_name),
                        activation_token_hash = VALUES(activation_token_hash), updated_at = VALUES(updated_at)
                    """, deviceId, storeId, deviceCode, deviceName, tokenHash, ts(now), ts(now));
            return findDeviceById(deviceId).orElseThrow();
        });
    }

    @Override
    public Optional<Device> activeDeviceByTokenHash(String tokenHash, Instant now) {
        Optional<Device> device = jdbc.query("""
                SELECT d.id, d.store_id, s.store_code, s.display_name AS store_name,
                    d.device_code, d.display_name AS device_name, d.last_seen_at
                FROM storefront_devices d
                JOIN storefront_stores s ON s.id = d.store_id
                WHERE d.activation_token_hash = ? AND d.status = 'ACTIVE' AND s.status = 'ACTIVE'
                """, JdbcStorefrontIdentityRepository::mapDevice, tokenHash).stream().findFirst();
        device.ifPresent(value -> jdbc.update(
                "UPDATE storefront_devices SET last_seen_at = ?, updated_at = ? WHERE id = ?",
                ts(now), ts(now), value.id()));
        return device;
    }

    @Override
    public Optional<Device> activeDeviceById(String deviceId) {
        return jdbc.query("""
                SELECT d.id, d.store_id, s.store_code, s.display_name AS store_name,
                    d.device_code, d.display_name AS device_name, d.last_seen_at
                FROM storefront_devices d
                JOIN storefront_stores s ON s.id = d.store_id
                WHERE d.id = ? AND d.status = 'ACTIVE' AND s.status = 'ACTIVE'
                """, JdbcStorefrontIdentityRepository::mapDevice, deviceId).stream().findFirst();
    }

    @Override
    public Member createMember(Device device, String memberId, String loginName, String normalizedLogin,
                               String passwordHash, String displayName, Instant now) {
        try {
            return transactions.execute(status -> {
                String scopedUserId = "storefront:member:" + memberId;
                jdbc.update("""
                        INSERT INTO app_users(external_user_id, display_name, status, created_at, last_seen_at)
                        VALUES (?, ?, 'ACTIVE', ?, ?)
                        """, scopedUserId, displayName, ts(now), ts(now));
                long appUserId = jdbc.queryForObject(
                        "SELECT id FROM app_users WHERE external_user_id = ?", Long.class, scopedUserId);
                jdbc.update("""
                        INSERT INTO storefront_member_accounts(id, store_id, app_user_id, login_name,
                            login_name_normalized, password_hash, display_name, status,
                            password_changed_at, created_at, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, ?, ?)
                        """, memberId, device.storeId(), appUserId, loginName, normalizedLogin,
                        passwordHash, displayName, ts(now), ts(now), ts(now));
                return new Member(memberId, device.storeId(), appUserId, loginName, displayName,
                        passwordHash, scopedUserId);
            });
        } catch (DuplicateKeyException duplicate) {
            throw duplicate;
        }
    }

    @Override
    public Optional<Member> findActiveMember(long storeId, String normalizedLogin) {
        return jdbc.query("""
                SELECT m.id, m.store_id, m.app_user_id, m.login_name, m.display_name, m.password_hash,
                    u.external_user_id AS scoped_user_id
                FROM storefront_member_accounts m
                JOIN app_users u ON u.id = m.app_user_id
                WHERE m.store_id = ? AND m.login_name_normalized = ?
                  AND m.status = 'ACTIVE' AND u.status = 'ACTIVE'
                """, JdbcStorefrontIdentityRepository::mapMember, storeId, normalizedLogin)
                .stream().findFirst();
    }

    @Override
    public void recordLogin(String memberId, Instant now) {
        jdbc.update("UPDATE storefront_member_accounts SET last_login_at = ?, updated_at = ? WHERE id = ?",
                ts(now), ts(now), memberId);
    }

    @Override
    public StartedSession startGuest(Device device, String sessionHash, String visitorId, String conversationId,
                                     String journeyId, String scopedUserId, Instant now, Instant sessionExpiresAt,
                                     Instant journeyExpiresAt) {
        return transactions.execute(status -> {
            retireDeviceSessions(device.id(), now);
            insertJourney(device, "GUEST", visitorId, null, conversationId, journeyId, scopedUserId,
                    now, journeyExpiresAt);
            insertSession(device, sessionHash, "GUEST", null, journeyId, scopedUserId, now, sessionExpiresAt);
            return new StartedSession(activeSession(sessionHash, now).orElseThrow(),
                    findJourney(journeyId).orElseThrow());
        });
    }

    @Override
    public StartedSession startMember(Device device, Member member, String sessionHash, String conversationId,
                                      String journeyId, Instant now, Instant sessionExpiresAt,
                                      Instant journeyExpiresAt) {
        return transactions.execute(status -> {
            retireDeviceSessions(device.id(), now);
            retireMemberSessions(member.id(), now);
            insertJourney(device, "MEMBER", null, member.id(), conversationId, journeyId,
                    member.scopedUserId(), now, journeyExpiresAt);
            insertSession(device, sessionHash, "MEMBER", member.id(), journeyId, member.scopedUserId(),
                    now, sessionExpiresAt);
            return new StartedSession(activeSession(sessionHash, now).orElseThrow(),
                    findJourney(journeyId).orElseThrow());
        });
    }

    @Override
    public Optional<Session> activeSession(String sessionHash, Instant now) {
        return jdbc.query("""
                SELECT ss.session_key_hash, ss.store_id, st.store_code, st.display_name AS store_name,
                    ss.device_id, d.device_code, ss.principal_type, ss.member_id,
                    COALESCE(m.display_name, '') AS member_display_name, ss.journey_id, ss.scoped_user_id,
                    ss.created_at, ss.last_seen_at, ss.expires_at,
                    j.id AS j_id, j.visitor_id, j.conversation_id, j.state, j.revision,
                    j.started_at, j.last_activity_at, j.expires_at AS journey_expires_at,
                    j.ended_at, j.end_reason
                FROM storefront_sessions ss
                JOIN storefront_stores st ON st.id = ss.store_id
                JOIN storefront_devices d ON d.id = ss.device_id
                JOIN storefront_journeys j ON j.id = ss.journey_id
                LEFT JOIN storefront_member_accounts m ON m.id = ss.member_id
                WHERE ss.session_key_hash = ? AND ss.revoked_at IS NULL AND ss.expires_at > ?
                  AND st.status = 'ACTIVE' AND d.status = 'ACTIVE'
                """, JdbcStorefrontIdentityRepository::mapSession, sessionHash, ts(now))
                .stream().findFirst();
    }

    @Override
    public boolean touchSession(String sessionHash, Instant now, Instant expiresAt) {
        return jdbc.update("""
                UPDATE storefront_sessions SET last_seen_at = ?, expires_at = ?
                WHERE session_key_hash = ? AND revoked_at IS NULL AND expires_at > ?
                """, ts(now), ts(expiresAt), sessionHash, ts(now)) == 1;
    }

    @Override
    public boolean touchActivity(String sessionHash, String journeyId, Instant now,
                                 Instant sessionExpiresAt, Instant journeyExpiresAt) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var locked = jdbc.queryForList("SELECT session_key_hash FROM storefront_sessions "
                    + "WHERE session_key_hash=? FOR UPDATE", String.class, sessionHash);
            if (locked.isEmpty()) return false;
            Session session = activeSession(sessionHash, now).orElse(null);
            if (session == null || !journeyId.equals(session.journeyId()) || !session.journey().active(now)) return false;
            int changed = jdbc.update("""
                    UPDATE storefront_journeys SET last_activity_at=GREATEST(last_activity_at,?),
                        expires_at=GREATEST(expires_at,?)
                    WHERE id=? AND ended_at IS NULL AND expires_at>?
                    """, ts(now), ts(journeyExpiresAt), journeyId, ts(now));
            int renewed = changed == 1 ? jdbc.update("""
                    UPDATE storefront_sessions SET last_seen_at=GREATEST(last_seen_at,?),
                        expires_at=GREATEST(expires_at,?)
                    WHERE session_key_hash=? AND journey_id=? AND revoked_at IS NULL AND expires_at>?
                    """, ts(now), ts(sessionExpiresAt), sessionHash, journeyId, ts(now)) : 0;
            if (renewed != 1) { status.setRollbackOnly(); return false; }
            jdbc.update("""
                    UPDATE storefront_current_person_photo SET expires_at=GREATEST(expires_at,?)
                     WHERE journey_id=? AND scoped_user_id=? AND expires_at>?
                    """, ts(journeyExpiresAt), journeyId, session.scopedUserId(), ts(now));
            return true;
        }));
    }

    @Override
    public boolean hasPendingWork(String journeyId, Instant now) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM storefront_web_request WHERE journey_id=?
                    AND status IN ('QUEUED','RUNNING') AND updated_at>?)
                    OR EXISTS(SELECT 1 FROM storefront_photo_drafts WHERE journey_id=?
                    AND state IN ('WAITING','RUNNING') AND updated_at>?)
                """, Boolean.class, journeyId, ts(now.minusSeconds(900)), journeyId, ts(now.minusSeconds(900))));
    }

    @Override
    public boolean expireIdle(String sessionHash, String deviceId, String journeyId, Instant now) {
        return Boolean.TRUE.equals(transactions.execute(status -> {
            var locked = jdbc.queryForList("SELECT session_key_hash FROM storefront_sessions "
                    + "WHERE session_key_hash=? AND device_id=? AND journey_id=? FOR UPDATE",
                    String.class, sessionHash, deviceId, journeyId);
            if (locked.isEmpty()) return false;
            int expired = jdbc.update("""
                    UPDATE storefront_sessions ss JOIN storefront_journeys j ON j.id=ss.journey_id
                    SET ss.revoked_at=COALESCE(ss.revoked_at,?),
                        j.ended_at=COALESCE(j.ended_at,?), j.state='COMPLETED',
                        j.end_reason=CASE WHEN j.end_reason='' THEN 'IDLE_TIMEOUT' ELSE j.end_reason END
                    WHERE ss.session_key_hash=? AND ss.device_id=? AND ss.journey_id=?
                        AND (ss.expires_at<=? OR j.expires_at<=?)
                    """, ts(now), ts(now), sessionHash, deviceId, journeyId, ts(now), ts(now));
            return expired > 0;
        }));
    }

    @Override
    public Optional<Journey> startNextMemberJourney(String sessionHash, String conversationId, String journeyId,
                                                    Instant now, Instant journeyExpiresAt) {
        return transactions.execute(status -> {
            jdbc.queryForObject("SELECT session_key_hash FROM storefront_sessions "
                    + "WHERE session_key_hash = ? FOR UPDATE", String.class, sessionHash);
            Session session = activeSession(sessionHash, now).orElse(null);
            if (session == null || !"MEMBER".equals(session.principalType()) || session.memberId() == null) {
                return Optional.<Journey>empty();
            }
            jdbc.update("""
                    UPDATE storefront_journeys SET end_reason = CASE
                        WHEN ended_at IS NULL THEN 'NEW_JOURNEY' ELSE end_reason END,
                        state = CASE WHEN ended_at IS NULL THEN 'COMPLETED' ELSE state END,
                        revision = revision + CASE WHEN ended_at IS NULL THEN 1 ELSE 0 END,
                        last_activity_at = ?, ended_at = COALESCE(ended_at, ?) WHERE id = ?
                    """, ts(now), ts(now), session.journeyId());
            Device device = findDeviceById(session.deviceId()).orElseThrow();
            String scopedUserId = "storefront:member:" + session.memberId();
            insertJourney(device, "MEMBER", null, session.memberId(), conversationId, journeyId,
                    scopedUserId, now, journeyExpiresAt);
            jdbc.update("UPDATE storefront_sessions SET journey_id = ?, scoped_user_id = ?, last_seen_at = ? "
                            + "WHERE session_key_hash = ? AND revoked_at IS NULL",
                    journeyId, scopedUserId, ts(now), sessionHash);
            return findJourney(journeyId);
        });
    }

    @Override
    public boolean endJourney(String sessionHash, String journeyId, String reason, Instant now) {
        return transactions.execute(status -> {
            Session session = activeSession(sessionHash, now).orElse(null);
            if (session == null || !session.journeyId().equals(journeyId)) return false;
            int ended = jdbc.update("""
                    UPDATE storefront_journeys SET state = 'COMPLETED', revision = revision + 1,
                        last_activity_at = ?, ended_at = ?, end_reason = ?
                    WHERE id = ? AND ended_at IS NULL
                    """, ts(now), ts(now), safeReason(reason), journeyId);
            if (ended == 1 && "GUEST".equals(session.principalType())) {
                jdbc.update("UPDATE storefront_sessions SET revoked_at = ? WHERE session_key_hash = ?",
                        ts(now), sessionHash);
            }
            return ended == 1;
        });
    }

    @Override
    public boolean revokeSession(String sessionHash, String reason, Instant now) {
        return transactions.execute(status -> {
            Session session = activeSession(sessionHash, now).orElse(null);
            if (session == null) return false;
            jdbc.update("""
                    UPDATE storefront_journeys SET state = 'COMPLETED', revision = revision + 1,
                        last_activity_at = ?,
                        end_reason = CASE WHEN ended_at IS NULL THEN ? ELSE end_reason END,
                        ended_at = COALESCE(ended_at, ?)
                    WHERE id = ?
                    """, ts(now), safeReason(reason), ts(now), session.journeyId());
            return jdbc.update("UPDATE storefront_sessions SET revoked_at = ? WHERE session_key_hash = ? "
                    + "AND revoked_at IS NULL", ts(now), sessionHash) == 1;
        });
    }

    private void insertJourney(Device device, String principalType, String visitorId, String memberId,
                               String conversationId, String journeyId, String scopedUserId, Instant now,
                               Instant journeyExpiresAt) {
        jdbc.update("""
                INSERT INTO storefront_journeys(id, store_id, device_id, principal_type, visitor_id,
                    member_id, conversation_id, scoped_user_id, state, revision, started_at,
                    last_activity_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'NEW', 0, ?, ?, ?)
                """, journeyId, device.storeId(), device.id(), principalType, visitorId, memberId,
                conversationId, scopedUserId, ts(now), ts(now), ts(journeyExpiresAt));
    }

    private void retireDeviceSessions(String deviceId, Instant now) {
        // Serialize replacement on one kiosk so two nearly simultaneous starts cannot both remain active.
        jdbc.queryForObject("SELECT id FROM storefront_devices WHERE id = ? FOR UPDATE",
                String.class, deviceId);
        jdbc.update("""
                UPDATE storefront_journeys j
                JOIN storefront_sessions s ON s.journey_id = j.id
                SET j.state = 'COMPLETED', j.revision = j.revision + 1,
                    j.last_activity_at = ?, j.ended_at = ?, j.end_reason = 'NEXT_CUSTOMER'
                WHERE s.device_id = ? AND s.revoked_at IS NULL AND j.ended_at IS NULL
                """, ts(now), ts(now), deviceId);
        jdbc.update("""
                UPDATE storefront_sessions SET revoked_at = ?
                WHERE device_id = ? AND revoked_at IS NULL
                """, ts(now), deviceId);
    }

    private void retireMemberSessions(String memberId, Instant now) {
        jdbc.queryForObject("SELECT id FROM storefront_member_accounts WHERE id = ? FOR UPDATE",
                String.class, memberId);
        jdbc.update("""
                UPDATE storefront_journeys j
                JOIN storefront_sessions s ON s.journey_id = j.id
                SET j.state = 'COMPLETED', j.revision = j.revision + 1,
                    j.last_activity_at = ?, j.ended_at = ?, j.end_reason = 'MEMBER_RELOGIN'
                WHERE s.member_id = ? AND s.revoked_at IS NULL AND j.ended_at IS NULL
                """, ts(now), ts(now), memberId);
        jdbc.update("UPDATE storefront_sessions SET revoked_at = ? "
                + "WHERE member_id = ? AND revoked_at IS NULL", ts(now), memberId);
    }

    private void insertSession(Device device, String sessionHash, String principalType, String memberId,
                               String journeyId, String scopedUserId, Instant now, Instant expiresAt) {
        jdbc.update("""
                INSERT INTO storefront_sessions(session_key_hash, store_id, device_id, principal_type,
                    member_id, journey_id, scoped_user_id, created_at, last_seen_at, expires_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, sessionHash, device.storeId(), device.id(), principalType, memberId, journeyId,
                scopedUserId, ts(now), ts(now), ts(expiresAt));
    }

    private Optional<Device> findDeviceById(String deviceId) {
        return jdbc.query("""
                SELECT d.id, d.store_id, s.store_code, s.display_name AS store_name,
                    d.device_code, d.display_name AS device_name, d.last_seen_at
                FROM storefront_devices d JOIN storefront_stores s ON s.id = d.store_id
                WHERE d.id = ?
                """, JdbcStorefrontIdentityRepository::mapDevice, deviceId).stream().findFirst();
    }

    private Optional<Journey> findJourney(String journeyId) {
        return jdbc.query("""
                SELECT id, store_id, device_id, principal_type, visitor_id, member_id, conversation_id,
                    scoped_user_id, state, revision, started_at, last_activity_at, expires_at,
                    ended_at, end_reason FROM storefront_journeys WHERE id = ?
                """, JdbcStorefrontIdentityRepository::mapJourney, journeyId).stream().findFirst();
    }

    private static Device mapDevice(ResultSet rs, int row) throws SQLException {
        return new Device(rs.getString("id"), rs.getLong("store_id"), rs.getString("store_code"),
                rs.getString("store_name"), rs.getString("device_code"), rs.getString("device_name"),
                instant(rs.getTimestamp("last_seen_at")));
    }

    private static Member mapMember(ResultSet rs, int row) throws SQLException {
        return new Member(rs.getString("id"), rs.getLong("store_id"), rs.getLong("app_user_id"),
                rs.getString("login_name"), rs.getString("display_name"), rs.getString("password_hash"),
                rs.getString("scoped_user_id"));
    }

    private static Journey mapJourney(ResultSet rs, int row) throws SQLException {
        return new Journey(rs.getString("id"), rs.getLong("store_id"), rs.getString("device_id"),
                rs.getString("principal_type"), rs.getString("visitor_id"), rs.getString("member_id"),
                rs.getString("conversation_id"), rs.getString("scoped_user_id"), rs.getString("state"),
                rs.getLong("revision"), instantRequired(rs.getTimestamp("started_at")),
                instantRequired(rs.getTimestamp("last_activity_at")),
                instantRequired(rs.getTimestamp("expires_at")), instant(rs.getTimestamp("ended_at")),
                rs.getString("end_reason"));
    }

    private static Session mapSession(ResultSet rs, int row) throws SQLException {
        Journey journey = new Journey(rs.getString("j_id"), rs.getLong("store_id"),
                rs.getString("device_id"), rs.getString("principal_type"), rs.getString("visitor_id"),
                rs.getString("member_id"), rs.getString("conversation_id"), rs.getString("scoped_user_id"),
                rs.getString("state"), rs.getLong("revision"),
                instantRequired(rs.getTimestamp("started_at")),
                instantRequired(rs.getTimestamp("last_activity_at")),
                instantRequired(rs.getTimestamp("journey_expires_at")), instant(rs.getTimestamp("ended_at")),
                rs.getString("end_reason"));
        return new Session(rs.getString("session_key_hash"), rs.getLong("store_id"),
                rs.getString("store_code"), rs.getString("store_name"), rs.getString("device_id"),
                rs.getString("device_code"), rs.getString("principal_type"), rs.getString("member_id"),
                rs.getString("member_display_name"), rs.getString("journey_id"),
                rs.getString("scoped_user_id"), instantRequired(rs.getTimestamp("created_at")),
                instantRequired(rs.getTimestamp("last_seen_at")), instantRequired(rs.getTimestamp("expires_at")),
                journey);
    }

    private static Timestamp ts(Instant value) { return Timestamp.from(value); }
    private static Instant instantRequired(Timestamp value) { return value.toInstant(); }
    private static Instant instant(Timestamp value) { return value == null ? null : value.toInstant(); }
    private static String safeReason(String value) {
        if (value == null || value.isBlank()) return "USER_ENDED";
        String safe = value.strip().toUpperCase(java.util.Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");
        return safe.substring(0, Math.min(32, safe.length()));
    }
}
