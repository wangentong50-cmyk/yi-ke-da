package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Resolves natural-language references to images already owned by the current user.
 *
 * <p>Ordinal references are resolved against the current chronological uploaded-image set,
 * while explicit asset ids always win. The resolver deliberately does not assign business
 * roles such as person/top/bottom; those roles remain in the user's natural-language request.</p>
 */
public final class VisualReferenceResolver {
    private static final Pattern ASSET_PATTERN = Pattern.compile(
            "(img_[a-zA-Z0-9]{12})(?:\\s*(?:v|版本)\\s*(\\d+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern ORDINAL_PATTERN = Pattern.compile(
            "第\\s*([0-9]+|[一二两三四五六七八九十百]+)\\s*张");
    private static final int RECENT_LIMIT = 12;
    private static final java.time.Duration TEMPORARY_REFERENCE_WINDOW = java.time.Duration.ofHours(1);

    private final LocalImageAssetStore imageAssets;

    public VisualReferenceResolver(LocalImageAssetStore imageAssets) {
        this.imageAssets = imageAssets;
    }

    public Resolution resolve(String userId, String prompt) {
        String text = safe(prompt);
        if (!isVisualReferenceRequest(text)) return Resolution.none();

        ResolutionBundle bundle = resolveAll(userId, text);
        if (bundle.status() == Status.RESOLVED && bundle.references().size() == 1) {
            return Resolution.resolved(bundle.references().getFirst().image());
        }
        if (bundle.status() == Status.RESOLVED) {
            return Resolution.ambiguous(bundle.references().stream().map(ResolvedReference::image).toList());
        }
        if (bundle.status() == Status.NOT_FOUND) return Resolution.notFound(bundle.requestedAssetId());
        if (bundle.status() == Status.UNAVAILABLE) return Resolution.unavailable(bundle.requestedAssetId());
        if (bundle.status() == Status.AMBIGUOUS) return Resolution.ambiguous(bundle.candidates());

        Matcher ordinalMatcher = ORDINAL_PATTERN.matcher(text);
        if (ordinalMatcher.find()) {
            int ordinal = parseOrdinal(ordinalMatcher.group(1));
            List<StoredImage> recent = safeRecent(userId);
            if (ordinal > 0 && ordinal <= recent.size()) return Resolution.resolved(recent.get(ordinal - 1));
            return recent.isEmpty() ? Resolution.notFound("") : Resolution.ambiguous(recent);
        }

        if (containsAny(text, "这张", "这个图", "这个图片", "这个照片", "这幅图", "这幅照片",
                "该图", "该图片", "刚才", "刚刚", "上一张", "之前那张", "前面那张", "那张", "当前图片")) {
            Optional<StoredImage> current = safeCurrent(userId);
            if (current.isPresent()) return Resolution.resolved(current.get());
        }

        if (isTemporaryReferenceRequest(text)) {
            Optional<StoredImage> current = safeCurrent(userId)
                    .filter(VisualReferenceResolver::isFreshUploadedImage);
            return current.map(Resolution::resolved).orElseGet(() -> Resolution.notFound(""));
        }

        List<StoredImage> recent = safeRecent(userId);
        if (recent.size() == 1) return Resolution.resolved(recent.getFirst());
        List<ScoredImage> matches = recent.stream()
                .map(image -> new ScoredImage(image, score(text, image)))
                .filter(value -> value.score() > 0)
                .sorted(Comparator.comparingInt(ScoredImage::score).reversed()
                        .thenComparing(value -> value.image().createdAt(), Comparator.reverseOrder()))
                .toList();
        if (matches.size() == 1) return Resolution.resolved(matches.getFirst().image());
        if (matches.size() > 1 && matches.get(0).score() > matches.get(1).score()) {
            return Resolution.resolved(matches.getFirst().image());
        }
        return recent.isEmpty() ? Resolution.notFound("") : Resolution.ambiguous(recent);
    }

    /** Resolves every explicit asset/ordinal reference in the user's request. */
    public ResolutionBundle resolveAll(String userId, String prompt) {
        String text = safe(prompt);
        if (!isVisualReferenceRequest(text)) return ResolutionBundle.none();

        List<ReferenceMention> mentions = mentions(text);
        if (mentions.isEmpty()) return ResolutionBundle.none();

        int maximumOrdinal = mentions.stream().mapToInt(ReferenceMention::ordinal).max().orElse(0);
        List<StoredImage> candidates = referenceCandidates(userId, maximumOrdinal);
        if (maximumOrdinal > 0 && candidates.size() > maximumOrdinal) {
            // No stable batch identity is available here. "First image" must not
            // silently become the most recently uploaded image.
            return ResolutionBundle.ambiguous(candidates);
        }
        List<ResolvedReference> resolved = new ArrayList<>();
        String requestedAssetId = "";
        for (ReferenceMention mention : mentions) {
            if (mention.assetId() != null) {
                requestedAssetId = mention.assetId();
                try {
                    Optional<StoredImage> image = mention.version() > 0
                            ? imageAssets.find(userId, mention.assetId(), mention.version())
                            : imageAssets.latest(userId, mention.assetId());
                    if (image.isEmpty()) return ResolutionBundle.notFound(mention.assetId());
                    resolved.add(new ResolvedReference(mention.ordinal(), mention.token(), image.get()));
                } catch (RuntimeException unavailable) {
                    return ResolutionBundle.unavailable(mention.assetId());
                }
                continue;
            }
            int ordinal = mention.ordinal();
            if (ordinal < 1 || ordinal > candidates.size()) {
                return candidates.isEmpty()
                        ? ResolutionBundle.notFound("")
                        : ResolutionBundle.ambiguous(candidates);
            }
            resolved.add(new ResolvedReference(ordinal, mention.token(), candidates.get(ordinal - 1)));
        }

        List<ResolvedReference> unique = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ResolvedReference value : resolved) {
            String key = value.image().assetId() + "@" + value.image().version();
            if (seen.add(key)) unique.add(value);
        }
        return new ResolutionBundle(Status.RESOLVED, unique, candidates, requestedAssetId);
    }

    /** True when the text asks for a visual operation that can refer to a prior image. */
    public static boolean isVisualReferenceRequest(String prompt) {
        String text = safe(prompt);
        boolean explicitAsset = ASSET_PATTERN.matcher(text).find();
        boolean explicitOrdinal = ORDINAL_PATTERN.matcher(text).find();
        boolean reference = containsAny(text, "这张图片", "这张图", "这张照片", "这个图", "这个图片",
                "这个照片", "这幅图", "这幅照片", "该图", "该图片", "图里的", "图中的",
                "这张", "刚才", "刚刚", "上一张", "之前那张", "前面那张", "那张", "当前图片")
                || isTemporaryReferenceRequest(text) || explicitOrdinal;
        boolean visualAction = containsAny(text, "识别", "描述", "分析", "看看", "图里", "图中", "图片里的",
                "照片里的", "衣服", "衣物", "入库", "提取", "抠图", "换衣", "换装", "替换", "修改",
                "生成效果图", "生成预览", "颜色", "版型", "风格", "场景", "搭配", "穿搭");
        return explicitAsset || explicitOrdinal || (reference && visualAction);
    }

    private static boolean isTemporaryReferenceRequest(String text) {
        return containsAny(text, "本次临时参考", "这次临时参考", "临时参考");
    }

    private static boolean isFreshUploadedImage(StoredImage image) {
        if (image == null || !"uploaded".equalsIgnoreCase(safe(image.source()))
                || image.createdAt() == null) return false;
        java.time.Instant now = java.time.Instant.now();
        return !image.createdAt().isAfter(now)
                && java.time.Duration.between(image.createdAt(), now).compareTo(TEMPORARY_REFERENCE_WINDOW) <= 0;
    }

    public static String modelReference(StoredImage image) {
        if (image == null) return "";
        String tags = safe(image.tags());
        String prompt = safe(image.prompt());
        StringBuilder result = new StringBuilder("assetId=")
                .append(image.assetId()).append("，版本 v").append(image.version());
        if (!tags.isBlank()) result.append("，视觉摘要=").append(limit(tags, 800));
        if (!prompt.isBlank() && !prompt.equals("请描述这张图片")) {
            result.append("，上传意图=").append(limit(prompt, 240));
        }
        return result.toString();
    }

    private List<StoredImage> safeRecent(String userId) {
        try { return new ArrayList<>(imageAssets.recent(userId, RECENT_LIMIT)); }
        catch (RuntimeException ignored) { return List.of(); }
    }

    private List<StoredImage> referenceCandidates(String userId, int maximumOrdinal) {
        List<StoredImage> recent = safeRecent(userId);
        if (recent.isEmpty()) return List.of();
        List<StoredImage> uploads = recent.stream()
                .filter(image -> "uploaded".equalsIgnoreCase(safe(image.source())))
                .sorted(Comparator.comparing(StoredImage::createdAt).thenComparing(StoredImage::assetId))
                .toList();
        List<StoredImage> source = uploads.size() >= maximumOrdinal && maximumOrdinal > 0
                ? uploads
                : recent.stream().sorted(Comparator.comparing(StoredImage::createdAt)
                .thenComparing(StoredImage::assetId)).toList();
        return source;
    }

    private static List<ReferenceMention> mentions(String text) {
        List<ReferenceMention> result = new ArrayList<>();
        Matcher ordinal = ORDINAL_PATTERN.matcher(text);
        while (ordinal.find()) {
            result.add(new ReferenceMention(ordinal.start(), parseOrdinal(ordinal.group(1)),
                    ordinal.group(), null, 0));
        }
        Matcher asset = ASSET_PATTERN.matcher(text);
        while (asset.find()) {
            result.add(new ReferenceMention(asset.start(), result.size() + 1, asset.group(),
                    asset.group(1), asset.group(2) == null ? 0 : parseInt(asset.group(2))));
        }
        result.sort(Comparator.comparingInt(ReferenceMention::offset));
        return result;
    }

    private Optional<StoredImage> safeCurrent(String userId) {
        try { return imageAssets.current(userId); }
        catch (RuntimeException ignored) { return Optional.empty(); }
    }

    private static int score(String prompt, StoredImage image) {
        String haystack = (safe(image.tags()) + " " + safe(image.prompt()) + " " + safe(image.source()))
                .toLowerCase(Locale.ROOT);
        int score = 0;
        for (String token : List.of("白", "黑", "灰", "米白", "上衣", "衬衫", "t恤", "外套", "裤", "裙",
                "鞋", "人物", "效果图", "门厅", "衣服", "衣物")) {
            if (prompt.contains(token) && haystack.contains(token)) score++;
        }
        return score;
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip().toLowerCase(Locale.ROOT);
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    private static int parseInt(String value) {
        try { return Integer.parseInt(value); } catch (NumberFormatException ignored) { return 0; }
    }

    private static int parseOrdinal(String value) {
        int numeric = parseInt(value);
        if (numeric > 0) return numeric;
        String normalized = safe(value);
        if (normalized.equals("两")) return 2;
        int total = 0;
        int current = 0;
        for (int index = 0; index < normalized.length(); index++) {
            int digit = switch (normalized.charAt(index)) {
                case '一' -> 1; case '二' -> 2; case '三' -> 3; case '四' -> 4; case '五' -> 5;
                case '六' -> 6; case '七' -> 7; case '八' -> 8; case '九' -> 9; case '十' -> 10;
                case '百' -> 100; default -> 0;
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

    private record ScoredImage(StoredImage image, int score) { }
    private record ReferenceMention(int offset, int ordinal, String token, String assetId, int version) { }

    public record ResolvedReference(int ordinal, String token, StoredImage image) { }

    public record ResolutionBundle(Status status, List<ResolvedReference> references,
                                   List<StoredImage> candidates, String requestedAssetId) {
        public ResolutionBundle {
            references = references == null ? List.of() : List.copyOf(references);
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            requestedAssetId = requestedAssetId == null ? "" : requestedAssetId;
        }

        public static ResolutionBundle none() { return new ResolutionBundle(Status.NONE, List.of(), List.of(), ""); }
        public static ResolutionBundle notFound(String assetId) {
            return new ResolutionBundle(Status.NOT_FOUND, List.of(), List.of(), assetId);
        }
        public static ResolutionBundle unavailable(String assetId) {
            return new ResolutionBundle(Status.UNAVAILABLE, List.of(), List.of(), assetId);
        }
        public static ResolutionBundle ambiguous(List<StoredImage> candidates) {
            return new ResolutionBundle(Status.AMBIGUOUS, List.of(), candidates, "");
        }

        public boolean resolved() { return status == Status.RESOLVED && !references.isEmpty(); }
        public boolean multi() { return resolved() && references.size() > 1; }

        public String userMessage() {
            if (status == Status.AMBIGUOUS) return "我找到多张可能相关的图片。请告诉我是第几张，或直接重新发送要处理的图片。";
            if (status == Status.NOT_FOUND && !requestedAssetId.isBlank()) return "我找不到你指定的那张图片，请重新发送图片后再试。";
            if (status == Status.UNAVAILABLE) return "我暂时无法读取这张图片的存储记录，请稍后再试；如果仍失败，请重新发送图片。";
            return "我没有找到可以对应的图片，请重新发送图片后再告诉我怎么处理。";
        }
    }

    public record Resolution(Status status, StoredImage image,
                             List<StoredImage> candidates, String requestedAssetId) {
        public Resolution {
            candidates = candidates == null ? List.of() : List.copyOf(candidates);
            requestedAssetId = requestedAssetId == null ? "" : requestedAssetId;
        }

        public static Resolution none() { return new Resolution(Status.NONE, null, List.of(), ""); }
        public static Resolution resolved(StoredImage image) {
            return new Resolution(Status.RESOLVED, image, List.of(image), "");
        }
        public static Resolution ambiguous(List<StoredImage> candidates) {
            return new Resolution(Status.AMBIGUOUS, null, candidates, "");
        }
        public static Resolution notFound(String requestedAssetId) {
            return new Resolution(Status.NOT_FOUND, null, List.of(), requestedAssetId);
        }
        public static Resolution unavailable(String requestedAssetId) {
            return new Resolution(Status.UNAVAILABLE, null, List.of(), requestedAssetId);
        }

        public boolean resolved() { return status == Status.RESOLVED && image != null; }
        public boolean ambiguous() { return status == Status.AMBIGUOUS; }

        public String userMessage() {
            if (status == Status.AMBIGUOUS) return "我找到多张可能相关的图片。请告诉我是第几张，或直接重新发送要处理的图片。";
            if (status == Status.NOT_FOUND && !requestedAssetId.isBlank()) return "我找不到你指定的那张图片，请重新发送图片后再试。";
            if (status == Status.UNAVAILABLE) return "我暂时无法读取这张图片的存储记录，请稍后再试；如果仍失败，请重新发送图片。";
            return "我没有找到可以对应的图片，请重新发送图片后再告诉我怎么处理。";
        }
    }

    public enum Status { NONE, RESOLVED, AMBIGUOUS, NOT_FOUND, UNAVAILABLE }
}
