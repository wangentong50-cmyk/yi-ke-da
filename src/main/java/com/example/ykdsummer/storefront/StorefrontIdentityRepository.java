package com.example.ykdsummer.storefront;

import java.time.Instant;
import java.util.Optional;

public interface StorefrontIdentityRepository {
    Device provisionDevice(String storeCode, String storeName, String deviceId, String deviceCode,
                           String deviceName, String activationTokenHash, Instant now);

    Optional<Device> activeDeviceByTokenHash(String activationTokenHash, Instant now);

    Optional<Device> activeDeviceById(String deviceId);

    Member createMember(Device device, String memberId, String loginName, String normalizedLogin,
                        String passwordHash, String displayName, Instant now);

    Optional<Member> findActiveMember(long storeId, String normalizedLogin);

    void recordLogin(String memberId, Instant now);

    StartedSession startGuest(Device device, String sessionKeyHash, String visitorId, String conversationId,
                              String journeyId, String scopedUserId, Instant now, Instant sessionExpiresAt,
                              Instant journeyExpiresAt);

    StartedSession startMember(Device device, Member member, String sessionKeyHash, String conversationId,
                               String journeyId, Instant now, Instant sessionExpiresAt, Instant journeyExpiresAt);

    Optional<Session> activeSession(String sessionKeyHash, Instant now);

    boolean touchSession(String sessionKeyHash, Instant now, Instant expiresAt);

    boolean touchActivity(String sessionKeyHash, String journeyId, Instant now,
                          Instant sessionExpiresAt, Instant journeyExpiresAt);

    boolean hasPendingWork(String journeyId, Instant now);

    boolean expireIdle(String sessionKeyHash, String deviceId, String journeyId, Instant now);

    Optional<Journey> startNextMemberJourney(String sessionKeyHash, String conversationId, String journeyId,
                                             Instant now, Instant journeyExpiresAt);

    boolean endJourney(String sessionKeyHash, String journeyId, String reason, Instant now);

    boolean revokeSession(String sessionKeyHash, String reason, Instant now);

    record Device(String id, long storeId, String storeCode, String storeName,
                  String deviceCode, String deviceName, Instant lastSeenAt) { }

    record Member(String id, long storeId, long appUserId, String loginName,
                  String displayName, String passwordHash, String scopedUserId) { }

    record Journey(String id, long storeId, String deviceId, String principalType, String visitorId,
                   String memberId, String conversationId, String scopedUserId, String state,
                   long revision, Instant startedAt, Instant lastActivityAt, Instant expiresAt,
                   Instant endedAt, String endReason) {
        public boolean active(Instant now) {
            return endedAt == null && expiresAt.isAfter(now);
        }
    }

    record Session(String sessionKeyHash, long storeId, String storeCode, String storeName,
                   String deviceId, String deviceCode, String principalType, String memberId,
                   String memberDisplayName, String journeyId, String scopedUserId,
                   Instant createdAt, Instant lastSeenAt, Instant expiresAt, Journey journey) { }

    record StartedSession(Session session, Journey journey) { }
}
