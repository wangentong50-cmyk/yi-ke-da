package com.example.ykdsummer.fashion.runtime;

import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/** Short-lived, user-isolated lookup from a displayed 2 x 2 preview position to a wardrobe item. */
@Component
public class FashionWardrobePreviewSelectionStore {
    private static final int PAGE_SIZE = 4;
    private final Cache<String, PreviewSession> sessions = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(30))
            .build();
    private final Cache<ArtifactKey, PageArtifact> pageArtifacts = Caffeine.newBuilder()
            .maximumSize(50_000)
            .expireAfterWrite(Duration.ofMinutes(30))
            .build();
    private final Cache<String, PageArtifact> quotedPages = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();

    public void replace(String externalUserId, List<WardrobeItem> displayed) {
        if (safe(externalUserId).isBlank()) return;
        quotedPages.invalidate(externalUserId);
        put(externalUserId, displayed, Set.of());
    }

    /** Replaces the visible pages while keeping already shown items excluded. */
    public void advance(String externalUserId, List<WardrobeItem> displayed) {
        if (safe(externalUserId).isBlank()) return;
        quotedPages.invalidate(externalUserId);
        PreviewSession previous = sessions.getIfPresent(externalUserId);
        Set<Long> seen = new LinkedHashSet<>();
        if (previous != null) {
            seen.addAll(previous.seenItemIds());
            previous.slots().stream().map(PreviewSlot::wardrobeItemId).forEach(seen::add);
        }
        put(externalUserId, displayed, seen);
    }

    public boolean hasActiveSession(String externalUserId) {
        return sessions.getIfPresent(externalUserId) != null;
    }

    public Set<Long> seenItemIds(String externalUserId) {
        PreviewSession session = sessions.getIfPresent(externalUserId);
        return session == null ? Set.of() : Set.copyOf(session.seenItemIds());
    }

    public void clear(String externalUserId) {
        if (!safe(externalUserId).isBlank()) {
            sessions.invalidate(externalUserId);
            quotedPages.invalidate(externalUserId);
        }
    }

    /** Records the exact contact-sheet bytes and the garment identity in every visible slot. */
    public void recordPageArtifact(String externalUserId, int pageNumber, byte[] bytes) {
        String user = safe(externalUserId);
        if (user.isBlank() || pageNumber < 1 || bytes == null || bytes.length == 0) return;
        PreviewSession session = sessions.getIfPresent(user);
        if (session == null) return;
        Map<String, Long> slots = new LinkedHashMap<>();
        for (PreviewSlot slot : session.slots()) {
            if (slot.pageNumber() == pageNumber) slots.put(slot.slot().displayName(), slot.wardrobeItemId());
        }
        if (!slots.isEmpty()) {
            pageArtifacts.put(new ArtifactKey(user, sha256(bytes)),
                    new PageArtifact(pageNumber, Map.copyOf(slots)));
        }
    }

    /** Resolves a quoted contact sheet without asking a vision model to guess its grid position. */
    public Optional<PageArtifact> resolvePageArtifact(String externalUserId, byte[] bytes) {
        String user = safe(externalUserId);
        if (user.isBlank() || bytes == null || bytes.length == 0) return Optional.empty();
        return Optional.ofNullable(pageArtifacts.getIfPresent(new ArtifactKey(user, sha256(bytes))));
    }

    /** Makes the exact quoted page authoritative for the next position selection. */
    public void activateQuotedPage(String externalUserId, PageArtifact page) {
        String user = safe(externalUserId);
        if (user.isBlank() || page == null || page.slots().isEmpty()) return;
        quotedPages.put(user, page);
    }

    private void put(String externalUserId, List<WardrobeItem> displayed, Set<Long> previousSeen) {
        List<PreviewSlot> slots = new ArrayList<>();
        LinkedHashSet<Long> seen = new LinkedHashSet<>(previousSeen == null ? Set.of() : previousSeen);
        if (displayed != null) {
            for (int index = 0; index < displayed.size(); index++) {
                WardrobeItem item = displayed.get(index);
                if (item == null) continue;
                slots.add(new PreviewSlot(index / PAGE_SIZE + 1, Slot.byIndex(index % PAGE_SIZE), item.id()));
                seen.add(item.id());
            }
        }
        if (slots.isEmpty()) sessions.invalidate(externalUserId);
        else sessions.put(externalUserId, new PreviewSession(List.copyOf(slots), Set.copyOf(seen)));
    }

    public Optional<Selection> select(String externalUserId, int pageNumber, String position) {
        Slot slot = Slot.parse(position).orElse(null);
        if (slot == null || pageNumber < 1) return Optional.empty();
        String user = safe(externalUserId);
        PageArtifact quoted = quotedPages.getIfPresent(user);
        if (quoted != null) {
            Long wardrobeItemId = quoted.slots().get(slot.displayName());
            if (wardrobeItemId == null) return Optional.empty();
            quotedPages.invalidate(user);
            return Optional.of(new Selection(quoted.pageNumber(), slot, wardrobeItemId));
        }
        PreviewSession session = sessions.getIfPresent(externalUserId);
        if (session == null) return Optional.empty();
        return session.slots().stream()
                .filter(value -> value.pageNumber() == pageNumber && value.slot() == slot)
                .findFirst()
                .map(value -> new Selection(value.pageNumber(), value.slot(), value.wardrobeItemId()));
    }

    public enum Slot {
        TOP_LEFT("左上"), TOP_RIGHT("右上"), BOTTOM_LEFT("左下"), BOTTOM_RIGHT("右下");
        private final String displayName;
        Slot(String displayName) { this.displayName = displayName; }
        public String displayName() { return displayName; }
        static Slot byIndex(int index) { return values()[Math.max(0, Math.min(index, values().length - 1))]; }
        static Optional<Slot> parse(String value) {
            return switch (safe(value).replace(" ", "").toUpperCase(Locale.ROOT)) {
                case "左上", "TOP_LEFT", "TOPLEFT", "1" -> Optional.of(TOP_LEFT);
                case "右上", "TOP_RIGHT", "TOPRIGHT", "2" -> Optional.of(TOP_RIGHT);
                case "左下", "BOTTOM_LEFT", "BOTTOMLEFT", "3" -> Optional.of(BOTTOM_LEFT);
                case "右下", "BOTTOM_RIGHT", "BOTTOMRIGHT", "4" -> Optional.of(BOTTOM_RIGHT);
                default -> Optional.empty();
            };
        }
    }

    public record Selection(int pageNumber, Slot slot, long wardrobeItemId) { }
    public record PageArtifact(int pageNumber, Map<String, Long> slots) {
        public PageArtifact {
            pageNumber = Math.max(1, pageNumber);
            slots = slots == null ? Map.of() : Map.copyOf(slots);
        }
    }
    private record PreviewSlot(int pageNumber, Slot slot, long wardrobeItemId) { }
    private record PreviewSession(List<PreviewSlot> slots, Set<Long> seenItemIds) { }
    private record ArtifactKey(String externalUserId, String sha256) { }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }
}
