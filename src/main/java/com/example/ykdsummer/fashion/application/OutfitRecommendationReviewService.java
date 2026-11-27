package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.fashion.domain.OutfitRecommendationResult;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.persistence.OutfitRecommendationRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/**
 * Read-only, evidence-backed review of the current outfit board.
 *
 * <p>This is deliberately separate from the recommendation hard gate. The
 * hard gate answers whether a recommendation is structurally safe to persist;
 * this service answers the follow-up question "how do the returned outfits
 * compare?" using the saved wardrobe attributes. Missing attributes are
 * reported as evidence gaps instead of being filled with visual guesses.</p>
 */
@Service
@ConditionalOnBean({FashionCoreService.class, OutfitRecommendationRepository.class})
public final class OutfitRecommendationReviewService {
    private static final Set<String> FORMAL_STYLES = Set.of(
            "FORMAL", "BUSINESS", "BUSINESS_CASUAL", "ELEGANT", "OFFICE", "通勤", "正式");
    private static final Set<String> CASUAL_STYLES = Set.of(
            "CASUAL", "SPORT", "STREET", "休闲", "运动", "街头");
    private static final Set<String> COMFORTABLE_FITS = Set.of(
            "LOOSE", "RELAXED", "OVERSIZED", "宽松", "宽大", "常规");
    private static final Set<String> RESTRICTIVE_FITS = Set.of(
            "SLIM", "SKINNY", "TIGHT", "TAILORED", "修身", "紧身");

    private final FashionCoreService wardrobe;
    private final OutfitRecommendationRepository recommendations;
    private final FashionSelectedOutfitStore selectedOutfits;

    public OutfitRecommendationReviewService(
            FashionCoreService wardrobe,
            OutfitRecommendationRepository recommendations,
            FashionSelectedOutfitStore selectedOutfits
    ) {
        this.wardrobe = wardrobe;
        this.recommendations = recommendations;
        this.selectedOutfits = selectedOutfits;
    }

    public ReviewResult review(String userId, Integer requestedRank) {
        if (!validUser(userId)) return ReviewResult.unavailable("当前会话身份不可用");
        List<ReviewOption> options = currentOptions(userId, requestedRank);
        if (options.isEmpty()) {
            return ReviewResult.unavailable("当前没有可核实的穿搭方案，请先完成一次真实搭配推荐");
        }

        Set<Long> itemIds = options.stream()
                .flatMap(option -> option.garments().stream())
                .map(GarmentFact::wardrobeItemId)
                .filter(id -> id > 0)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        Map<Long, WardrobeItem> owned = wardrobe.activeWardrobeItems(userId, 1000).stream()
                .filter(item -> itemIds.contains(item.id()))
                .collect(java.util.stream.Collectors.toMap(WardrobeItem::id, item -> item,
                        (left, right) -> left, LinkedHashMap::new));

        List<OptionReview> reviewed = options.stream()
                .map(option -> reviewOption(option, owned))
                .toList();
        OptionReview lowest = reviewed.stream()
                .min(Comparator.comparingDouble(OutfitRecommendationReviewService::sortScore))
                .orElse(null);
        String summary = lowest == null
                ? "当前方案的属性证据不足，暂时不能可靠比较。"
                : "第" + lowest.rank() + "套最需要优先修改；当前最低项是"
                + lowest.primaryIssue() + "。";
        return new ReviewResult("COMPLETED", summary, lowest == null ? 0 : lowest.rank(), reviewed);
    }

    public String userFacingText(ReviewResult result) {
        if (result == null || !result.completed()) {
            return result == null ? "当前没有可核实的穿搭评审结果。"
                    : result.summary();
        }
        StringBuilder text = new StringBuilder("我按已保存的真实衣橱属性逐套评审了当前方案：\n");
        for (OptionReview option : result.options()) {
            text.append("第").append(option.rank()).append("套：正式度 ")
                    .append(score(option.formality())).append("，舒适度 ")
                    .append(score(option.comfort())).append("，颜色协调性 ")
                    .append(score(option.colorHarmony())).append("，综合 ")
                    .append(score(option.overall())).append("（置信度=")
                    .append(option.confidence()).append("）。\n");
            if (!option.issues().isEmpty()) {
                text.append("  需要注意：").append(String.join("；", option.issues())).append("。\n");
            }
            if (!option.missingFields().isEmpty()) {
                text.append("  证据缺口：").append(String.join("、", option.missingFields())).append("。\n");
            }
        }
        text.append(result.summary());
        return text.toString();
    }

    private List<ReviewOption> currentOptions(String userId, Integer requestedRank) {
        FashionSelectedOutfitStore.Recommendation current = selectedOutfits == null
                ? null : selectedOutfits.current(userId).orElse(null);
        if (current != null) {
            return current.options().stream()
                    .filter(option -> requestedRank == null || option.rank() == requestedRank)
                    .map(option -> new ReviewOption(option.rank(), option.garments().stream()
                            .map(garment -> new GarmentFact(garment.wardrobeItemId(), garment.displayName(),
                                    garment.categoryCode(), garment.colorPrimary(), List.of(), "", "", List.of(),
                                    List.of(), "", garment.scope())).toList()))
                    .toList();
        }
        Optional<OutfitRecommendationResult> latest = recommendations.latest(userId);
        if (latest.isEmpty()) return List.of();
        return latest.orElseThrow().options().stream()
                .filter(option -> requestedRank == null || option.rank() == requestedRank)
                .map(option -> new ReviewOption(option.rank(), option.items().stream()
                        .map(item -> new GarmentFact(item.wardrobeItemId(), item.displayName(), item.categoryCode(),
                                item.colorPrimary(), List.of(), "", "", List.of(), List.of(), "",
                                "PERSONAL_WARDROBE")).toList()))
                .toList();
    }

    private OptionReview reviewOption(ReviewOption option, Map<Long, WardrobeItem> owned) {
        List<GarmentFact> enriched = option.garments().stream().map(fact -> {
            WardrobeItem item = owned.get(fact.wardrobeItemId());
            if (item == null) return fact;
            return new GarmentFact(item.id(), item.displayName(), item.categoryCode(), item.colorPrimary(),
                    item.styleTags(), item.fitCode(), item.patternCode(), item.seasonTags(), item.occasionTags(),
                    item.material(), fact.scope());
        }).toList();
        DimensionScore formality = formality(enriched);
        DimensionScore comfort = comfort(enriched);
        DimensionScore color = colorHarmony(enriched);
        Double overall = average(formality.score(), comfort.score(), color.score());
        List<String> issues = new ArrayList<>();
        if (below(formality.score(), 60d)) issues.add("正式度偏低");
        if (below(comfort.score(), 60d)) issues.add("舒适度偏低");
        if (below(color.score(), 60d)) issues.add("颜色协调性偏低");
        List<String> missing = new ArrayList<>();
        missing.addAll(formality.missing());
        missing.addAll(comfort.missing());
        missing.addAll(color.missing());
        missing = new ArrayList<>(new LinkedHashSet<>(missing));
        String confidence = confidence(formality, comfort, color);
        String primary = issues.isEmpty() ? "属性证据完整度" : issues.getFirst();
        return new OptionReview(option.rank(), formality.score(), comfort.score(), color.score(), overall,
                confidence, List.copyOf(mergeEvidence(formality, comfort, color)),
                List.copyOf(missing), List.copyOf(issues), primary);
    }

    private static DimensionScore formality(List<GarmentFact> garments) {
        List<Double> scores = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int knownGarments = 0;
        for (GarmentFact garment : garments) {
            double value = 50d;
            int known = 0;
            String style = joined(garment.styleTags());
            if (!style.isBlank()) {
                known++;
                if (containsAny(style, FORMAL_STYLES)) value += 25d;
                if (containsAny(style, CASUAL_STYLES)) value -= 15d;
            }
            String occasion = joined(garment.occasionTags());
            if (!occasion.isBlank()) {
                known++;
                if (containsAny(occasion, FORMAL_STYLES)) value += 15d;
            }
            if (!blank(garment.fitCode())) {
                known++;
                if (containsAny(garment.fitCode(), "TAILORED", "STRAIGHT", "修身", "直筒")) value += 10d;
                if (containsAny(garment.fitCode(), "OVERSIZED", "宽松")) value -= 5d;
            }
            if (!blank(garment.categoryCode())) {
                known++;
                if (containsAny(garment.categoryCode(), "BLAZER", "SHIRT", "TROUSERS", "DRESS", "西装", "衬衫")) value += 8d;
                if (containsAny(garment.categoryCode(), "T_SHIRT", "HOODIE", "SWEATPANTS", "JEANS", "卫衣", "T恤")) value -= 8d;
            }
            if (known == 0) missing.add("版型/风格/场景标签");
            else {
                knownGarments++;
                evidence.add(garment.displayName() + "的版型/风格标签");
                scores.add(clamp(value));
            }
        }
        return new DimensionScore(knownGarments == 0 ? null : average(scores), evidence, missing);
    }

    private static DimensionScore comfort(List<GarmentFact> garments) {
        List<Double> scores = new ArrayList<>();
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int knownGarments = 0;
        for (GarmentFact garment : garments) {
            double value = 60d;
            int known = 0;
            if (!blank(garment.fitCode())) {
                known++;
                if (containsAny(garment.fitCode(), COMFORTABLE_FITS)) value += 20d;
                if (containsAny(garment.fitCode(), RESTRICTIVE_FITS)) value -= 12d;
            }
            if (!blank(garment.material())) {
                known++;
                if (containsAny(garment.material(), "COTTON", "LINEN", "JERSEY", "KNIT", "棉", "麻", "针织")) value += 12d;
                if (containsAny(garment.material(), "LEATHER", "皮革")) value -= 8d;
            }
            if (!joined(garment.seasonTags()).isBlank()) {
                known++;
                evidence.add(garment.displayName() + "的季节标签");
            }
            if (known == 0) missing.add("版型/材质/季节标签");
            else {
                knownGarments++;
                evidence.add(garment.displayName() + "的版型或材质标签");
                scores.add(clamp(value));
            }
        }
        return new DimensionScore(knownGarments == 0 ? null : average(scores), evidence, missing);
    }

    private static DimensionScore colorHarmony(List<GarmentFact> garments) {
        List<String> colors = garments.stream().map(GarmentFact::colorPrimary)
                .map(OutfitRecommendationReviewService::colorFamily)
                .filter(value -> !value.isBlank()).toList();
        List<String> evidence = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        if (colors.size() < garments.size()) missing.add("主色标签");
        if (colors.size() < 2) {
            return new DimensionScore(null,
                    colors.isEmpty() ? List.of() : List.of("已知主色数量不足以比较完整配色"), missing);
        }
        double total = 0d;
        int pairs = 0;
        for (int left = 0; left < colors.size(); left++) {
            for (int right = left + 1; right < colors.size(); right++) {
                total += colorPair(colors.get(left), colors.get(right));
                pairs++;
            }
        }
        evidence.add("已保存主色标签：" + String.join("、", colors));
        return new DimensionScore(round(total / pairs * 100d), evidence, missing);
    }

    private static double colorPair(String left, String right) {
        if (left.equals(right)) return .95d;
        Set<String> neutral = Set.of("BLACK", "WHITE", "GRAY", "BEIGE", "BROWN", "NAVY");
        if (neutral.contains(left) && neutral.contains(right)) return .90d;
        if (neutral.contains(left) || neutral.contains(right)) return .84d;
        if ((left.equals("BLUE") && right.equals("ORANGE")) || (left.equals("ORANGE") && right.equals("BLUE"))) return .78d;
        if ((left.equals("RED") && right.equals("GREEN")) || (left.equals("GREEN") && right.equals("RED"))) return .38d;
        if ((left.equals("PURPLE") && right.equals("YELLOW")) || (left.equals("YELLOW") && right.equals("PURPLE"))) return .55d;
        return .68d;
    }

    private static String colorFamily(String value) {
        String color = safe(value).toUpperCase(Locale.ROOT);
        if (containsAny(color, "BLACK", "黑")) return "BLACK";
        if (containsAny(color, "WHITE", "白")) return "WHITE";
        if (containsAny(color, "GRAY", "GREY", "灰")) return "GRAY";
        if (containsAny(color, "BEIGE", "CREAM", "米", "卡其")) return "BEIGE";
        if (containsAny(color, "BROWN", "棕", "咖")) return "BROWN";
        if (containsAny(color, "NAVY", "藏青")) return "NAVY";
        if (containsAny(color, "BLUE", "蓝")) return "BLUE";
        if (containsAny(color, "RED", "红")) return "RED";
        if (containsAny(color, "GREEN", "绿")) return "GREEN";
        if (containsAny(color, "ORANGE", "橙")) return "ORANGE";
        if (containsAny(color, "PURPLE", "紫")) return "PURPLE";
        if (containsAny(color, "YELLOW", "黄")) return "YELLOW";
        return "";
    }

    private static List<String> mergeEvidence(DimensionScore... dimensions) {
        LinkedHashSet<String> values = new LinkedHashSet<>();
        for (DimensionScore dimension : dimensions) values.addAll(dimension.evidence());
        return List.copyOf(values);
    }

    private static String confidence(DimensionScore... dimensions) {
        int known = 0;
        int total = dimensions.length;
        for (DimensionScore dimension : dimensions) {
            if (dimension.score() != null && dimension.missing().isEmpty()) known++;
        }
        return known == total ? "HIGH" : known > 0 ? "MEDIUM" : "LOW";
    }

    private static double sortScore(OptionReview option) {
        return option.overall() == null ? 0d : option.overall();
    }

    private static Double average(Double... values) {
        List<Double> known = java.util.Arrays.stream(values).filter(value -> value != null).toList();
        return known.isEmpty() ? null : round(known.stream().mapToDouble(Double::doubleValue).average().orElse(0d));
    }

    private static Double average(List<Double> values) {
        return values == null || values.isEmpty() ? null
                : round(values.stream().mapToDouble(Double::doubleValue).average().orElse(0d));
    }

    private static boolean below(Double value, double threshold) {
        return value != null && value < threshold;
    }

    private static String score(Double value) {
        return value == null ? "证据不足" : String.format(Locale.ROOT, "%.0f/100", value);
    }

    private static double clamp(double value) { return Math.max(0d, Math.min(100d, value)); }
    private static double round(double value) { return Math.round(value * 10d) / 10d; }
    private static boolean blank(String value) { return safe(value).isBlank(); }
    private static String joined(List<String> values) {
        return values == null ? "" : values.stream().filter(value -> !blank(value))
                .map(value -> value.toUpperCase(Locale.ROOT)).reduce((left, right) -> left + " " + right).orElse("");
    }
    private static boolean containsAny(String value, Set<String> values) {
        String normalized = safe(value).toUpperCase(Locale.ROOT);
        return values.stream().map(item -> safe(item).toUpperCase(Locale.ROOT)).anyMatch(normalized::contains);
    }
    private static boolean containsAny(String value, String... values) {
        String normalized = safe(value).toUpperCase(Locale.ROOT);
        for (String item : values) if (normalized.contains(safe(item).toUpperCase(Locale.ROOT))) return true;
        return false;
    }
    private static boolean validUser(String value) { return value != null && !value.isBlank() && !"unknown".equalsIgnoreCase(value); }
    private static String safe(String value) { return value == null ? "" : value.replace('\u0000', ' ').strip(); }

    public record ReviewResult(String status, String summary, int lowestRank, List<OptionReview> options) {
        public ReviewResult {
            status = safe(status);
            summary = safe(summary);
            lowestRank = Math.max(0, lowestRank);
            options = options == null ? List.of() : List.copyOf(options);
        }

        public boolean completed() { return !options.isEmpty() && "COMPLETED".equals(status); }
        static ReviewResult unavailable(String summary) { return new ReviewResult("NO_CURRENT_OUTFIT", summary, 0, List.of()); }
    }

    public record OptionReview(
            int rank,
            Double formality,
            Double comfort,
            Double colorHarmony,
            Double overall,
            String confidence,
            List<String> evidence,
            List<String> missingFields,
            List<String> issues,
            String primaryIssue
    ) {
        public OptionReview {
            rank = Math.max(1, rank);
            confidence = safe(confidence);
            evidence = evidence == null ? List.of() : List.copyOf(evidence);
            missingFields = missingFields == null ? List.of() : List.copyOf(missingFields);
            issues = issues == null ? List.of() : List.copyOf(issues);
            primaryIssue = safe(primaryIssue);
        }
    }

    private record ReviewOption(int rank, List<GarmentFact> garments) { }
    private record DimensionScore(Double score, List<String> evidence, List<String> missing) { }
    private record GarmentFact(long wardrobeItemId, String displayName, String categoryCode,
                               String colorPrimary, List<String> styleTags, String fitCode,
                               String patternCode, List<String> seasonTags, List<String> occasionTags,
                               String material, String scope) { }
}
