package com.example.ykdsummer.storefront;

import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Device;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Journey;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Member;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontIdentityService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final StorefrontIdentityRepository repository;
    private final StorefrontProperties properties;
    private final PasswordEncoder passwords;
    private final java.time.Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public StorefrontIdentityService(ObjectProvider<StorefrontIdentityRepository> repository, StorefrontProperties properties,
                                     PasswordEncoder passwords) {
        this(repository, properties, passwords, java.time.Clock.systemUTC());
    }

    StorefrontIdentityService(ObjectProvider<StorefrontIdentityRepository> repository, StorefrontProperties properties,
                              PasswordEncoder passwords, java.time.Clock clock) {
        this.repository = repository.getIfAvailable();
        this.properties = properties;
        this.passwords = passwords;
        this.clock = clock;
    }

    public Device activateDevice(String activationToken) {
        if (activationToken == null || activationToken.isBlank()) throw failure("DEVICE_TOKEN_REQUIRED", 400);
        return repository.activeDeviceByTokenHash(hash(activationToken.strip()), clock.instant())
                .orElseThrow(() -> failure("DEVICE_NOT_AUTHORIZED", 403));
    }

    public AuthSession startGuest(String deviceToken) {
        Device device = activateDevice(deviceToken);
        Instant now = clock.instant();
        String rawSession = randomToken();
        String visitorId = UUID.randomUUID().toString();
        var started = repository.startGuest(device, hash(rawSession), visitorId, UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), "storefront:guest:" + visitorId, now,
                now.plus(properties.getGuestSessionTtl()), now.plus(properties.getJourneyTtl()));
        return new AuthSession(rawSession, csrfToken(rawSession), started.session());
    }

    public AuthSession register(String deviceToken, String loginName, String password, String displayName) {
        Device device = activateDevice(deviceToken);
        String login = validateLogin(loginName);
        String normalized = normalizeLogin(login);
        String safePassword = validatePassword(password);
        String name = validateDisplayName(displayName, login);
        Instant now = clock.instant();
        Member member;
        try {
            member = repository.createMember(device, UUID.randomUUID().toString(), login, normalized,
                    passwords.encode(safePassword), name, now);
        } catch (DuplicateKeyException duplicate) {
            throw failure("MEMBER_ALREADY_EXISTS", 409);
        }
        return startMember(device, member, now);
    }

    public AuthSession login(String deviceToken, String loginName, String password) {
        Device device = activateDevice(deviceToken);
        String normalized = normalizeLogin(validateLogin(loginName));
        String supplied = password == null ? "" : password;
        Member member = repository.findActiveMember(device.storeId(), normalized).orElse(null);
        if (member == null || !passwords.matches(supplied, member.passwordHash())) {
            throw failure("INVALID_CREDENTIALS", 401);
        }
        Instant now = clock.instant();
        repository.recordLogin(member.id(), now);
        return startMember(device, member, now);
    }

    public Optional<Session> current(String rawSessionToken, String deviceToken) {
        if (rawSessionToken == null || rawSessionToken.isBlank()
                || deviceToken == null || deviceToken.isBlank()) return Optional.empty();
        Instant now = clock.instant();
        Device device = repository.activeDeviceByTokenHash(hash(deviceToken), now).orElse(null);
        if (device == null) return Optional.empty();
        Optional<Session> found = repository.activeSession(hash(rawSessionToken), now);
        if (found.isEmpty()) return Optional.empty();
        Session session = found.get();
        if (!device.id().equals(session.deviceId())) return Optional.empty();
        if ("GUEST".equals(session.principalType()) && !session.journey().active(now)) {
            repository.revokeSession(session.sessionKeyHash(), "GUEST_EXPIRED", now);
            return Optional.empty();
        }
        // Authentication checks and background polling are not customer activity.
        return found;
    }

    public Session activity(String rawSessionToken, String deviceToken, String journeyId, boolean processing) {
        Session session = requireCurrent(rawSessionToken, deviceToken);
        Instant now = clock.instant();
        if (journeyId == null || !journeyId.equals(session.journeyId())) throw failure("JOURNEY_NOT_OWNED", 409);
        if (!session.journey().active(now)) throw failure("JOURNEY_NOT_ACTIVE", 401);
        // A stuck browser cannot keep a deserted screen alive by claiming it is busy.
        if (processing && !repository.hasPendingWork(journeyId, now)) return session;
        Instant sessionExpiry = now.plus("MEMBER".equals(session.principalType())
                ? properties.getMemberSessionTtl() : properties.getGuestSessionTtl());
        if (!repository.touchActivity(session.sessionKeyHash(), journeyId, now, sessionExpiry,
                now.plus(properties.getJourneyTtl()))) throw failure("SESSION_NOT_ACTIVE", 401);
        return repository.activeSession(session.sessionKeyHash(), now)
                .orElseThrow(() -> failure("SESSION_NOT_ACTIVE", 401));
    }

    public void expireIdle(String rawSessionToken, String deviceToken, String journeyId) {
        Device device = activateDevice(deviceToken);
        if (rawSessionToken == null || rawSessionToken.isBlank() || journeyId == null || journeyId.isBlank()
                || !repository.expireIdle(hash(rawSessionToken), device.id(), journeyId, clock.instant()))
            throw failure("IDLE_NOT_REACHED", 409);
    }

    public Journey startNewJourney(String rawSessionToken, String deviceToken) {
        Session session = requireCurrent(rawSessionToken, deviceToken);
        if (!"MEMBER".equals(session.principalType())) throw failure("MEMBER_REQUIRED", 403);
        Instant now = clock.instant();
        return repository.startNextMemberJourney(session.sessionKeyHash(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), now, now.plus(properties.getJourneyTtl()))
                .orElseThrow(() -> failure("SESSION_NOT_ACTIVE", 401));
    }

    public void endJourney(String rawSessionToken, String deviceToken, String journeyId) {
        Session session = requireCurrent(rawSessionToken, deviceToken);
        if (journeyId == null || !MessageDigest.isEqual(session.journeyId().getBytes(StandardCharsets.UTF_8),
                journeyId.getBytes(StandardCharsets.UTF_8))) throw failure("JOURNEY_NOT_OWNED", 403);
        if (!repository.endJourney(session.sessionKeyHash(), journeyId, "USER_ENDED", clock.instant())) {
            throw failure("JOURNEY_NOT_ACTIVE", 409);
        }
    }

    public void logout(String rawSessionToken, String deviceToken) {
        current(rawSessionToken, deviceToken).ifPresent(session ->
                repository.revokeSession(session.sessionKeyHash(), "LOGOUT", clock.instant()));
    }

    public boolean validCsrf(String rawSessionToken, String csrf) {
        if (rawSessionToken == null || rawSessionToken.isBlank() || csrf == null || csrf.isBlank()) return false;
        return MessageDigest.isEqual(csrfToken(rawSessionToken).getBytes(StandardCharsets.UTF_8),
                csrf.getBytes(StandardCharsets.UTF_8));
    }

    public String csrfToken(String rawSessionToken) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(rawSessionToken.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal("ykd-storefront-csrf-v1".getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("Could not derive storefront CSRF token", impossible);
        }
    }

    public static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private AuthSession startMember(Device device, Member member, Instant now) {
        String rawSession = randomToken();
        var started = repository.startMember(device, member, hash(rawSession), UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), now, now.plus(properties.getMemberSessionTtl()),
                now.plus(properties.getJourneyTtl()));
        return new AuthSession(rawSession, csrfToken(rawSession), started.session());
    }

    private Session requireCurrent(String rawSessionToken, String deviceToken) {
        return current(rawSessionToken, deviceToken)
                .orElseThrow(() -> failure("SESSION_NOT_ACTIVE", 401));
    }

    private static String randomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String validateLogin(String value) {
        String login = value == null ? "" : Normalizer.normalize(value.strip(), Normalizer.Form.NFKC);
        if (login.length() < 3 || login.length() > 128
                || login.chars().anyMatch(ch -> Character.isWhitespace(ch) || Character.isISOControl(ch))) {
            throw failure("INVALID_LOGIN_NAME", 400);
        }
        return login;
    }

    private static String normalizeLogin(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static String validatePassword(String value) {
        if (value == null || value.length() < 10 || value.length() > 128) {
            throw failure("INVALID_PASSWORD", 400);
        }
        return value;
    }

    private static String validateDisplayName(String value, String fallback) {
        String safe = value == null ? "" : Normalizer.normalize(value.strip(), Normalizer.Form.NFKC);
        if (safe.isBlank()) safe = fallback;
        if (safe.length() > 80 || safe.chars().anyMatch(ch -> Character.isISOControl(ch))) {
            throw failure("INVALID_DISPLAY_NAME", 400);
        }
        return safe;
    }

    private static Failure failure(String code, int status) { return new Failure(code, status); }

    public record AuthSession(String rawSessionToken, String csrfToken, Session session) { }

    public static final class Failure extends RuntimeException {
        private final String code;
        private final int status;

        private Failure(String code, int status) {
            super(code);
            this.code = code;
            this.status = status;
        }

        public String code() { return code; }
        public int status() { return status; }
    }
}
