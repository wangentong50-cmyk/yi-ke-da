package com.example.ykdsummer.fashion.domain;

import java.util.Locale;
import java.util.Set;

/** Business taxonomy and scope validation, never a natural-language intent router. */
public final class FashionPreferenceScope {
    private static final Set<String> PARENTS=Set.of("TOP","BOTTOM","OUTERWEAR","ONE_PIECE","SHOES","BAG","ACCESSORY");
    private FashionPreferenceScope() { }
    public static String type(String value, String source) {
        if (value == null || value.isBlank()) return Set.of("CURRENT_JOURNEY", "MEMBER_CONFIRMED","USER_SEARCH_FEEDBACK")
                .contains(source == null ? "" : source) ? "UNSCOPED_LEGACY" : "EXPLICIT_GLOBAL";
        String result = value.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("CATEGORY", "EXPLICIT_GLOBAL", "UNSCOPED_LEGACY").contains(result))
            throw new IllegalArgumentException("Invalid preference scope");
        return result;
    }
    public static String category(String code) {
        String value = code == null ? "" : code.strip().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "POLO_SHIRT" -> "POLO";
            default -> value;
        };
    }
    public static String key(String type, String code) {
        if (!"CATEGORY".equals(type)) return "";
        String value = category(code);
        if (!FashionAttributeCatalog.CATEGORIES.contains(value) || "ALL".equals(value))
            throw new IllegalArgumentException("Category scope is required");
        return value;
    }
    public static boolean applies(String type, String code, String parent, String subtype) {
        String scope = category(code);
        // A parent scope follows the garment's stored category, never a guessed hierarchy.
        // TOP therefore covers its shirts and knitwear, but not OUTERWEAR jackets.
        return "EXPLICIT_GLOBAL".equals(type) || "CATEGORY".equals(type) && !scope.isBlank()
                && (scope.equals(category(parent)) || scope.equals(category(subtype)));
    }
    /** Query/category overlap for a current explicit override; not the garment applicability test. */
    public static boolean overlaps(String type,String code,String requestedCategory) {
        if("EXPLICIT_GLOBAL".equals(type))return true;
        if(!"CATEGORY".equals(type))return false;
        String scope=category(code),requested=category(requestedCategory);
        if(scope.isBlank()||requested.isBlank())return false;
        if(scope.equals(requested))return true;
        // CARDIGAN appears in more than one search expansion, but distinct stored parents stay separate.
        if(PARENTS.contains(scope)&&PARENTS.contains(requested))return false;
        return !java.util.Collections.disjoint(expand(scope),expand(requested));
    }
    private static Set<String> expand(String category) {
        return "ONE_PIECE".equals(category)?Set.of("ONE_PIECE","DRESS","JUMPSUIT","ROMPER")
                :WardrobeSearchCriteria.categories(category);
    }
    public static int fitOrder(String value) {
        return switch (value == null ? "" : value) {
            case "SKINNY", "TIGHT" -> -1;
            case "SLIM", "FITTED" -> 0;
            case "REGULAR" -> 1;
            case "RELAXED" -> 2;
            case "LOOSE", "OVERSIZED" -> 3;
            default -> Integer.MIN_VALUE;
        };
    }
}
