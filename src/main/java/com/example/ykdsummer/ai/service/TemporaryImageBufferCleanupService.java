package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.service.ImageTaskStatusStore.Operation;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore.TemporaryImage;
import java.time.Instant;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Deletes expired temporary upload versions while preserving generated revisions and durable references. */
@Service
public class TemporaryImageBufferCleanupService {
    private static final Logger log = LoggerFactory.getLogger(TemporaryImageBufferCleanupService.class);

    private final LocalImageAssetStore imageStore;
    private final ImageTaskStatusStore taskStore;
    private final MultiImageEditPlanner planner;
    private final ConcurrentMap<String, List<TemporaryImage>> inMemoryTemporary = new ConcurrentHashMap<>();
    private volatile ImageAssetMetadataStore metadataStore = ImageAssetMetadataStore.disabled();

    public TemporaryImageBufferCleanupService(LocalImageAssetStore imageStore,
                                              ImageTaskStatusStore taskStore,
                                              MultiImageEditPlanner planner) {
        this.imageStore = imageStore;
        this.taskStore = taskStore;
        this.planner = planner;
    }

    @Autowired(required = false)
    void setMetadataStore(ImageAssetMetadataStore metadataStore) {
        this.metadataStore = metadataStore == null
                ? ImageAssetMetadataStore.disabled()
                : metadataStore;
    }

    public void register(String userId, StoredImage image, Instant expiresAt) {
        if (userId == null || userId.isBlank() || image == null || expiresAt == null
                || !"uploaded".equalsIgnoreCase(image.source())) return;
        if (!imageStore.markTemporaryVersion(userId, image, expiresAt)) {
            throw new IllegalStateException("Incoming image retention could not be recorded in the asset store");
        }
        metadataStore.markTemporary(userId, image, expiresAt);
        String userKey = com.example.ykdsummer.common.security.OpaqueUserKey.from(userId);
        inMemoryTemporary.compute(userKey, (ignored, current) -> {
            List<TemporaryImage> next = new ArrayList<>(current == null ? List.of() : current);
            next.removeIf(value -> value.assetId().equals(image.assetId()) && value.version() == image.version());
            next.add(new TemporaryImage(userId, image.assetId(), image.version(), expiresAt));
            return List.copyOf(next);
        });
    }

    @Scheduled(fixedDelayString = "${app.ai.image-buffer.cleanup-interval:1m}",
            initialDelayString = "${app.ai.image-buffer.cleanup-initial-delay:1m}")
    public void cleanupExpired() {
        List<TemporaryImage> candidates = new ArrayList<>();
        try {
            candidates.addAll(metadataStore.expiredTemporary(Instant.now(), 500));
        } catch (RuntimeException failure) {
            log.warn("Temporary image buffer lookup failed: {}", failure.getClass().getSimpleName());
        }
        Instant now = Instant.now();
        inMemoryTemporary.forEach((userKey, images) -> images.stream()
                .filter(image -> !image.expiresAt().isAfter(now))
                .forEach(candidates::add));
        candidates.stream().distinct().forEach(this::cleanupOne);
    }

    private void cleanupOne(TemporaryImage image) {
        if (image == null || image.userId() == null || image.assetId() == null) return;
        if (isUsedByActiveEdit(image)) return;
        try {
            if (metadataStore.hasActiveWork(image.userId(), image.assetId(), image.version())) return;
            if (!metadataStore.deleteUnreferencedVersion(image.userId(), image.assetId(), image.version())) {
                if (metadataStore.hasActiveWork(image.userId(), image.assetId(), image.version())) return;
                // A foreign-key reference means this upload became durable wardrobe/try-on evidence.
                metadataStore.forgetTemporary(image.userId(), image.assetId(), image.version());
                planner.forgetExpiredImage(image.userId(), image.assetId(), image.version());
                forgetInMemory(image);
                log.info("Preserved referenced image version asset={}, user={}",
                        image.assetId(), anonymize(image.userId()));
                return;
            }
            if (!imageStore.deleteTemporaryVersion(
                    image.userId(), image.assetId(), image.version(), Instant.now())) return;
            metadataStore.forgetTemporary(image.userId(), image.assetId(), image.version());
            planner.forgetExpiredImage(image.userId(), image.assetId(), image.version());
            forgetInMemory(image);
        } catch (RuntimeException failure) {
            log.warn("Temporary image cleanup failed, asset={}, user={}, reason={}",
                    image.assetId(), anonymize(image.userId()), failure.getClass().getSimpleName());
        }
    }

    private void forgetInMemory(TemporaryImage image) {
        String userKey = com.example.ykdsummer.common.security.OpaqueUserKey.from(image.userId());
        inMemoryTemporary.computeIfPresent(userKey, (ignored, current) -> {
            List<TemporaryImage> remaining = current.stream()
                    .filter(value -> !value.assetId().equals(image.assetId()) || value.version() != image.version())
                    .toList();
            return remaining.isEmpty() ? null : remaining;
        });
    }

    private boolean isUsedByActiveEdit(TemporaryImage image) {
        return taskStore.running(image.userId()).stream()
                .anyMatch(task -> switch (task.operation()) {
                    case REVISION -> image.assetId().equals(task.sourceAssetId())
                            && (task.sourceVersion() == 0 || task.sourceVersion() == image.version());
                    case MULTI_REVISION -> task.sourceAssetId() != null
                            && List.of(task.sourceAssetId().split("\\|")).contains(image.assetId());
                    case GENERATE -> false;
                });
    }

    private static String anonymize(String userId) {
        return Integer.toHexString(userId.hashCode());
    }
}
