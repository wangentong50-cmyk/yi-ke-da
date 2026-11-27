package com.example.ykdsummer.ai.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the user's ordinal image references into a provider-safe edit order.
 *
 * <p>The original numbering remains user-facing. Providers commonly treat the first
 * image in a multi-image edit as the visual base, so an explicitly identified person
 * or subject is moved to that provider position without changing the meaning of
 * "第 N 张" in the prompt.</p>
 */
public final class ImageEditReferencePlanner {
    private static final String ORDINAL = "([0-9]+|[一二两三四五六七八九十百]+)";
    private static final Pattern SUBJECT_AFTER_ORDINAL = Pattern.compile(
            "第\\s*" + ORDINAL + "\\s*张(?:图片|图|照片)?(?:的)?\\s*(人物|模特|人像|主体|真人|脸|背景|动作|姿势)");
    private static final Pattern SUBJECT_BEFORE_ORDINAL = Pattern.compile(
            "(人物|模特|人像|主体|真人|脸|背景|动作|姿势)(?:图片|图|照片)?(?:的)?\\s*第\\s*" + ORDINAL + "\\s*张");
    private static final Pattern SUBJECT_ROLE_AFTER_ORDINAL = Pattern.compile(
            "第\\s*" + ORDINAL + "\\s*张(?:图片|图|照片)?\\s*(?:作为|当作|用作|为)\\s*"
                    + "(人物|模特|人像|主体|真人)(?:底图|基准图|模板图|参考图|图)?");

    private ImageEditReferencePlanner() { }

    public static Plan plan(List<String> originalAssetIds, String prompt) {
        List<String> original = originalAssetIds == null ? List.of() : List.copyOf(originalAssetIds);
        int anchorOrdinal = explicitSubjectOrdinal(prompt);
        if (anchorOrdinal < 1 || anchorOrdinal > original.size()) anchorOrdinal = 0;

        List<Integer> order = new ArrayList<>();
        if (anchorOrdinal > 0) order.add(anchorOrdinal);
        for (int ordinal = 1; ordinal <= original.size(); ordinal++) {
            if (ordinal != anchorOrdinal) order.add(ordinal);
        }

        List<String> providerAssets = order.stream()
                .map(ordinal -> original.get(ordinal - 1))
                .toList();
        String primaryAssetId = original.isEmpty()
                ? ""
                : original.get(anchorOrdinal > 0 ? anchorOrdinal - 1 : 0);
        return new Plan(original, providerAssets, primaryAssetId, anchorOrdinal, manifest(original, order));
    }

    private static int explicitSubjectOrdinal(String prompt) {
        Map<Integer, Integer> scores = new LinkedHashMap<>();
        scoreMatches(prompt, SUBJECT_AFTER_ORDINAL, scores, true);
        scoreMatches(prompt, SUBJECT_BEFORE_ORDINAL, scores, true);
        scoreMatches(prompt, SUBJECT_ROLE_AFTER_ORDINAL, scores, true);
        return scores.entrySet().stream()
                .max(Map.Entry.comparingByValue())
                .map(Map.Entry::getKey)
                .orElse(0);
    }

    private static void scoreMatches(String prompt, Pattern pattern, Map<Integer, Integer> scores, boolean strong) {
        Matcher matcher = pattern.matcher(prompt == null ? "" : prompt);
        while (matcher.find()) {
            int ordinal = parseOrdinal(matcher.group(1));
            if (ordinal > 0) scores.merge(ordinal, strong ? 3 : 1, Integer::sum);
        }
    }

    private static String manifest(List<String> original, List<Integer> providerOrder) {
        StringBuilder result = new StringBuilder("供应商参考图映射：");
        for (int index = 0; index < providerOrder.size(); index++) {
            if (index > 0) result.append("；");
            int originalOrdinal = providerOrder.get(index);
            result.append("供应商第").append(index + 1)
                    .append("张=原始第").append(originalOrdinal).append("张")
                    .append("，assetId=").append(original.get(originalOrdinal - 1));
            if (index == 0 && originalOrdinal > 0) result.append("（主体/人物基准，优先保持身份、脸、姿势、比例和背景）");
        }
        return result.append("。 ").toString();
    }

    private static int parseOrdinal(String value) {
        if (value == null || value.isBlank()) return 0;
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            int total = 0;
            int current = 0;
            for (int index = 0; index < value.length(); index++) {
                int digit = switch (value.charAt(index)) {
                    case '一' -> 1; case '二' -> 2; case '两' -> 2; case '三' -> 3; case '四' -> 4;
                    case '五' -> 5; case '六' -> 6; case '七' -> 7; case '八' -> 8; case '九' -> 9;
                    case '十' -> 10; case '百' -> 100; default -> 0;
                };
                if (digit == 10 || digit == 100) {
                    total += current == 0 ? digit : current * digit;
                    current = 0;
                } else {
                    current = digit;
                }
            }
            return total + current;
        }
    }

    public record Plan(
            List<String> originalAssetIds,
            List<String> providerAssetIds,
            String primaryAssetId,
            int primaryOrdinal,
            String manifest
    ) {
        public Plan {
            originalAssetIds = originalAssetIds == null ? List.of() : List.copyOf(originalAssetIds);
            providerAssetIds = providerAssetIds == null ? List.of() : List.copyOf(providerAssetIds);
            primaryAssetId = primaryAssetId == null ? "" : primaryAssetId;
            manifest = manifest == null ? "" : manifest;
        }

        public boolean hasExplicitPrimary() { return primaryOrdinal > 0; }
    }
}
