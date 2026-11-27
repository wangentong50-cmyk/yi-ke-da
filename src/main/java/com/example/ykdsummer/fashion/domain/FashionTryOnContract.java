package com.example.ykdsummer.fashion.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Optional visual facts, frozen with an image task. Never claims physical measurements or fit. */
public record FashionTryOnContract(int version, List<Garment> garments, List<OriginalAppearance> originalAppearances) {
    public FashionTryOnContract(int version, List<Garment> garments) { this(version, garments, List.of()); }
    private static final Map<String, Set<String>> VALUES = Map.ofEntries(
            Map.entry("LENGTH", Set.of("REGULAR", "LONG", "LONG_LENGTH", "FULL_LENGTH", "SHORT", "SHORT_LENGTH", "SHORTS_LENGTH", "CROPPED", "ANKLE_LENGTH", "KNEE_LENGTH", "MIDI", "MAXI")),
            Map.entry("SLEEVE", Set.of("SLEEVELESS", "SHORT", "SHORT_SLEEVE", "HALF_SLEEVE", "THREE_QUARTER", "THREE_QUARTER_SLEEVE", "LONG", "LONG_SLEEVE")),
            Map.entry("FIT", Set.of("REGULAR", "SLIM", "FITTED", "LOOSE", "RELAXED", "OVERSIZED")),
            Map.entry("SILHOUETTE", Set.of("STRAIGHT", "STRAIGHT_CUT", "A_LINE", "H_LINE", "X_LINE", "FITTED", "SLIM", "LOOSE", "OVERSIZED", "WAISTED", "FLARED")),
            Map.entry("COLLAR", Set.of("CREW_NECK", "ROUND_NECK", "V_NECK", "POLO", "SHIRT_COLLAR", "STAND_COLLAR", "TURTLENECK", "HOODED", "LAPEL")),
            Map.entry("CLOSURE", Set.of("BUTTON", "BUTTONS", "BUTTON_FRONT", "ZIP", "ZIPPER", "PULLOVER", "OPEN_FRONT", "WRAP", "DRAWSTRING")),
            Map.entry("LEG_SHAPE", Set.of("STRAIGHT", "WIDE", "WIDE_LEG", "SLIM", "SKINNY", "TAPERED", "FLARED", "BOOTCUT")),
            Map.entry("SHOULDER", Set.of("REGULAR", "SET_IN", "DROP_SHOULDER", "DROPPED", "RAGLAN")),
            Map.entry("HEM_SHAPE", Set.of("STRAIGHT", "CURVED", "ASYMMETRIC", "HIGH_LOW", "SPLIT")),
            Map.entry("WEARING_MODE", Set.of("UNTUCKED", "TUCKED", "HALF_TUCKED", "OPEN", "CLOSED")));
    private static final Set<String> SOURCES = Set.of("CATALOG_ANNOTATION", "WARDROBE_ANNOTATION", "MERCHANT_CONFIRMED", "USER_CONFIRMED");

    public FashionTryOnContract {
        originalAppearances = version == 1 && originalAppearances != null ? List.copyOf(originalAppearances) : List.of();
        if (originalAppearances.size() > 2 || originalAppearances.stream().map(OriginalAppearance::role).distinct().count() != originalAppearances.size())
            throw new IllegalArgumentException("Ambiguous original garment appearances");
        garments = version == 1 && garments != null ? garments.stream().filter(g -> g != null && !g.facts().isEmpty()).limit(2).toList() : List.of();
        // Duplicate roles cannot provide an unambiguous review key; omit the optional contract.
        if (garments.stream().map(Garment::role).distinct().count() != garments.size()) garments = List.of();
        version = 1;
    }
    public static FashionTryOnContract empty() { return new FashionTryOnContract(1, List.of()); }
    public boolean present() { return !garments.isEmpty(); }
    public FashionTryOnContract withOriginalAppearances(List<OriginalAppearance> originals) {
        return new FashionTryOnContract(version, garments, originals);
    }
    /** An owned photograph is the appearance authority. No confirmed color names or palette values belong here. */
    public record OriginalAppearance(String role, String assetId, int assetVersion, String sourceSha256,
                                     List<List<Double>> locator) {
        public OriginalAppearance {
            role = token(role);
            if (!Set.of("TOP", "BOTTOM", "OUTERWEAR", "DRESS").contains(role)
                    || assetId == null || !assetId.matches("img_[a-zA-Z0-9]{12}") || assetVersion < 1
                    || sourceSha256 == null || !sourceSha256.matches("[a-fA-F0-9]{64}"))
                throw new IllegalArgumentException("Invalid original garment appearance");
            locator = locator == null ? List.of() : locator.stream().map(List::copyOf).toList();
            if (locator.size() > 40 || locator.stream().anyMatch(p -> p.size() != 2
                    || p.stream().anyMatch(v -> v == null || !Double.isFinite(v) || v < 0 || v > 1)))
                throw new IllegalArgumentException("Invalid original garment locator");
        }
    }
    public record Fact(String value, String source, double confidence) {
        public Fact { value = token(value); source = token(source); }
    }
    public record Garment(String role, String assetId, int assetVersion, Map<String, Fact> facts) {
        public Garment {
            role = token(role);
            assetId = assetId != null && assetId.matches("[A-Za-z0-9_-]{1,128}") ? assetId : "";
            var safe = new LinkedHashMap<String, Fact>();
            if (Set.of("TOP", "BOTTOM", "OUTERWEAR", "DRESS", "SINGLE").contains(role) && !assetId.isBlank() && assetVersion > 0 && facts != null) {
                for (String field : VALUES.keySet().stream().sorted().toList()) {
                    Fact f = facts.get(field);
                    if (f == null || !VALUES.get(field).contains(f.value()) || !SOURCES.contains(f.source())
                            || !Double.isFinite(f.confidence()) || f.confidence() < .85 || f.confidence() > 1) continue;
                    if (role.equals("BOTTOM") && Set.of("SLEEVE", "SHOULDER", "COLLAR").contains(field)) continue;
                    if (!role.equals("BOTTOM") && field.equals("LEG_SHAPE")) continue;
                    safe.put(field, f);
                }
            }
            facts = java.util.Collections.unmodifiableMap(safe);
        }
    }
    public List<String> reviewKeys() {
        return garments.stream().flatMap(g -> g.facts().keySet().stream().map(k -> g.role() + "_" + k)).toList();
    }
    /** Contains allowlisted codes only, not product descriptions or model-authored instructions. */
    public String guidance() {
        if (!present()) return "";
        var lines = new java.util.ArrayList<String>();
        for (Garment g : garments) g.facts().forEach((key, fact) -> lines.add(g.role() + "_" + key + "=" + fact.value()));
        return "\nOptional pinned garment visual attributes (schema 1):\n" + String.join("\n", lines)
                + "\nPreserve these known visual attributes without redesigning the product. Preserve length class, sleeve length and loose/relaxed/oversized volume when specified; natural fit must not mean making a loose garment slim."
                + " Do not invent measurements, body-relative hem positions, missing attributes or wearing modes. Natural drape, perspective and occlusion are allowed. These attributes describe appearance, not a physical sizing guarantee.\n";
    }
    public String reviewGuidance() {
        if (!present()) return "";
        return guidance() + "\n逐项核对上述已知属性；长款变短、长袖变短袖、宽松变修身或擅自改变明确穿法属于DIFFERENT。"
                + "属性未提供就不检查，不要求额外识别。图像透视、自然褶皱或遮挡不能当成改款；确实看不清时记录UNVERIFIABLE或NOT_VISIBLE，不能声称验证通过，也不推测厘米或实际松紧。\n";
    }
    private static String token(String value) { return value == null ? "" : value.strip().toUpperCase(Locale.ROOT); }
}
