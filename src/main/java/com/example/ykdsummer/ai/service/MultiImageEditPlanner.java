package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * Produces a semantic plan before the general Agent is allowed to submit a multi-image edit.
 * Image order is only a locating signal; visual roles come from the current pixels.
 */
@Service
public final class MultiImageEditPlanner {
    private static final int MAX_IMAGES = 12;
    private static final double READY_CONFIDENCE = 0.55;
    private static final String VISUAL_FACT_SCHEMA = "visual-facts-v1";
    private static final Duration IMAGE_COLLECTION_WINDOW = Duration.ofMinutes(5);
    private static final Duration TEMPORARY_IMAGE_WINDOW = Duration.ofHours(1);

    private final ImageInspectionService inspectionService;
    private final ObjectMapper objectMapper;
    private volatile FashionPersonTemplateService personTemplates;
    private volatile LocalImageAssetStore imageStore;
    private final Cache<String, List<StoredImage>> recentBatches = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofHours(1))
            .build();
    private final Cache<String, StoredImage> latestEditResults = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(TEMPORARY_IMAGE_WINDOW)
            .build();
    private final Cache<String, Plan> decisions = Caffeine.newBuilder()
            .maximumSize(30_000)
            .expireAfterWrite(Duration.ofMinutes(10))
            .build();

    public MultiImageEditPlanner(ImageInspectionService inspectionService, ObjectMapper objectMapper) {
        this.inspectionService = inspectionService;
        this.objectMapper = objectMapper == null ? new ObjectMapper() : objectMapper;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPersonTemplates(FashionPersonTemplateService personTemplates) {
        this.personTemplates = personTemplates;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setImageStore(LocalImageAssetStore imageStore) {
        this.imageStore = imageStore;
    }

    public void rememberBatch(String userId, List<StoredImage> images) {
        List<StoredImage> current = distinct(images);
        if (!current.isEmpty()) {
            String userKey = key(userId);
            List<StoredImage> previous = Optional.ofNullable(recentBatches.getIfPresent(userKey))
                    .orElse(List.of());
            StoredImage latestEdit = latestEditResults.getIfPresent(userKey);
            StoredImage activeTemplate = latestEdit == null ? activeTemplate(userId).orElse(null) : null;
            if (activeTemplate != null && current.stream().noneMatch(image -> sameVersion(image, activeTemplate))) {
                current = distinct(concat(List.of(activeTemplate), current));
            }
            List<StoredImage> collected;
            if (latestEdit != null && isAfter(latestEdit.createdAt(), newestCreatedAt(previous))) {
                List<StoredImage> freshUploads = current.stream()
                        .filter(image -> !image.assetId().equals(latestEdit.assetId()))
                        .toList();
                collected = distinct(concat(List.of(latestEdit), freshUploads));
            } else if (latestEdit != null && previous.stream()
                    .noneMatch(image -> sameVersion(image, latestEdit))) {
                collected = distinct(concat(List.of(latestEdit), current));
            } else {
                collected = isSameCollection(previous, current)
                        ? distinct(concat(previous, current))
                        : current;
            }
            recentBatches.put(userKey, trim(collected));
        }
    }

    /** The output of the latest successful edit becomes the exact base for the next edit. */
    public void rememberCompletedEdit(String userId, StoredImage image) {
        if (userId == null || userId.isBlank() || image == null) return;
        String userKey = key(userId);
        latestEditResults.put(userKey, image);
        recentBatches.put(userKey, List.of(image));
    }

    public List<StoredImage> recentBatch(String userId) {
        return Optional.ofNullable(recentBatches.getIfPresent(key(userId))).orElse(List.of());
    }

    /**
     * Rehydrates the latest temporary upload batch after a process restart.
     * Only recent uploaded assets are considered; generated outfit previews are
     * deliberately excluded so they cannot be confused with garment references.
     */
    public List<StoredImage> restoreRecentBatch(String userId, List<StoredImage> recentImages, Instant now) {
        return restoreRecentBatch(userId, recentImages, now, null);
    }

    public List<StoredImage> restoreRecentBatch(String userId, List<StoredImage> recentImages, Instant now,
                                                StoredImage latestEditResult) {
        StoredImage activeTemplate = latestEditResult == null ? activeTemplate(userId).orElse(null) : null;
        if (userId == null || userId.isBlank() || now == null) {
            if (latestEditResult != null && withinTemporaryWindow(latestEditResult, now)) {
                rememberCompletedEdit(userId, latestEditResult);
                return List.of(latestEditResult);
            }
            return activeTemplate == null ? List.of() : rememberAndReturn(userId, List.of(activeTemplate));
        }
        if (recentImages == null || recentImages.isEmpty()) {
            if (latestEditResult != null && withinTemporaryWindow(latestEditResult, now)) {
                rememberCompletedEdit(userId, latestEditResult);
                return List.of(latestEditResult);
            }
            return activeTemplate == null ? List.of() : rememberAndReturn(userId, List.of(activeTemplate));
        }
        List<StoredImage> uploads = recentImages.stream()
                .filter(image -> image != null && "uploaded".equalsIgnoreCase(image.source()))
                .filter(image -> image.createdAt() != null
                        && !image.createdAt().isAfter(now)
                        && Duration.between(image.createdAt(), now).compareTo(TEMPORARY_IMAGE_WINDOW) <= 0)
                .sorted(java.util.Comparator.comparing(StoredImage::createdAt)
                        .thenComparing(StoredImage::assetId))
                .toList();
        if (uploads.isEmpty()) {
            if (latestEditResult != null && withinTemporaryWindow(latestEditResult, now)) {
                rememberCompletedEdit(userId, latestEditResult);
                return List.of(latestEditResult);
            }
            return activeTemplate == null ? List.of() : rememberAndReturn(userId, List.of(activeTemplate));
        }

        List<StoredImage> latestCollection = new ArrayList<>();
        for (int index = uploads.size() - 1; index >= 0; index--) {
            StoredImage candidate = uploads.get(index);
            if (!latestCollection.isEmpty()) {
                Instant newer = latestCollection.getFirst().createdAt();
                if (Duration.between(candidate.createdAt(), newer).compareTo(IMAGE_COLLECTION_WINDOW) > 0) break;
            }
            latestCollection.addFirst(candidate);
            if (latestCollection.size() == MAX_IMAGES) break;
        }
        if (latestEditResult != null && latestEditResult.createdAt() != null) {
            latestCollection.removeIf(image -> image.assetId().equals(latestEditResult.assetId()));
            latestCollection.removeIf(image -> image.createdAt().isBefore(latestEditResult.createdAt()));
            latestCollection.addFirst(latestEditResult);
            latestEditResults.put(key(userId), latestEditResult);
        } else if (activeTemplate != null
                && latestCollection.stream().noneMatch(image -> sameVersion(image, activeTemplate))) {
            latestCollection.addFirst(activeTemplate);
        }
        List<StoredImage> restored = List.copyOf(latestCollection);
        recentBatches.put(key(userId), restored);
        return restored;
    }

    /**
     * Restores evidence for a text-only follow-up. A request about the original
     * garment/person must be able to recover their uploaded assets even after a
     * successful edit has replaced the in-memory batch with its generated result.
     * Only an explicit reference to that result should make it the new base.
     */
    public List<StoredImage> restoreFollowUpBatch(
            String userId,
            List<StoredImage> recentImages,
            Instant now,
            StoredImage latestEditResult,
            boolean referencesLatestEditResult
    ) {
        if (referencesLatestEditResult) {
            return restoreRecentBatch(userId, recentImages, now, latestEditResult);
        }
        if (userId == null || userId.isBlank() || now == null) return List.of();

        List<StoredImage> uploads = recentImages == null ? List.of() : recentImages.stream()
                .filter(image -> image != null && "uploaded".equalsIgnoreCase(image.source()))
                .filter(image -> withinTemporaryWindow(image, now))
                .sorted(java.util.Comparator.comparing(StoredImage::createdAt)
                        .thenComparing(StoredImage::assetId))
                .toList();
        List<StoredImage> references = new ArrayList<>(uploads);
        activeTemplate(userId).ifPresent(template -> {
            if (references.stream().noneMatch(image -> sameVersion(template, image))) {
                references.add(0, template);
            }
        });
        List<StoredImage> restored = trim(distinct(references));
        if (!restored.isEmpty()) {
            recentBatches.put(key(userId), restored);
        } else {
            recentBatches.invalidate(key(userId));
        }
        return restored;
    }

    private Optional<StoredImage> activeTemplate(String userId) {
        if (userId == null || userId.isBlank() || personTemplates == null || imageStore == null) {
            return Optional.empty();
        }
        try {
            return personTemplates.active(userId)
                    .flatMap(template -> imageStore.find(
                            userId, template.sourceAssetId(), template.sourceAssetVersion()));
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    /**
     * Returns the durable, explicitly selected person template for text-only
     * follow-ups. It is intentionally separate from {@link #recentBatch(String)}:
     * the latter may contain only the latest generated edit result.
     */
    public Optional<StoredImage> activePersonTemplateImage(String userId) {
        return activeTemplate(userId);
    }

    private static boolean withinTemporaryWindow(StoredImage image, Instant now) {
        return image != null && image.createdAt() != null && now != null
                && !image.createdAt().isAfter(now)
                && Duration.between(image.createdAt(), now).compareTo(TEMPORARY_IMAGE_WINDOW) <= 0;
    }

    private List<StoredImage> rememberAndReturn(String userId, List<StoredImage> images) {
        List<StoredImage> result = List.copyOf(images);
        recentBatches.put(key(userId), result);
        return result;
    }

    public void forgetExpiredImage(String userId, String assetId, int version) {
        String userKey = key(userId);
        recentBatches.asMap().computeIfPresent(userKey, (ignored, batch) -> {
            List<StoredImage> remaining = batch.stream()
                    .filter(image -> !image.assetId().equals(assetId) || image.version() != version)
                    .toList();
            return remaining.isEmpty() ? null : remaining;
        });
        decisions.asMap().entrySet().removeIf(entry -> entry.getKey().startsWith(userKey + "|")
                && entry.getValue().orderedAssetIds().contains(assetId));
    }

    public Plan plan(String userId, String request, List<StoredImage> images) {
        List<StoredImage> ordered = trim(distinct(images));
        if (!ordered.isEmpty()) {
            recentBatches.put(key(userId), ordered);
        }
        if (!isEditRequest(request)) {
            return Plan.notApplicable(ordered);
        }
        if (ordered.size() < 2) {
            return remember(userId, request, Plan.clarify(
                    "我目前只找到一张相关图片，请再发送目标人物图或要换上的衣物图，可以吗？"));
        }
        if (inspectionService == null) {
            return remember(userId, request, Plan.clarify(
                    "我暂时无法可靠识别这些图片，请重新发送目标人物图和衣物图，可以吗？"));
        }

        List<StoredImage> metadataImages = ordered.stream()
                .map(image -> {
                    StoredImage refreshed = inspectionService.refreshMetadata(userId, image);
                    return refreshed == null ? image : refreshed;
                })
                .toList();
        List<ImageFact> cachedFacts = cachedFacts(metadataImages);
        boolean cacheComplete = cachedFacts.size() == ordered.size();
        String raw = cacheComplete
                ? inspectionService.planFromVisualFacts(factsPlanningPrompt(request, metadataImages, cachedFacts))
                : inspectionService.inspectWithReferences(metadataImages, planningPrompt(request, metadataImages));
        if (ImageInspectionService.isTemporaryUnavailableReply(raw)) {
            return remember(userId, request, Plan.clarify(
                    "我暂时无法可靠识别这些图片，请重新发送目标人物图和衣物图，可以吗？"));
        }
        Plan plan = parse(request, metadataImages, raw);
        if (!cacheComplete && !plan.facts().isEmpty()) {
            persistFacts(userId, metadataImages, plan.facts());
        }
        return remember(userId, request, plan);
    }

    public Plan planRecent(String userId, String request) {
        List<StoredImage> images = recentBatch(userId);
        /*
         * A fresh garment photo often arrives by itself after another image task.
         * The most recent task result may have replaced the in-memory batch, but it
         * must not replace the user's explicitly pinned default person template.
         * Pair a single newly uploaded candidate with that durable template; vision
         * planning still decides whether the upload is a garment, another person,
         * or ambiguous.
         */
        if (images.stream().anyMatch(image -> "uploaded".equalsIgnoreCase(image.source()))) {
            StoredImage template = activeTemplate(userId).orElse(null);
            if (template != null && images.stream().noneMatch(image -> sameVersion(template, image))) {
                images = distinct(concat(List.of(template), images));
            }
        }
        if (images.isEmpty()) {
            return remember(userId, request, Plan.clarify(
                    "我这里没有足够的最近图片，请重新发送人物图和要换上的衣物图，可以吗？"));
        }
        return plan(userId, request, images);
    }

    public Optional<Plan> decision(String userId, String request) {
        String normalized = normalize(request);
        return normalized.isBlank()
                ? Optional.empty()
                : Optional.ofNullable(decisions.getIfPresent(key(userId) + "|" + normalized));
    }

    public void clear(String userId) {
        String userKey = key(userId);
        recentBatches.invalidate(userKey);
        latestEditResults.invalidate(userKey);
        decisions.asMap().keySet().removeIf(value -> value.startsWith(userKey + "|"));
    }

    public static boolean isEditRequest(String request) {
        String value = safe(request).toLowerCase(Locale.ROOT);
        return !value.isBlank() && containsAny(value, "换装", "换衣", "换到", "换上",
                "替换", "套到", "穿到", "穿上", "合成", "改成", "保持不变",
                "保留人物", "保留脸", "上衣换", "裤子换", "外套换", "鞋子换");
    }

    private Plan parse(String request, List<StoredImage> images, String raw) {
        try {
            JsonNode root = objectMapper.readTree(extractJson(raw));
            Status status = enumValue(Status.class, text(root, "status"));
            if (status == null) return invalidPlan();
            List<ImageFact> facts = facts(root.path("images"), images);
            if (status == Status.NEEDS_CLARIFICATION) {
                return Plan.clarify(singleQuestion(text(root, "clarificationQuestion")));
            }
            if (status == Status.NOT_APPLICABLE) {
                return isEditRequest(request) ? invalidPlan() : Plan.notApplicable(images, facts);
            }

            int targetIndex = integer(root.path("targetPersonIndex"));
            ImageFact target = fact(facts, targetIndex);
            if (target == null || !target.roles().contains(Role.PERSON)
                    || target.personCount() != 1 || target.confidence() < READY_CONFIDENCE) {
                return Plan.clarify("哪一张是要保留脸、姿势和背景的目标人物图？");
            }
            List<Integer> sources = integerList(root.path("sourceImageIndices"));
            if (sources.isEmpty()) sources = integerList(root.path("sourceGarmentIndices"));
            LinkedHashSet<Integer> uniqueSources = new LinkedHashSet<>();
            for (int index : sources) {
                if (index >= 1 && index <= images.size() && index != targetIndex) {
                    uniqueSources.add(index);
                }
            }
            if (uniqueSources.isEmpty()) {
                return Plan.clarify("你想换上的是哪张图片里的哪件衣服？");
            }
            for (int index : uniqueSources) {
                ImageFact source = fact(facts, index);
                if (source == null || !source.hasGarmentRole()
                        || source.confidence() < READY_CONFIDENCE) {
                    return Plan.clarify("你想换上的是哪张图片里的哪件衣服？");
                }
            }
            List<Integer> sourceIndices = uniqueSources.stream().sorted().toList();
            List<String> assetIds = new ArrayList<>();
            assetIds.add(images.get(targetIndex - 1).assetId());
            sourceIndices.stream().map(index -> images.get(index - 1).assetId()).forEach(assetIds::add);
            Set<String> preserve = stringSet(root.path("preserve"));
            if (preserve.isEmpty()) {
                preserve = Set.of("FACE", "HAIR", "BODY", "POSE", "BACKGROUND");
            }
            String instruction = text(root, "editInstruction");
            return new Plan(Status.READY, images, facts, targetIndex, sourceIndices,
                    assetIds, images.get(targetIndex - 1).assetId(), preserve,
                    instruction.isBlank() ? safe(request) : instruction, "");
        } catch (Exception invalidJson) {
            return invalidPlan();
        }
    }

    private Plan remember(String userId, String request, Plan plan) {
        if (plan.status() != Status.NOT_APPLICABLE && !normalize(request).isBlank()) {
            decisions.put(key(userId) + "|" + normalize(request), plan);
        }
        return plan;
    }

    private static String planningPrompt(String request, List<StoredImage> images) {
        StringBuilder manifest = new StringBuilder();
        for (int index = 0; index < images.size(); index++) {
            if (index > 0) manifest.append('\n');
            manifest.append("- index=").append(index + 1)
                    .append(", assetId=").append(images.get(index).assetId());
        }
        return "你是多图服饰编辑的视觉规划Agent，只规划，不生成图片。\n"
                + "附图按下面的index顺序传入，index只用于定位，绝不代表固定角色：\n"
                + manifest + "\n用户原始要求：" + safe(request) + "\n"
                + "逐图识别PERSON、TOP、BOTTOM、OUTERWEAR、SHOES、ACCESSORY、BACKGROUND、OTHER。\n"
                + "明确第N张时把序号作为高置信定位证据，但仍需用画面校验；序号与画面冲突必须澄清。\n"
                + "未说序号时按人物、服饰类别、颜色和自然语言自主选择。\n"
                + "唯一人物、唯一匹配衣物且证据充分返回READY；多人、多件同类候选、缺人物、缺目标衣物或低置信返回NEEDS_CLARIFICATION。\n"
                + "澄清时只问一个最小问题。只返回JSON，不要Markdown或解释。\n"
                + "{\"status\":\"READY|NEEDS_CLARIFICATION|NOT_APPLICABLE\","
                + "\"images\":[{\"index\":1,\"roles\":[\"PERSON\"],\"personCount\":1,"
                + "\"summary\":\"摘要\",\"confidence\":0.95}],"
                + "\"targetPersonIndex\":1,\"sourceImageIndices\":[2],"
                + "\"preserve\":[\"FACE\",\"HAIR\",\"BODY\",\"POSE\",\"BACKGROUND\"],"
                + "\"editInstruction\":\"完整编辑计划\",\"clarificationQuestion\":\"\"}";
    }

    private List<ImageFact> cachedFacts(List<StoredImage> images) {
        List<ImageFact> facts = new ArrayList<>();
        String model = safe(inspectionService.visionModelName());
        for (int index = 0; index < images.size(); index++) {
            StoredImage image = images.get(index);
            String hash = safe(inspectionService.contentHash(image));
            CachedFact cached = decodeCachedFact(image.tags());
            if (hash.isBlank() || cached == null || !cached.contentHash().equals(hash)
                    || !cached.model().equals(model) || !cached.schema().equals(VISUAL_FACT_SCHEMA)) {
                return List.of();
            }
            facts.add(new ImageFact(index + 1, image.assetId(), cached.roles(), cached.personCount(),
                    cached.summary(), cached.confidence()));
        }
        return List.copyOf(facts);
    }

    private void persistFacts(String userId, List<StoredImage> images, List<ImageFact> facts) {
        String model = safe(inspectionService.visionModelName());
        for (ImageFact fact : facts) {
            if (fact.index() < 1 || fact.index() > images.size()) continue;
            StoredImage image = images.get(fact.index() - 1);
            if (!image.assetId().equals(fact.assetId())) continue;
            String hash = safe(inspectionService.contentHash(image));
            if (hash.isBlank()) continue;
            try {
                String json = objectMapper.writeValueAsString(new CachedFact(
                        VISUAL_FACT_SCHEMA, hash, model, fact.roles(), fact.personCount(),
                        fact.summary(), fact.confidence()));
                String encoded = safe(fact.summary()) + "\n[["
                        + VISUAL_FACT_SCHEMA + ":" + hash + ":"
                        + Base64.getUrlEncoder().withoutPadding().encodeToString(
                                model.getBytes(StandardCharsets.UTF_8)) + ":"
                        + Base64.getUrlEncoder().withoutPadding().encodeToString(
                                json.getBytes(StandardCharsets.UTF_8)) + "]]";
                inspectionService.rememberVisualFacts(userId, image, encoded);
            } catch (Exception ignored) {
                // Cache persistence is an optimization; the current edit plan remains valid.
            }
        }
    }

    private CachedFact decodeCachedFact(String tags) {
        if (tags == null) return null;
        try {
            int marker = tags.lastIndexOf("[[" + VISUAL_FACT_SCHEMA + ":");
            if (marker < 0 || !tags.endsWith("]]")) return null;
            String encoded = tags.substring(marker + 2, tags.length() - 2);
            String[] parts = encoded.split(":", 4);
            if (parts.length != 4 || !parts[1].matches("[0-9a-f]{64}")) return null;
            String json = new String(Base64.getUrlDecoder().decode(parts[3]), StandardCharsets.UTF_8);
            CachedFact fact = objectMapper.readValue(json, CachedFact.class);
            return fact != null && fact.schema().equals(parts[0]) && fact.contentHash().equals(parts[1])
                    ? fact : null;
        } catch (Exception invalid) {
            return null;
        }
    }

    private static String factsPlanningPrompt(String request, List<StoredImage> images, List<ImageFact> facts) {
        StringBuilder manifest = new StringBuilder();
        for (int index = 0; index < images.size(); index++) {
            ImageFact fact = facts.get(index);
            manifest.append("- index=").append(index + 1)
                    .append(", assetId=").append(images.get(index).assetId())
                    .append(", roles=").append(fact.roles())
                    .append(", personCount=").append(fact.personCount())
                    .append(", summary=").append(fact.summary())
                    .append(", confidence=").append(fact.confidence()).append('\n');
        }
        return "你是多图服饰编辑规划Agent。本轮图片的逐图视觉事实来自相同内容哈希、相同视觉模型和相同事实Schema的已验证缓存；"
                + "不要假设图片像素已附加，也不要虚构事实。你只根据这些事实和当前请求重新规划人物/衣物关系。\n"
                + "图片事实：\n" + manifest + "用户当前要求：" + safe(request) + "\n"
                + "若事实足以唯一确定目标人物与衣物，返回READY；否则NEEDS_CLARIFICATION，只问一个问题。\n"
                + "序号是定位证据，不代表固定角色；未指定序号时按类别、颜色和描述匹配。"
                + "只返回JSON，字段格式与多图视觉规划Schema一致。";
    }

    private record CachedFact(String schema, String contentHash, String model, Set<Role> roles,
                              int personCount, String summary, double confidence) { }

    private static List<ImageFact> facts(JsonNode node, List<StoredImage> images) {
        List<ImageFact> result = new ArrayList<>();
        if (node == null || !node.isArray()) return result;
        Set<Integer> seen = new LinkedHashSet<>();
        for (JsonNode item : node) {
            int index = integer(item.path("index"));
            if (index < 1 || index > images.size() || !seen.add(index)) continue;
            Set<Role> roles = new LinkedHashSet<>();
            if (item.path("roles").isArray()) {
                for (JsonNode role : item.path("roles")) {
                    Role parsed = enumValue(Role.class, role.asText(""));
                    if (parsed != null) roles.add(parsed);
                }
            }
            result.add(new ImageFact(index, images.get(index - 1).assetId(), roles,
                    integer(item.path("personCount")), text(item, "summary"),
                    clamp(item.path("confidence").asDouble(0d))));
        }
        return List.copyOf(result);
    }

    private static ImageFact fact(List<ImageFact> facts, int index) {
        return facts.stream().filter(value -> value.index() == index).findFirst().orElse(null);
    }

    private static List<Integer> integerList(JsonNode node) {
        List<Integer> result = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode value : node) {
                int parsed = integer(value);
                if (parsed > 0) result.add(parsed);
            }
        }
        return result;
    }

    private static Set<String> stringSet(JsonNode node) {
        Set<String> result = new LinkedHashSet<>();
        if (node != null && node.isArray()) {
            for (JsonNode value : node) {
                String item = value.asText("").strip().toUpperCase(Locale.ROOT);
                if (!item.isBlank()) result.add(item);
            }
        }
        return Set.copyOf(result);
    }

    private static List<StoredImage> distinct(List<StoredImage> images) {
        List<StoredImage> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (images != null) {
            for (StoredImage image : images) {
                if (image != null && seen.add(image.assetId() + "@" + image.version())) {
                    result.add(image);
                }
            }
        }
        return List.copyOf(result);
    }

    private static boolean isSameCollection(List<StoredImage> previous, List<StoredImage> current) {
        if (previous.isEmpty() || current.isEmpty()) return false;
        Instant previousLatest = previous.stream()
                .map(StoredImage::createdAt)
                .filter(java.util.Objects::nonNull)
                .max(Instant::compareTo)
                .orElse(null);
        Instant currentEarliest = current.stream()
                .map(StoredImage::createdAt)
                .filter(java.util.Objects::nonNull)
                .min(Instant::compareTo)
                .orElse(null);
        if (previousLatest == null || currentEarliest == null || currentEarliest.isBefore(previousLatest)) {
            return false;
        }
        return Duration.between(previousLatest, currentEarliest).compareTo(IMAGE_COLLECTION_WINDOW) <= 0;
    }

    private static List<StoredImage> concat(List<StoredImage> first, List<StoredImage> second) {
        List<StoredImage> combined = new ArrayList<>(first.size() + second.size());
        combined.addAll(first);
        combined.addAll(second);
        return combined;
    }

    private static boolean sameVersion(StoredImage first, StoredImage second) {
        return first != null && second != null && first.assetId().equals(second.assetId())
                && first.version() == second.version();
    }

    private static Instant newestCreatedAt(List<StoredImage> images) {
        return images == null ? null : images.stream().map(StoredImage::createdAt)
                .filter(java.util.Objects::nonNull).max(Instant::compareTo).orElse(null);
    }

    private static boolean isAfter(Instant first, Instant second) {
        return first != null && (second == null || first.isAfter(second));
    }

    private static List<StoredImage> trim(List<StoredImage> images) {
        return images.size() <= MAX_IMAGES
                ? List.copyOf(images)
                : List.copyOf(images.subList(images.size() - MAX_IMAGES, images.size()));
    }

    private static String extractJson(String raw) {
        String value = safe(raw);
        int start = value.indexOf('{');
        int end = value.lastIndexOf('}');
        return start >= 0 && end > start ? value.substring(start, end + 1) : "";
    }

    private static String text(JsonNode root, String field) {
        JsonNode value = root == null ? null : root.get(field);
        return value == null || !value.isTextual() ? "" : value.asText().strip();
    }

    private static int integer(JsonNode node) {
        if (node == null) return 0;
        try { return node.isNumber() ? node.asInt() : Integer.parseInt(node.asText("")); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String value) {
        try { return value == null || value.isBlank() ? null : Enum.valueOf(type, value.toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static String singleQuestion(String value) {
        String question = safe(value);
        if (question.isBlank()) return "哪一张是要保留脸、姿势和背景的目标人物图？";
        int end = question.indexOf('？');
        if (end >= 0) question = question.substring(0, end + 1);
        return question.endsWith("？") ? question : question + "？";
    }

    private static Plan invalidPlan() {
        return Plan.clarify("哪一张是要保留脸、姿势和背景的目标人物图？");
    }

    private static String key(String userId) {
        return OpaqueUserKey.from(userId == null ? "anonymous" : userId);
    }

    private static String normalize(String value) {
        return safe(value).replaceAll("\\s+", " ");
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    private static boolean containsAny(String value, String... tokens) {
        for (String token : tokens) if (value.contains(token)) return true;
        return false;
    }

    private static double clamp(double value) {
        return Double.isFinite(value) ? Math.max(0d, Math.min(1d, value)) : 0d;
    }

    private record ImageFact(int index, String assetId, Set<Role> roles, int personCount,
                             String summary, double confidence) {
        private boolean hasGarmentRole() {
            return roles.contains(Role.TOP) || roles.contains(Role.BOTTOM)
                    || roles.contains(Role.OUTERWEAR) || roles.contains(Role.SHOES)
                    || roles.contains(Role.ACCESSORY);
        }
    }

    public enum Status { READY, NEEDS_CLARIFICATION, NOT_APPLICABLE }

    public enum Role { PERSON, TOP, BOTTOM, OUTERWEAR, SHOES, ACCESSORY, BACKGROUND, OTHER }

    public record Plan(Status status, List<StoredImage> images, List<ImageFact> facts,
                       int targetPersonIndex, List<Integer> sourceImageIndices,
                       List<String> orderedAssetIds, String targetAssetId, Set<String> preserve,
                       String editInstruction, String clarificationQuestion) {
        public Plan {
            images = images == null ? List.of() : List.copyOf(images);
            facts = facts == null ? List.of() : List.copyOf(facts);
            sourceImageIndices = sourceImageIndices == null ? List.of() : List.copyOf(sourceImageIndices);
            orderedAssetIds = orderedAssetIds == null ? List.of() : List.copyOf(orderedAssetIds);
            preserve = preserve == null ? Set.of() : Set.copyOf(preserve);
        }

        public static Plan clarify(String question) {
            return new Plan(Status.NEEDS_CLARIFICATION, List.of(), List.of(), 0, List.of(),
                    List.of(), "", Set.of(), "", singleQuestion(question));
        }

        public static Plan notApplicable(List<StoredImage> images) {
            return notApplicable(images, List.of());
        }

        public static Plan notApplicable(List<StoredImage> images, List<ImageFact> facts) {
            return new Plan(Status.NOT_APPLICABLE, images, facts, 0, List.of(), List.of(),
                    "", Set.of(), "", "");
        }

        public boolean ready() { return status == Status.READY; }

        public boolean needsClarification() { return status == Status.NEEDS_CLARIFICATION; }

        /** Per-asset facts keep image identity and version attached to the visual evidence. */
        public List<AssetVisualFact> visualFacts() {
            List<AssetVisualFact> result = new ArrayList<>();
            for (ImageFact fact : facts) {
                if (fact.index() < 1 || fact.index() > images.size()) continue;
                StoredImage image = images.get(fact.index() - 1);
                result.add(new AssetVisualFact(
                        image.assetId(),
                        image.version(),
                        fact.roles().stream().map(Enum::name).sorted().toList(),
                        fact.personCount(),
                        fact.summary(),
                        fact.confidence()));
            }
            return List.copyOf(result);
        }

        public String modelContext() {
            if (!ready()) return "";
            return "\n[内部视觉编辑计划]\n"
                    + "目标人物原始序号=" + targetPersonIndex + "，目标人物assetId=" + targetAssetId + "\n"
                    + "来源原始序号=" + sourceImageIndices + "，工具assetId顺序=" + orderedAssetIds + "\n"
                    + "保留项=" + preserve + "\n编辑计划=" + editInstruction + "\n"
                    + "这是视觉规划Agent基于当前像素形成的后端约束，工具不得遗漏或重排上述assetId。\n"
                    + "[/内部视觉编辑计划]";
        }
    }

    public record AssetVisualFact(
            String assetId,
            int version,
            List<String> roles,
            int personCount,
            String summary,
            double confidence
    ) {
        public AssetVisualFact {
            assetId = assetId == null ? "" : assetId;
            roles = roles == null ? List.of() : List.copyOf(roles);
            summary = summary == null ? "" : summary;
            confidence = clamp(confidence);
        }

        public String annotation() {
            return "视觉事实v1；assetId=" + assetId + "；版本=v" + version
                    + "；角色=" + String.join("/", roles)
                    + "；人物数量=" + personCount
                    + "；描述=" + summary
                    + "；置信度=" + String.format(Locale.ROOT, "%.2f", confidence);
        }
    }
}
