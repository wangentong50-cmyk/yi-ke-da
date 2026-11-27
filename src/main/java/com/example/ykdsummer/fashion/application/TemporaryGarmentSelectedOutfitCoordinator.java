package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.service.TemporaryImageBufferCleanupService;
import com.example.ykdsummer.common.security.OpaqueUserKey;
import com.example.ykdsummer.fashion.domain.FashionExternalCandidate;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Service;

/** Rehydrates an exact, short-lived temporary-upload plus public-candidate outfit for authorized try-on. */
@Service
@ConditionalOnBean({FashionDatasetCandidateService.class, FashionSelectedOutfitTryOnService.class})
public class TemporaryGarmentSelectedOutfitCoordinator {
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final FashionDatasetCandidateService candidates;
    private final FashionSelectedOutfitStore selections;
    private final TemporaryImageBufferCleanupService cleanup;
    private volatile ImageAssetMetadataStore metadata = ImageAssetMetadataStore.disabled();
    private volatile TemporaryGarmentCutoutPreparationService preparation;

    @Autowired(required = false)
    void setPreparation(TemporaryGarmentCutoutPreparationService preparation) { this.preparation = preparation; }

    public TemporaryGarmentSelectedOutfitCoordinator(
            TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images,
            FashionDatasetCandidateService candidates,
            FashionSelectedOutfitStore selections,
            TemporaryImageBufferCleanupService cleanup
    ) {
        this.references = references;
        this.images = images;
        this.candidates = candidates;
        this.selections = selections;
        this.cleanup = cleanup;
    }

    @Autowired(required = false)
    void setMetadata(ImageAssetMetadataStore metadata) {
        this.metadata = metadata == null ? ImageAssetMetadataStore.disabled() : metadata;
    }

    /**
     * Rebuilds only from a still-valid selected candidate session. The public
     * candidate image is cached under an opaque, temporary owner so it never
     * replaces the user's current upload or appears as personal wardrobe data.
     */
    public Prepared prepare(String userId) {
        if (userId == null || userId.isBlank()) throw new IllegalStateException("当前会话身份不可用");
        TemporaryGarmentReferenceStore.Reference anchor = references.selected(userId, images)
                .orElseThrow(() -> new IllegalStateException("没有仍有效的已选临时衣物"));
        TemporaryGarmentReferenceStore.ExternalCandidate selected = references.selectedExternalCandidate(userId)
                .orElseThrow(() -> new IllegalStateException("没有仍有效的已选外部搭配候选"));
        String selectedAnchor = references.selectedExternalCandidateAnchor(userId).orElse("");
        if (!anchor.id().equals(selectedAnchor)) {
            throw new IllegalStateException("所选外部候选不属于当前这张临时衣物图片");
        }
        String sessionId = references.currentSessionId(userId)
                .orElseThrow(() -> new IllegalStateException("临时搭配选择会话已过期"));
        StoredImage source = images.find(userId, anchor.assetId(), anchor.version())
                .filter(image -> "uploaded".equalsIgnoreCase(image.source()))
                .filter(image -> image.createdAt() != null
                        && image.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION).isAfter(Instant.now()))
                .orElseThrow(() -> new IllegalStateException("临时衣物图片已过期或版本已变化"));

        FashionExternalCandidate datasetCandidate = candidates.findByCandidateCode(selected.candidateCode())
                .filter(candidate -> candidate.imageAssetId().equals(selected.imageAssetId())
                        && candidate.imageAssetVersion() == selected.imageAssetVersion())
                .orElseThrow(() -> new IllegalStateException("所选公共候选已变更或过期，请重新检索"));
        byte[] candidateBytes = candidates.image(datasetCandidate)
                .orElseThrow(() -> new IllegalStateException("所选公共候选图片目前无法读取"));
        if (!datasetCandidate.imageSha256().isBlank()
                && !datasetCandidate.imageSha256().equalsIgnoreCase(LocalImageAssetStore.sha256(candidateBytes))) {
            throw new IllegalStateException("公共候选图片校验未通过，暂时不能试穿");
        }

        String garmentRole = role(anchor.category());
        String candidateRole = role(datasetCandidate.categoryCode());
        if (garmentRole.isBlank() || candidateRole.isBlank() || garmentRole.equals(candidateRole)) {
            throw new IllegalStateException("当前两件衣物没有可确认的不同搭配部位");
        }

        String temporaryOwner = TemporaryGarmentImageOwners.candidate(userId,sessionId,selected.candidateCode(),selected.imageAssetVersion());
        String operationKey = "candidate:" + selected.candidateCode() + ":v" + selected.imageAssetVersion();
        StoredImage privateCopy = images.saveIncomingIdempotent(temporaryOwner,
                "临时外部搭配候选 " + selected.candidateCode(), candidateBytes,
                safeImageMediaType(datasetCandidate.imageMediaType()), operationKey);
        metadata.record(temporaryOwner, privateCopy, images instanceof OssImageAssetStore ? "oss" : "local");
        Instant expiresAt = source.createdAt().plus(TemporaryGarmentReferenceStore.RETENTION);
        cleanup.register(temporaryOwner, privateCopy, expiresAt);

        // The same extracted garment used on the visible board must be the try-on reference.
        // Passing the original full-person photo here would reintroduce its unrelated clothes and background.
        if (preparation == null) throw new IllegalStateException("白底单品图服务不可用，未使用人物原图替代衣物");
        byte[] cutoutBytes = preparation.readyBytes(userId, anchor)
                .orElseThrow(() -> new IllegalStateException("当前衣物的白底单品图尚未准备完成，请先查看搭配图"));
        String cutoutOwner = TemporaryGarmentImageOwners.cutout(userId,anchor.id());
        String cutoutType = cutoutBytes.length >= 8 && cutoutBytes[0] == (byte) 0x89 ? "image/png" : "image/jpeg";
        StoredImage cutout = images.saveIncomingIdempotent(cutoutOwner, "已提取的临时衣物", cutoutBytes,
                cutoutType, "tryon-cutout:" + anchor.id() + ":" + LocalImageAssetStore.sha256(cutoutBytes));
        metadata.record(cutoutOwner, cutout, images instanceof OssImageAssetStore ? "oss" : "local");
        cleanup.register(cutoutOwner, cutout, expiresAt);

        List<FashionSelectedOutfitStore.Garment> garments = List.of(
                new FashionSelectedOutfitStore.Garment("TEMPORARY_UPLOAD", 0, "", anchor.description(),
                        garmentRole, anchor.category(), anchor.color(), cutoutOwner, cutout.assetId(), cutout.version(),
                        new FashionSelectedOutfitStore.GarmentOrigin(anchor.id(),sessionId,userId,source.assetId(),source.version(),source.contentHash(),cutout.contentHash())),
                new FashionSelectedOutfitStore.Garment("EXTERNAL_CANDIDATE", 0, selected.candidateCode(),
                        datasetCandidate.displayName(), candidateRole, datasetCandidate.categoryCode(),
                        datasetCandidate.colorPrimary(), temporaryOwner, privateCopy.assetId(), privateCopy.version(),
                        new FashionSelectedOutfitStore.GarmentOrigin(anchor.id(),sessionId,FashionReferenceImportService.PUBLIC_ASSET_OWNER,
                            datasetCandidate.imageAssetId(),datasetCandidate.imageAssetVersion(),privateCopy.contentHash(),privateCopy.contentHash())));
        FashionSelectedOutfitStore.Option option = new FashionSelectedOutfitStore.Option(
                1, garments, anchor.description() + " + " + datasetCandidate.displayName(),
                "TEMPORARY_UPLOAD+EXTERNAL_CANDIDATE", List.of(
                        "temporary-session=" + sessionId,
                        "upload=" + source.assetId() + ":v" + source.version(),
                        "candidate=" + selected.candidateCode() + ":v" + selected.imageAssetVersion()));
        String recommendationId = "temporary-garment:" + sessionId;
        FashionSelectedOutfitStore.Recommendation current = selections.current(userId).orElse(null);
        if (current == null || !current.recommendationId().equals(recommendationId)
                || !current.options().equals(List.of(option))) {
            selections.open(userId, recommendationId, "TEMPORARY_MIXED", List.of(option));
        }
        if (selections.selected(userId).filter(option::equals).isEmpty()) {
            selections.select(userId, option.rank());
        }
        if (selections.selected(userId).filter(option::equals).isEmpty()) {
            throw new IllegalStateException("临时整套穿搭状态无法安全锁定");
        }
        return new Prepared(sessionId, recommendationId, option, source, privateCopy);
    }

    private static String safeImageMediaType(String value) {
        String mediaType = value == null ? "" : value.strip().toLowerCase(Locale.ROOT);
        return List.of("image/png", "image/jpeg", "image/webp", "image/avif")
                .contains(mediaType) ? mediaType : "image/jpeg";
    }

    private static String role(String value) {
        String normalized = value == null ? "" : value.strip().toUpperCase(Locale.ROOT);
        if (normalized.contains("TOP") || normalized.contains("SHIRT") || normalized.contains("BLOUSE")
                || normalized.contains("上衣") || normalized.contains("上装") || normalized.contains("衬衫")) {
            return "TOP";
        }
        if (normalized.contains("BOTTOM") || normalized.contains("PANT") || normalized.contains("JEAN")
                || normalized.contains("SKIRT") || normalized.contains("下装") || normalized.contains("裤")
                || normalized.contains("裙")) {
            return "BOTTOM";
        }
        if (normalized.contains("OUTER") || normalized.contains("JACKET") || normalized.contains("COAT")) {
            return "OUTERWEAR";
        }
        if (normalized.contains("外套") || normalized.contains("夹克")) return "OUTERWEAR";
        return "";
    }

    public record Prepared(
            String sessionId,
            String recommendationId,
            FashionSelectedOutfitStore.Option option,
            StoredImage uploadedGarment,
            StoredImage externalCandidate
    ) { }
}
