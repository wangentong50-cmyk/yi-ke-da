package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.WardrobeSearchCriteria;
import com.example.ykdsummer.fashion.persistence.FashionReferenceRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(
        name = {"app.persistence.enabled", "app.fashion.reference.enabled"},
        havingValue = "true")
public class FashionReferenceService {
    private static final Duration ACTIVE_LOOK_SNAPSHOT_TTL = Duration.ofSeconds(30);
    private final FashionReferenceRepository repository;
    private final LocalImageAssetStore images;
    private volatile ActiveLookSnapshot activeLookSnapshot;
    private record ImageKey(String asset,int version){}
    private final com.github.benmanes.caffeine.cache.Cache<ImageKey,byte[]> publicImages=com.github.benmanes.caffeine.cache.Caffeine.newBuilder()
            .maximumWeight(32_000_000).weigher((ImageKey k,byte[] bytes)->bytes.length)
            .expireAfterWrite(Duration.ofMinutes(3)).build();

    public FashionReferenceService(FashionReferenceRepository repository, LocalImageAssetStore images) {
        this.repository = repository;
        this.images = images;
    }

    public List<FashionReferenceLook> search(WardrobeSearchCriteria criteria, int limit) {
        WardrobeSearchCriteria effective = criteria == null
                ? WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null)
                : criteria;
        // Candidate fallback may request the complete active snapshot so exact silhouette/material
        // constraints are not limited to whichever 20 looks happen to be newest.
        int bounded = Math.max(1, Math.min(limit, 2000));
        return activeLooksSnapshot().stream()
                .filter(effective::matches).filter(look->EffectiveColorContext.effective().acceptsOutfit(look.garments())).limit(bounded).toList();
    }

    public Optional<FashionReferenceLook> activeByReferenceCode(String code) {
        return repository.findByReferenceCode(code).filter(l->"ACTIVE".equals(l.status()));
    }
    public Optional<FashionReferenceLook> activeById(long id) {
        return repository.findById(id).filter(l->"ACTIVE".equals(l.status()));
    }
    public List<FashionReferenceLook> activeByGarmentSha256(String sha) {
        return repository.findActiveByGarmentSha256(sha);
    }

    /** Returns the active snapshot filtered only by non-relaxable search facts. */
    public List<FashionReferenceLook> searchHard(WardrobeSearchCriteria criteria, int limit) {
        return searchHardWithEvidence(criteria,limit).looks();
    }
    public com.example.ykdsummer.fashion.persistence.FashionReferenceSearchPage searchHardWithEvidence(WardrobeSearchCriteria criteria,int limit){
        WardrobeSearchCriteria effective = criteria == null
                ? WardrobeSearchCriteria.from(null, null, List.of(), null, null, List.of(), List.of(), null)
                : criteria;
        int bounded = Math.max(1, Math.min(limit, 2000));
        if(repository.supportsFilteredSearch())return repository.activeHardMatchesPage(effective,bounded);
        var looks=activeLooksSnapshot().stream()
                .filter(look -> look.garments().stream().anyMatch(effective::matchesHard))
                .limit(bounded).toList();
        return new com.example.ykdsummer.fashion.persistence.FashionReferenceSearchPage(looks,
            com.example.ykdsummer.fashion.persistence.FashionReferenceSearchPage.Completion.LEGACY_SNAPSHOT,0,0,0);
    }

    private List<FashionReferenceLook> activeLooksSnapshot() {
        Instant now = Instant.now();
        ActiveLookSnapshot current = activeLookSnapshot;
        if (current != null && current.expiresAt().isAfter(now)) return current.looks();
        synchronized (this) {
            current = activeLookSnapshot;
            if (current != null && current.expiresAt().isAfter(now)) return current.looks();
            List<FashionReferenceLook> looks = List.copyOf(repository.activeLooks(2000));
            activeLookSnapshot = new ActiveLookSnapshot(looks, now.plus(ACTIVE_LOOK_SNAPSHOT_TTL));
            return looks;
        }
    }

    public Optional<byte[]> image(FashionReferenceLook look) {
        EffectiveColorContext.verifyCurrent();
        if(look!=null&&!EffectiveColorContext.effective().constraints().isEmpty()){
            var current=repository.findById(look.id()).filter(l->"ACTIVE".equals(l.status())&&l.imageAssetVersion()==look.imageAssetVersion()
                &&l.imageAssetId().equals(look.imageAssetId())&&EffectiveColorContext.effective().acceptsOutfit(l.garments()));
            if(current.isEmpty())return Optional.empty();
        }
        if (look == null || look.imageAssetId().isBlank() || look.imageAssetVersion() < 1) return Optional.empty();
        return images.find(FashionReferenceImportService.PUBLIC_ASSET_OWNER, look.imageAssetId(), look.imageAssetVersion())
                .map(images::readBytes);
    }

    /** Return the accepted single-item cutout attached to a public reference garment. */
    public Optional<byte[]> garmentImage(String assetId, int version) {
        if (assetId == null || assetId.isBlank() || version < 1) return Optional.empty();
        byte[] bytes=publicImages.get(new ImageKey(assetId,version),key->{
            var image=images.find(FashionReferenceImportService.PUBLIC_ASSET_OWNER,assetId,version).orElse(null);if(image==null)return null;
            byte[] original=images.readBytes(image);if(original==null||original.length==0||original.length>8_000_000)return null;
            if(image.contentHash()!=null&&image.contentHash().matches("[0-9a-fA-F]{64}")&&!image.contentHash().equalsIgnoreCase(LocalImageAssetStore.sha256(original)))return null;
            if(!Boolean.TRUE.equals(com.example.ykdsummer.ai.service.PhotoImageQuality.inspect(original).get("usable")))return null;
            return original.clone();
        });
        return Optional.ofNullable(bytes).map(byte[]::clone);
    }

    private record ActiveLookSnapshot(List<FashionReferenceLook> looks, Instant expiresAt) { }
}
