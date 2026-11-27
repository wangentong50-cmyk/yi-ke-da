package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.persistence.FashionGarmentAnchorRepository;
import com.example.ykdsummer.fashion.persistence.FashionGarmentAnchorRepository.Anchor;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** User-isolated stable garment identity shared by personal and external pairing flows. */
@Component
public class FashionGarmentAnchorStore {
    private final Cache<String, Anchor> anchors = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private final Cache<String, Anchor> sentImages = Caffeine.newBuilder()
            .maximumSize(50_000)
            .expireAfterAccess(Duration.ofMinutes(30))
            .build();
    private volatile FashionGarmentAnchorRepository durable;

    @Autowired(required = false)
    void setDurable(FashionGarmentAnchorRepository durable) {
        this.durable = durable;
    }

    public void select(String userId, Anchor anchor) {
        if (!validUser(userId) || anchor == null || safe(anchor.sourceScope()).isBlank()) return;
        Instant now = Instant.now();
        Anchor value = new Anchor(
                anchor.sourceScope(), anchor.wardrobeItemId(), anchor.candidateCode(), anchor.displayName(),
                anchor.role(), anchor.categoryCode(), anchor.colorPrimary(), anchor.assetOwner(), anchor.assetId(),
                anchor.assetVersion(), anchor.imageSha256(), now, now.plus(Duration.ofMinutes(30)));
        anchors.put(userId, value);
        FashionGarmentAnchorRepository repository = durable;
        if (repository != null) repository.save(userId, value);
    }

    public Optional<Anchor> current(String userId) {
        if (!validUser(userId)) return Optional.empty();
        Anchor cached = anchors.getIfPresent(userId);
        if (valid(cached)) return Optional.of(cached);
        FashionGarmentAnchorRepository repository = durable;
        if (repository == null) return Optional.empty();
        try {
            Optional<Anchor> restored = repository.latest(userId).filter(FashionGarmentAnchorStore::valid);
            restored.ifPresent(value -> anchors.put(userId, value));
            return restored;
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /** Resolves a quoted personal single-item image without trusting visual guessing. */
    public Optional<Anchor> currentByImageSha(String userId, String imageSha256) {
        String expected = safe(imageSha256).toLowerCase(java.util.Locale.ROOT);
        if (expected.isBlank()) return Optional.empty();
        Anchor sent = sentImages.getIfPresent(key(userId, expected));
        if (valid(sent)) return Optional.of(sent);
        return current(userId).filter(anchor -> expected.equals(safe(anchor.imageSha256()).toLowerCase(java.util.Locale.ROOT)));
    }

    /** Keeps a sent personal single-item image resolvable after another item is selected. */
    public void bindSentImage(String userId, byte[] bytes, Anchor anchor) {
        if (!validUser(userId) || bytes == null || bytes.length == 0 || !valid(anchor)) return;
        sentImages.put(key(userId, sha256(bytes)), anchor);
    }

    public String contextFor(String userId) {
        return current(userId).map(anchor -> """
                [内部服装单件锚点：仅用于工具执行，不得向用户展示内部编号]
                来源=%s；wardrobeItemId=%s；candidateCode=%s；名称=%s；角色=%s；类别=%s；颜色=%s；asset=%s:%s；imageSha256=%s。
                规则：用户说“它/这件/这条”时保持此锚点；未指定来源时先从个人衣柜找互补角色；
                只有用户明确要求外部，或个人衣柜无方案后明确同意外部，才允许跨来源检索。
                [/内部服装单件锚点]
                """.formatted(safe(anchor.sourceScope()), anchor.wardrobeItemId(), safe(anchor.candidateCode()),
                safe(anchor.displayName()), safe(anchor.role()), safe(anchor.categoryCode()), safe(anchor.colorPrimary()),
                safe(anchor.assetId()), anchor.assetVersion(), safe(anchor.imageSha256()))).orElse("");
    }

    public void clear(String userId) {
        if (!validUser(userId)) return;
        anchors.invalidate(userId);
        FashionGarmentAnchorRepository repository = durable;
        if (repository != null) repository.clear(userId);
    }

    private static boolean valid(Anchor anchor) {
        return anchor != null && anchor.expiresAt() != null && anchor.expiresAt().isAfter(Instant.now());
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank() && !"unknown".equalsIgnoreCase(userId);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    private static String key(String userId, String sha256) {
        return safe(userId) + '\u0001' + safe(sha256).toLowerCase(java.util.Locale.ROOT);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }
}
