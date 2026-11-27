package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.FashionAttributeNormalizer;
import com.example.ykdsummer.fashion.domain.FashionProductSearch;
import com.example.ykdsummer.fashion.domain.FashionQueryIntentResolver;
import com.example.ykdsummer.fashion.domain.FashionSearchExclusions;
import com.example.ykdsummer.fashion.domain.FashionSearchRelaxations;
import com.example.ykdsummer.fashion.domain.FashionSearchScope;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/** Applies narrowly-scoped follow-up corrections to the previous fashion query. */
@Component
public class FashionQueryRefinementService {
    private static final List<String> REFINEMENT_MARKERS = List.of(
            "换成", "改成", "改为", "不是", "不要", "只看", "只要", "排除", "去掉", "不想要", "别要", "换个", "换一种"
    );
    private static final List<String> COLORS = List.of(
            "炭灰色", "深灰色", "浅灰色", "蓝灰色", "牛仔蓝", "藏青色", "深蓝色", "米白色", "象牙白",
            "卡其色", "咖啡色", "棕色", "黑色", "白色", "灰色", "蓝色", "红色", "绿色", "黄色", "米色"
    );

    public FashionSearchContext merge(FashionSearchContext previous, FashionSearchContext requested) {
        if (requested == null) return null;
        String raw = clean(requested.rawQuery());
        FashionSearchExclusions detectedExclusions = exclusions(raw);
        Set<String> detectedRelaxations = allowedRelaxations(raw);
        // A fresh recommendation/search must start a new constraint set even
        // when it contains words such as “排除/不要”. Otherwise a short child
        // prefetch can inherit a positive color/category from an earlier turn
        // and emit contradictory criteria such as color=WHITE plus exclude=WHITE.
        if (previous == null || !isRefinement(raw) || isFreshSearch(raw)) {
            FashionSearchContext direct = enrichDirectRequest(requested, detectedExclusions);
            Set<String> directRelaxations = FashionSearchRelaxations.merge(
                    requested.allowedRelaxations(), detectedRelaxations);
            return directRelaxations.equals(requested.allowedRelaxations())
                    ? direct : direct.withAllowedRelaxations(directRelaxations);
        }
        FashionSearchScope scope = explicitScope(requested.scope(), previous.scope());
        String category = first(requested.categoryCode(), category(raw), previous.categoryCode());
        String color = first(requested.color(), color(raw), previous.color());
        String fit = first(requested.fitCode(), fit(raw), previous.fitCode());
        String keyword = join(previous.keyword(), requested.keyword());
        String query = join(previous.rawQuery(), raw);
        FashionSearchExclusions mergedExclusions = previous.exclusions()
                .merge(requested.exclusions()).merge(detectedExclusions);
        Set<String> mergedRelaxations = scope == previous.scope()
                ? FashionSearchRelaxations.merge(
                        FashionSearchRelaxations.merge(previous.allowedRelaxations(), requested.allowedRelaxations()),
                        detectedRelaxations)
                : Set.of();
        return previous.with(scope, query, keyword, category, color,
                requested.styleTags().isEmpty() ? previous.styleTags() : requested.styleTags(),
                fit, requested.patternCode().isBlank() ? previous.patternCode() : requested.patternCode(),
                requested.seasonTags().isEmpty() ? previous.seasonTags() : requested.seasonTags(),
                requested.occasionTags().isEmpty() ? previous.occasionTags() : requested.occasionTags(),
                requested.material().isBlank() ? previous.material() : requested.material(),
                requested.limit() > 0 ? requested.limit() : previous.limit(), mergedExclusions, mergedRelaxations);
    }

    /**
     * A first natural-language request must be parsed just like a follow-up
     * correction.  The model may omit optional tool fields, so the backend
     * fills only constraints that are explicitly recognizable and leaves the
     * rest untouched.  This keeps the source boundary and exact-name lane
     * intact while preventing a rich request from silently becoming "all".
     */
    private FashionSearchContext enrichDirectRequest(
            FashionSearchContext requested, FashionSearchExclusions detectedExclusions
    ) {
        FashionProductSearch product = new FashionProductSearch(
                requested.keyword(), requested.categoryCode(), requested.color(),
                first(requested.styleTags()), first(requested.seasonTags()), first(requested.occasionTags()),
                requested.fitCode(), null, null, requested.limit(),
                requested.exclusions().merge(detectedExclusions), requested.allowedRelaxations());
        WardrobeSearchCriteria criteria = FashionQueryIntentResolver.resolve(product, requested.scope()).criteria();
        String category = first(requested.categoryCode(), category(requested.rawQuery()));
        String color = first(requested.color(), criteria.color());
        List<String> styles = union(requested.styleTags(), criteria.styleTags());
        String fit = first(requested.fitCode(), criteria.fitCode());
        String pattern = first(requested.patternCode(), criteria.patternCode());
        List<String> seasons = requested.seasonTags().isEmpty()
                ? new ArrayList<>(criteria.seasonTags()) : requested.seasonTags();
        List<String> occasions = requested.occasionTags().isEmpty()
                ? new ArrayList<>(criteria.occasionTags()) : requested.occasionTags();
        // Personal wardrobe rows commonly store “通勤” as an occasion, while
        // public references often store the same concept as a style tag. For a
        // natural-language personal request, keep the source-specific meaning
        // instead of imposing a hard COMMUTER style filter that can erase valid
        // items carrying the correct COMMUTE occasion.
        if (requested.scope() == FashionSearchScope.PERSONAL_WARDROBE
                && requested.styleTags().isEmpty()
                && styles.contains("COMMUTER")) {
            styles = styles.stream().filter(value -> !"COMMUTER".equals(value)).toList();
            if (requested.occasionTags().isEmpty() && !occasions.contains("COMMUTE")) {
                occasions = new ArrayList<>(occasions);
                occasions.add("COMMUTE");
            }
        }
        String material = first(requested.material(), criteria.material());
        FashionSearchExclusions exclusions = requested.exclusions().merge(detectedExclusions)
                .merge(new FashionSearchExclusions(criteria.excludedCategoryCodes(), criteria.excludedColors(),
                        criteria.excludedMaterials()));
        boolean changed = !category.equals(requested.categoryCode())
                || !color.equals(requested.color())
                || !styles.equals(requested.styleTags())
                || !fit.equals(requested.fitCode())
                || !pattern.equals(requested.patternCode())
                || !seasons.equals(requested.seasonTags())
                || !occasions.equals(requested.occasionTags())
                || !material.equals(requested.material())
                || !exclusions.equals(requested.exclusions());
        if (!changed) return requested;
        return requested.with(requested.scope(), requested.rawQuery(), requested.keyword(), category, color,
                styles, fit, pattern, seasons, occasions, material, requested.limit(), exclusions);
    }

    private static List<String> union(List<String> first, Set<String> second) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        if (first != null) values.addAll(first);
        if (second != null) values.addAll(second);
        return List.copyOf(values);
    }

    private static String first(List<String> values) {
        return values == null || values.isEmpty() ? "" : values.getFirst();
    }

    private static String first(String preferred, String fallback) {
        return preferred != null && !preferred.isBlank()
                ? preferred : fallback == null ? "" : fallback;
    }

    public boolean isRefinement(String request) {
        String raw = clean(request);
        return !raw.isBlank() && REFINEMENT_MARKERS.stream().anyMatch(raw::contains);
    }

    static boolean isFreshSearch(String request) {
        String raw = clean(request).replaceAll("\\s+", "");
        if (raw.isBlank()) return false;
        return containsAny(raw, "重新找", "重新搜索", "重新检索", "重新推荐", "新的候选",
                "新的推荐", "不要沿用之前", "不要使用之前", "不使用之前", "不要用之前")
                && containsAny(raw, "找", "搜", "搜索", "检索", "推荐", "候选", "搭配", "穿搭");
    }

    /**
     * Approval must name the relaxable dimension.  A bare “可以/好的” never
     * grants permission because it may be answering an unrelated question.
     */
    static Set<String> allowedRelaxations(String request) {
        String raw = clean(request);
        Set<String> result = new LinkedHashSet<>();
        if (containsAny(raw,
                "可以放宽颜色", "颜色可以放宽", "颜色可放宽", "颜色可以相近", "颜色相近也可以",
                "接受相近颜色", "接受近似颜色", "颜色差不多也可以", "颜色不用完全一样")) {
            result.add(FashionSearchRelaxations.COLOR_TONE);
        }
        if (containsAny(raw,
                "可以放宽版型", "版型可以放宽", "版型可放宽", "版型可以相近", "版型相近也可以",
                "接受相近版型", "接受近似版型", "版型差不多也可以", "版型不用完全一样",
                "可以放宽廓形", "廓形可以放宽")) {
            result.add(FashionSearchRelaxations.FIT);
        }
        if (containsAny(raw, "颜色和版型都可以", "颜色、版型都可以", "颜色版型都可以")) {
            result.add(FashionSearchRelaxations.COLOR_TONE);
            result.add(FashionSearchRelaxations.FIT);
        }
        return Set.copyOf(result);
    }

    private static FashionSearchScope explicitScope(
            FashionSearchScope requested, FashionSearchScope previous
    ) {
        if (requested != null && requested != FashionSearchScope.AMBIGUOUS) return requested;
        return previous == null ? FashionSearchScope.AMBIGUOUS : previous;
    }

    private static String category(String raw) {
        if (containsAny(raw, "牛仔短裤", "丹宁短裤")) return "DENIM_SHORTS";
        if (containsAny(raw, "不是短裤", "换成长裤", "改成长裤")) return "PANTS";
        if (containsAny(raw, "不要短裤", "排除短裤", "去掉短裤", "不想要短裤")) return "";
        if (containsAny(raw, "连帽卫衣", "连帽上衣")) return "HOODIE";
        if (containsAny(raw, "无帽卫衣", "圆领卫衣")) return "SWEATSHIRT";
        if (raw.contains("卫衣")) return "SWEATSHIRT";
        if (raw.contains("短裤")) return "SHORTS";
        if (raw.contains("休闲裤")) return "CASUAL_PANTS";
        if (raw.contains("工装裤")) return "CARGO_PANTS";
        if (raw.contains("西裤")) return "TROUSERS";
        if (raw.contains("运动裤")) return "SWEATPANTS";
        if (raw.contains("牛仔裤")) return "JEANS";
        if (raw.contains("直筒裤")) return "STRAIGHT_PANTS";
        if (containsAny(raw, "裤子", "长裤", "宽松裤", "阔腿裤", "窄脚裤", "小脚裤", "锥形裤")) return "PANTS";
        if (raw.contains("下装")) return "BOTTOM";
        if (containsAny(raw, "针织上衣", "针织衫", "毛衣")) return "KNIT_TOP";
        if (containsAny(raw, "上衣", "上装")) return "TOP";
        if (raw.contains("外套")) return "OUTERWEAR";
        return "";
    }

    private static FashionSearchExclusions exclusions(String raw) {
        Set<String> categories = new java.util.LinkedHashSet<>();
        Set<String> colors = new java.util.LinkedHashSet<>();
        Set<String> materials = new java.util.LinkedHashSet<>();
        Set<String> patterns = new java.util.LinkedHashSet<>();
        if (negates(raw, "短裤")) {
            categories.add("SHORTS");
            categories.add("DENIM_SHORTS");
        }
        if (negates(raw, "牛仔") || negates(raw, "丹宁")) {
            categories.add("JEANS");
            categories.add("DENIM_SHORTS");
            materials.add("DENIM");
        }
        if (negates(raw, "裙子") || negates(raw, "裙")) categories.add("SKIRT");
        String detectedColor = color(raw);
        if (!detectedColor.isBlank() && COLORS.stream().anyMatch(value -> negates(raw, value))) {
            colors.add(detectedColor);
        }
        if (negates(raw, "条纹")) patterns.add("STRIPED");
        if (negates(raw, "格纹", "格子", "棋盘格")) patterns.add("CHECKED");
        if (negates(raw, "印花", "图案")) patterns.add("PRINT");
        if (negates(raw, "纯色", "无图案")) patterns.add("SOLID");
        return new FashionSearchExclusions(categories, colors, materials, patterns,
                Set.of(), Set.of(), Set.of(), Set.of());
    }

    private static boolean negates(String raw, String... values) {
        if (raw == null || values == null || values.length == 0) return false;
        String normalizedRaw = raw.replace(" ", "");
        List<String> markers = List.of("不要", "不是", "排除", "去掉", "不想要", "别要");
        for (String value : values) {
            if (value == null || value.isBlank()) continue;
            String normalizedValue = value.replace(" ", "");
            for (String marker : markers) {
                int from = 0;
                while (from < normalizedRaw.length()) {
                    int start = normalizedRaw.indexOf(marker, from);
                    if (start < 0) break;
                    int clauseStart = start + marker.length();
                    int clauseEnd = firstBoundary(normalizedRaw, clauseStart);
                    if (normalizedRaw.substring(clauseStart, clauseEnd).contains(normalizedValue)) return true;
                    from = clauseStart;
                }
            }
        }
        return false;
    }

    private static int firstBoundary(String value, int from) {
        int end = value.length();
        for (char boundary : new char[] {'，', ',', '。', ';', '；', '！', '!', '？', '?', '\n'}) {
            int index = value.indexOf(boundary, from);
            if (index >= 0 && index < end) end = index;
        }
        return end;
    }

    private static String color(String raw) {
        return COLORS.stream().filter(raw::contains).findFirst().map(FashionAttributeNormalizer::token).orElse("");
    }

    private static String fit(String raw) {
        if (raw.contains("超宽松")) return "OVERSIZED";
        if (raw.contains("宽松")) return "RELAXED";
        if (containsAny(raw, "修身", "紧身")) return "SLIM";
        if (containsAny(raw, "窄脚", "小脚", "锥形")) return "TAPERED";
        if (raw.contains("直筒") && !raw.contains("直筒裤")) return "STRAIGHT";
        return "";
    }

    private static boolean containsAny(String value, String... candidates) {
        for (String candidate : candidates) if (value.contains(candidate)) return true;
        return false;
    }

    private static String first(String preferred, String detected, String fallback) {
        if (preferred != null && !preferred.isBlank()) return preferred;
        if (detected != null && !detected.isBlank()) return detected;
        return fallback == null ? "" : fallback;
    }

    private static String join(String left, String right) {
        String first = clean(left);
        String second = clean(right);
        if (first.isBlank()) return second;
        if (second.isBlank()) return first;
        return first + "；" + second;
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toLowerCase(Locale.ROOT);
    }
}
