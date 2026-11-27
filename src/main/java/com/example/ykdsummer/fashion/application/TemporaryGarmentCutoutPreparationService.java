package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview;
import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract.OriginalAppearance;
import com.example.ykdsummer.ai.tool.ImageTaskRunner;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.domain.ClothingCandidate;
import com.example.ykdsummer.fashion.domain.ClothingCandidateStatus;
import com.example.ykdsummer.fashion.domain.ClothingCompletenessStatus;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Prepares a short-lived standalone image for a temporary uploaded garment.
 *
 * <p>This is deliberately separate from wardrobe ingestion. The generated
 * pixels stay in a one-hour temporary cache and are never written as a
 * wardrobe candidate or item.</p>
 */
@Service
public class TemporaryGarmentCutoutPreparationService {
    private FashionDecisionEvidenceStore decisions;
    @Autowired(required=false)
    void setDecisions(FashionDecisionEvidenceStore value){decisions=value;}
    private static final Logger log = LoggerFactory.getLogger(
            TemporaryGarmentCutoutPreparationService.class);
    private static final Duration RETENTION = TemporaryGarmentReferenceStore.RETENTION;
    private static final Duration PREPARATION_TIMEOUT = Duration.ofMinutes(3);
    private static final Duration FAILURE_RETRY_DELAY = Duration.ofMinutes(3);

    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final GarmentCutoutService cutouts;
    private final ImageTaskRunner workers;
    private volatile TemporaryGarmentCutoutAssetPersistence persistence;
    private OriginalGarmentAppearanceReview appearanceReview;
    @Autowired
    void setAppearanceReview(OriginalGarmentAppearanceReview value) { appearanceReview = value; }
    private final Cache<Key, Preparation> preparations = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterWrite(RETENTION)
            .build();

    public TemporaryGarmentCutoutPreparationService(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            GarmentCutoutService cutouts,
            ImageTaskRunner workers
    ) {
        this.references = references;
        this.images = images;
        this.cutouts = cutouts;
        this.workers = workers;
    }

    @Autowired(required = false)
    void setPersistence(TemporaryGarmentCutoutAssetPersistence persistence) {
        this.persistence = persistence;
    }

    /** Starts preparation once and returns the current short-lived state. */
    public Preparation prepare(String userId, TemporaryGarmentReferenceStore.Reference reference) {
        if (!validUser(userId) || reference == null || reference.id().isBlank()) {
            return Preparation.failed("临时衣物引用无效，无法准备白底图。");
        }
        if (references.find(userId, reference.id(), images).isEmpty()) {
            return Preparation.failed("临时衣物图片已过期或版本不匹配，无法准备白底图。");
        }
        Key key = key(userId, reference);
        synchronized (this) {
            Preparation cached = preparations.getIfPresent(key);
            if (cached != null && !cached.expired()) {
                log.debug("Temporary cutout memory reuse reference={}, status={}", reference.id(), cached.status());
                return cached;
            }
            Preparation persisted = loadReady(userId, reference).orElse(null);
            if (persisted != null) {
                preparations.put(key, persisted);
                log.info("Temporary cutout durable reuse reference={}", reference.id());
                return persisted;
            }
            Preparation current = preparations.getIfPresent(key);
            if (current != null && !current.expired()) return current;
            Preparation queued = new Preparation(Status.QUEUED, null,
                    Instant.now(), Instant.now().plus(PREPARATION_TIMEOUT),
                    "白底单品图准备已排队。");
            preparations.put(key, queued);
            log.info("Temporary cutout preparation queued reference={}", reference.id());
            if (!workers.submit(FashionPipelineProgress.wrap(RecommendationPreferenceContext.wrapRunnable(
                    () -> execute(userId, reference, key))))) {
                Preparation failed = Preparation.failed("白底单品图任务队列已满，未开始拼接。");
                preparations.put(key, failed);
                return failed;
            }
            Preparation finished = preparations.getIfPresent(key);
            return finished == null ? queued : finished;
        }
    }

    public Optional<Preparation> status(
            String userId,
            TemporaryGarmentReferenceStore.Reference reference
    ) {
        if (!validUser(userId) || reference == null) return Optional.empty();
        if (references.find(userId, reference.id(), images).isEmpty()) return Optional.empty();
        Preparation cached = preparations.getIfPresent(key(userId, reference));
        if (cached != null && !cached.expired()) return Optional.of(cached);
        Optional<Preparation> persisted = loadReady(userId, reference);
        if (persisted.isPresent()) return persisted;
        Preparation value = preparations.getIfPresent(key(userId, reference));
        if (value == null) return Optional.empty();
        if (value.expired() && (value.status() == Status.QUEUED
                || value.status() == Status.PROCESSING)) {
            Preparation expired = value.withStatus(Status.EXPIRED, null,
                    "白底单品图准备超时，未使用原图拼接。请重新发送图片。");
            preparations.put(key(userId, reference), expired);
            return Optional.of(expired);
        }
        return Optional.of(value);
    }

    public Optional<byte[]> readyBytes(
            String userId,
            TemporaryGarmentReferenceStore.Reference reference
    ) {
        return status(userId, reference)
                .filter(value -> value.status() == Status.READY && value.imageBytes() != null)
                .map(value->{recordReady(reference,value);return value.imageBytes();});
    }

    /** Waits briefly for an already started cutout without ever falling back to source pixels. */
    public Preparation awaitReady(String userId,
            TemporaryGarmentReferenceStore.Reference reference, Duration maximumWait) {
        Preparation current = prepare(userId, reference);
        long remainingNanos = maximumWait == null ? 0L : Math.max(0L, maximumWait.toNanos());
        long deadlineNanos = System.nanoTime() + remainingNanos;
        synchronized (this) {
            while ((current.status() == Status.QUEUED || current.status() == Status.PROCESSING)
                    && remainingNanos > 0L) {
                try {
                    long millis = Math.max(1L, java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remainingNanos));
                    wait(millis);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
                current = status(userId, reference).orElse(current);
                remainingNanos = deadlineNanos - System.nanoTime();
            }
        }
        if(current.status()==Status.READY)recordReady(reference,current);
        return current;
    }
    private void recordReady(TemporaryGarmentReferenceStore.Reference ref,Preparation ready) {
        if(decisions==null||ref==null||ready.imageBytes()==null)return;
        String outputHash;
        try{outputHash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(ready.imageBytes()));}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
        decisions.record("CUTOUT_READY",java.util.Map.of("anchorCandidateCode",ref.id(),"anchorAssetVersion",ref.version(),
            "anchorContentHash",ref.contentHash(),"outputSha256",outputHash,"policyVersion",OriginalGarmentAppearanceReview.EXTRACTION_POLICY),0,1);
    }

    private void execute(
            String userId,
            TemporaryGarmentReferenceStore.Reference reference,
            Key key
    ) {
        Preparation current = preparations.getIfPresent(key);
        if (current == null) return;
        Preparation processing = current.withStatus(Status.PROCESSING, null,
                "白底单品图正在准备。");
        preparations.put(key, processing);
        try (var reviewBudget=com.example.ykdsummer.ai.orchestration.AgentExecutionBudgetHolder.openTaskBudget(3,4)) {
            if (processing.expired()) {
                preparations.put(key, processing.withStatus(Status.EXPIRED, null,
                        "白底单品图准备超时，未使用原图拼接。请重新发送图片。"));
                return;
            }
            StoredImage source = images.find(userId, reference.assetId(), reference.version())
                    .filter(image -> "uploaded".equalsIgnoreCase(image.source()))
                    .orElseThrow(() -> new IllegalStateException("临时上传图片已过期或不可读"));
            if (!reference.contentHash().isBlank()
                    && !source.contentHash().isBlank()
                    && !reference.contentHash().equalsIgnoreCase(source.contentHash())) {
                throw new IllegalStateException("临时上传图片版本已变化");
            }
            if (appearanceReview == null) throw new IllegalStateException("原衣物外观核对服务不可用，未开始生成");
            ClothingCandidate candidate = candidate(reference, source);
            var appearance = new OriginalAppearance(reference.category(), source.assetId(), source.version(),
                    source.contentHash(), reference.samplingPolygon());
            String instruction = "已确定保留部位="+reference.category()+"（"+switch(reference.category()){case "BOTTOM"->"下装：腰部以下的裤子或裙子，禁止提取上衣";case "OUTERWEAR"->"外套：保留外层衣物，禁止提取内搭或裤子";default->"上衣：上半身衣物，禁止提取裤子或裙子";}+"）。仅提取这件临时衣物，生成无人物、无衣架、无背景干扰的独立白底单品图；"
                    + "不要加入个人衣橱，不要改变衣物细节。不得按名称重染色，保留原图可见颜色、图案和结构。"
                    + (reference.samplingPolygon().isEmpty() ? "" : "定位提示：原图归一化取色区域=" + reference.samplingPolygon()
                    + "。提取包含该布料区域的完整衣物；这不是衣物轮廓，不要只裁出这一小块布料。");
            String ownerId = "temporary-cutout:" + OpaqueUserKey.from(userId);
            StoredImage stored = null;
            byte[] accepted = null;
            for (int attempt = 1; attempt <= 2; attempt++) {
                if (processing.expired()) throw new IllegalStateException("原衣物提取已超时");
                var result = cutouts.cutout(userId, source, candidate, instruction);
                if (!result.hasImage()) throw new IllegalStateException(result.failureSummary().isBlank()
                        ? "白底单品图服务没有返回图片" : result.failureSummary());
                StoredImage staged = images.saveGeneratedDetached(ownerId, "原衣物外观核对：" + reference.id(), result.imageBytes(), null);
                String verdict;
                try { verdict = appearanceReview.review(userId, staged, List.of(appearance), true); }
                catch (RuntimeException failure) { images.deleteVersion(ownerId, staged.assetId(), staged.version()); throw failure; }
                boolean passed = verdict != null && verdict.strip().split("\\R", 2)[0].equalsIgnoreCase("PASS");
                if (decisions != null) decisions.record("CUTOUT_APPEARANCE_REVIEW", java.util.Map.of(
                        "referenceId", reference.id(), "policyVersion", OriginalGarmentAppearanceReview.EXTRACTION_POLICY,
                        "attempt", attempt, "passed", passed, "evidence", verdict == null ? "" : verdict), 0, passed ? 1 : 0);
                log.info("Temporary cutout original appearance review reference={}, attempt={}, passed={}", reference.id(), attempt, passed);
                if (passed) { stored = staged; accepted = result.imageBytes(); break; }
                images.deleteVersion(ownerId, staged.assetId(), staged.version());
                if (ImageInspectionService.isTemporaryUnavailableReply(verdict))
                    throw new IllegalStateException("原衣物外观核对暂不可用，未放行单品图");
                instruction += " 上次提取未通过原图外观核对。直接对照原照片复制这件衣物，保留原图可见色相、明暗、图案和结构，不依据颜色名称重新设计。";
            }
            if (stored == null) throw new IllegalStateException("单品图与原衣物外观不一致，已拦截，未用于搭配或试穿");
            Preparation latest = preparations.getIfPresent(key);
            if (latest == null || latest.expired()) {
                images.deleteVersion(ownerId, stored.assetId(), stored.version());
                preparations.put(key, Preparation.failed("白底单品图结果已超时，未使用过期结果拼接。"));
                signalWaiters();
                return;
            }
            TemporaryGarmentCutoutAssetPersistence durable = persistence;
            if (durable != null) {
                try {
                    durable.save(userId, new TemporaryGarmentCutoutAssetPersistence.Asset(
                            0L, reference.id(), reference.assetId(), reference.version(),
                            reference.contentHash(), ownerId, stored.assetId(), stored.version(),
                            source.createdAt().plus(RETENTION), OriginalGarmentAppearanceReview.EXTRACTION_POLICY));
                } catch (RuntimeException failure) {
                    images.deleteVersion(ownerId, stored.assetId(), stored.version());
                    throw failure;
                }
            }
            preparations.put(key, new Preparation(Status.READY, accepted, latest.startedAt(),
                    source.createdAt().plus(RETENTION), "白底单品图已准备完成，可用于临时搭配板。"));
            signalWaiters();
        } catch (RuntimeException failure) {
            FashionPipelineProgress.stage("CUTOUT_UNAVAILABLE");
            log.warn("Temporary garment cutout preparation failed, user={}, reference={}",
                    anonymize(userId), reference.id(), failure);
            preparations.put(key, Preparation.failed(
                    "白底单品图准备失败，未使用原图拼接；请稍后重试或重新发送图片。"));
            signalWaiters();
        }
    }

    private synchronized void signalWaiters() {
        notifyAll();
    }

    private Optional<Preparation> loadReady(String userId,
            TemporaryGarmentReferenceStore.Reference reference) {
        TemporaryGarmentCutoutAssetPersistence durable = persistence;
        if (durable == null) return Optional.empty();
        return durable.find(userId, reference.id(), reference.assetId(), reference.version(),
                        reference.contentHash(), Instant.now())
                .filter(asset -> OriginalGarmentAppearanceReview.EXTRACTION_POLICY.equals(asset.appearancePolicy()))
                .flatMap(asset -> images.find(asset.ownerId(), asset.resultAssetId(), asset.resultVersion())
                        .map(image -> new Preparation(Status.READY, images.readBytes(image),
                                image.createdAt(), asset.expiresAt(),
                                "白底单品图已准备完成，可用于临时搭配板。")));
    }

    @Scheduled(fixedDelayString = "${app.ai.image-buffer.cleanup-interval:1m}",
            initialDelayString = "${app.ai.image-buffer.cleanup-initial-delay:1m}")
    public void cleanupExpiredAssets() {
        TemporaryGarmentCutoutAssetPersistence durable = persistence;
        if (durable == null) return;
        for (var asset : durable.expired(Instant.now(), 100)) {
            try {
                if (images.deleteVersion(asset.ownerId(), asset.resultAssetId(), asset.resultVersion())) {
                    durable.delete(asset);
                }
            } catch (RuntimeException failure) {
                log.warn("Temporary cutout asset cleanup failed for reference={}", asset.referenceId(), failure);
            }
        }
    }

    private static ClothingCandidate candidate(
            TemporaryGarmentReferenceStore.Reference reference,
            StoredImage source
    ) {
        return new ClothingCandidate(
                "temporary-" + reference.id(), 0L, "", 0L, 0,
                "原照片中的衣物", reference.category(), "UNKNOWN",
                List.of(), List.of(), "", List.of(), "{}", reference.confidence(),
                BigDecimal.ZERO, ClothingCompletenessStatus.READY,
                "", ClothingCandidateStatus.PENDING_SELECTION, null, null,
                "temporary-reference", "temporary", "temporary-v1",
                source.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION),
                reference.rememberedAt(), Instant.now()
        );
    }

    private static Key key(String userId, TemporaryGarmentReferenceStore.Reference reference) {
        return new Key(OpaqueUserKey.from(userId), reference.id(), reference.assetId(),
                reference.version(), reference.contentHash());
    }

    private static boolean validUser(String userId) {
        return userId != null && !userId.isBlank()
                && !"unknown".equalsIgnoreCase(userId)
                && !"anonymous".equalsIgnoreCase(userId);
    }

    private static String anonymize(String userId) {
        return userId == null ? "unknown" : Integer.toHexString(userId.hashCode());
    }

    public enum Status {
        QUEUED, PROCESSING, READY, FAILED, EXPIRED
    }

    public record Preparation(
            Status status,
            byte[] imageBytes,
            Instant startedAt,
            Instant deadline,
            String message
    ) {
        public Preparation {
            imageBytes = imageBytes == null ? null : imageBytes.clone();
            message = message == null ? "" : message;
        }

        @Override
        public byte[] imageBytes() {
            return imageBytes == null ? null : imageBytes.clone();
        }

        public boolean expired() {
            return deadline != null && !deadline.isAfter(Instant.now());
        }

        Preparation withStatus(Status next, byte[] bytes, String nextMessage) {
            return new Preparation(next, bytes, startedAt, deadline, nextMessage);
        }

        static Preparation failed(String message) {
            Instant now = Instant.now();
            return new Preparation(Status.FAILED, null, now, now.plus(FAILURE_RETRY_DELAY), message);
        }
    }

    private record Key(String userScope, String referenceId, String assetId,
                       int version, String contentHash) { }
}
