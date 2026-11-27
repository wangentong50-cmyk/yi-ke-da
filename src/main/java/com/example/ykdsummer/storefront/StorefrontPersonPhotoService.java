package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Instant;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Separates the original person photo from extracted garments and generated outfit boards. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontPersonPhotoService {
    private final StorefrontPersonPhotoStore photos;
    private final LocalImageAssetStore images;
    private final FashionPersonTemplateService templates;
    private final ImageAssetMetadataStore metadata;
    private final StorefrontPhotoConsentStore consents;
    private final StorefrontProperties properties;

    public StorefrontPersonPhotoService(StorefrontPersonPhotoStore photos, LocalImageAssetStore images,
            FashionPersonTemplateService templates, ImageAssetMetadataStore metadata,
            StorefrontPhotoConsentStore consents, StorefrontProperties properties) {
        this.photos = photos; this.images = images; this.templates = templates;
        this.metadata = metadata; this.consents = consents; this.properties = properties;
    }

    /** Run after shared ingress saved the actual upload; never accepts a generated board as a person. */
    public void remember(String journeyId, String userId, String requestId,
                         StorefrontMessageProcessor.ImageRef timeline, AiImage upload) {
        remember(journeyId, userId, requestId, timeline, upload, false);
    }

    /** A reference upload cannot replace an established model; an unsuccessful retake keeps it too. */
    public Capture remember(String journeyId, String userId, String requestId,
                            StorefrontMessageProcessor.ImageRef timeline, AiImage upload, boolean replace) {
        if (!consents.isGranted(journeyId, properties.getPhotoProcessingConsentVersion()))
            return new Capture(false, false, "请先同意照片处理说明");
        String hash = LocalImageAssetStore.sha256(upload.bytes());
        var previous = current(journeyId, userId);
        if (previous.filter(photo -> photo.ready() && (!replace || photo.contentHash().equals(hash))).isPresent())
            return new Capture(true, true, "");
        var source = images.current(userId)
                .filter(image -> "uploaded".equals(image.source()) && hash.equals(image.contentHash()))
                .orElseGet(() -> images.saveIncomingIdempotent(userId, "本次现场原照片", upload.bytes(),
                        upload.mediaType(), "storefront-person-source:" + requestId));
        metadata.record(userId, source, images instanceof OssImageAssetStore ? "oss" : "local");
        String templateId = null;
        String status = "CHECK_UNAVAILABLE";
        String guidance = "照片已保留，人物检查暂时没完成；可继续搭配，试穿前再确认这张照片。";
        try {
            var active = templates.active(userId).filter(t -> source.assetId().equals(t.sourceAssetId())
                    && source.version() == t.sourceAssetVersion());
            if (active.isPresent()) { templateId = active.get().id(); status = "READY"; guidance = ""; }
            else {
                var result = templates.saveFromPhoto(userId, source.assetId(), source.version(), "本次现场照片");
                status = result.assessment().status().name();
                guidance = result.saved() ? "" : result.assessment().retakeGuidance();
                if (result.saved()) templateId = result.template().id();
            }
        } catch (RuntimeException unavailable) { /* Recognition may continue; never claim unverified photo is ready. */ }
        boolean ready = "READY".equals(status) && templateId != null && !templateId.isBlank();
        if (!ready && previous.isPresent()) return new Capture(false, false, guidance);
        photos.save(new StorefrontPersonPhotoStore.Photo(journeyId, userId, requestId, timeline.assetId(),
                timeline.version(), hash, templateId, status, guidance, Instant.now().plus(properties.getJourneyTtl())));
        return new Capture(ready, ready, guidance);
    }

    public record Capture(boolean accepted, boolean ready, String guidance) { }

    public Optional<StorefrontPersonPhotoStore.Photo> current(String journeyId, String userId) {
        if (!consents.isGranted(journeyId, properties.getPhotoProcessingConsentVersion())) return Optional.empty();
        return photos.current(journeyId, userId).filter(photo -> images.find("storefront-timeline:" + journeyId,
                photo.assetId(), photo.version()).filter(image -> "uploaded".equals(image.source())
                    && photo.contentHash().equals(image.contentHash())).isPresent());
    }

    public boolean ready(String journeyId, String userId) { return current(journeyId, userId).filter(p -> p.ready()).isPresent(); }

    /** Confirmation activates only the exact photo approved for this journey, never another member's old template. */
    public boolean activate(String journeyId, String userId) {
        var photo = current(journeyId, userId).filter(p -> p.ready());
        if (photo.isEmpty()) return false;
        templates.activate(userId, photo.get().templateId());
        return true;
    }

    public AiImage original(String journeyId, String userId, String expectedPhotoId) {
        var photo = current(journeyId, userId).filter(p -> p.photoId().equals(expectedPhotoId))
                .orElseThrow(() -> new IllegalArgumentException("照片已变化或失效，请重新确认"));
        var stored = images.find("storefront-timeline:" + journeyId, photo.assetId(), photo.version()).orElseThrow();
        byte[] bytes = images.readBytes(stored);
        if (!photo.contentHash().equals(LocalImageAssetStore.sha256(bytes))) throw new IllegalStateException("原照片校验失败");
        return new AiImage(stored.mediaType(), bytes, AiImage.Detail.AUTO);
    }

    public View view(String journeyId, String userId) {
        return current(journeyId, userId).map(p -> new View(true, p.ready(), p.photoId(),
                "/api/storefront/timeline-assets/" + p.assetId() + "/" + p.version(), p.guidance()))
                .orElse(new View(false, false, "", "", ""));
    }
    public record View(boolean available, boolean readyForTryOn, String photoId, String imageUrl, String guidance) { }
}
