package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/** Resolves pinned garment images and creates a stable, user-owned real-pixel outfit board. */
@Service
public class FashionSelectedOutfitService {
    private final LocalImageAssetStore images;
    @Autowired(required=false) private FashionReferenceService colorReferences;
    @Autowired(required=false) private FashionCoreService colorWardrobe;
    @Autowired(required=false) private com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore temporaryReferences;
    private void verifyColors(String user,List<FashionSelectedOutfitStore.Option> options){
        options.forEach(com.example.ykdsummer.ai.orchestration.GarmentTaskContext::verify);
        verifyRequirements(options);
        EffectiveColorContext.verifyCurrent();var policy=EffectiveColorContext.effective();
        var scope=RecommendationPreferenceContext.current();
        String owner=user==null?(scope==null?com.example.ykdsummer.ai.orchestration.AgentSessionContext.currentUserId():scope.userId()):user;
        if(scope!=null&&user!=null&&!user.equals(scope.userId()))throw new FashionGarmentSourceException("GARMENT_SOURCE_OWNER");
        var validator=new FashionGarmentSourceValidator(images,colorReferences,colorWardrobe,temporaryReferences);
        for(var option:options)for(var ref:option.garments())validator.verify(owner,ref,
                com.example.ykdsummer.ai.orchestration.GarmentTaskContext.preserved(ref)?EffectiveColorPolicy.empty():policy);
    }
    private void verifyRequirements(List<FashionSelectedOutfitStore.Option> options){
        for(var option:options){
            if(option.requirements().isEmpty())continue;
            com.example.ykdsummer.fashion.domain.FashionGarmentRequirement.validateSlots(option.requirements());
            if(colorReferences==null||option.garments().size()!=option.requirements().size())throw new IllegalStateException("搭配部位资料不完整，请重新检索");
            for(var slot:option.requirements()){
                var matching=option.garments().stream().filter(ref->slot.role().equals(ref.role())).toList();
                if(matching.size()!=1)throw new IllegalStateException("搭配缺少所需部位或包含重复部位");
                var ref=matching.getFirst();
                if(!"EXTERNAL_CANDIDATE".equals(ref.scope())||!FashionReferenceImportService.PUBLIC_ASSET_OWNER.equals(ref.assetOwner()))
                    throw new IllegalStateException("搭配单品来源已变化");
                var code=ref.candidateCode();
                if(!code.startsWith("DATASET-")||code.lastIndexOf('-')<=8)throw new IllegalStateException("搭配单品引用无效");
                int separator=code.lastIndexOf('-');
                var look=colorReferences.activeByReferenceCode(code.substring(8,separator));
                int itemIndex;
                try{itemIndex=Integer.parseInt(code.substring(separator+1));}catch(NumberFormatException invalid){throw new IllegalStateException("搭配单品引用无效",invalid);}
                var current=look.stream().flatMap(l->l.garments().stream()).filter(g->g.itemIndex()==itemIndex
                    &&ref.assetId().equals(g.cutoutAssetId())&&ref.assetVersion()==g.cutoutAssetVersion()).findFirst()
                    .orElseThrow(()->new IllegalStateException("搭配单品已更新，请按原条件重新检索"));
                if(!slot.accepts(current)||!ref.categoryCode().equals(current.subCategoryCode())||!ref.colorPrimary().equals(current.colorPrimary()))
                    throw new IllegalStateException("搭配单品不符合当前部位条件，请重新检索");
            }
        }
    }
    private volatile ImageAssetMetadataStore assetMetadata = ImageAssetMetadataStore.disabled();

    public FashionSelectedOutfitService(LocalImageAssetStore images) {
        this.images = images;
    }

    @Autowired(required = false)
    void setAssetMetadata(ImageAssetMetadataStore assetMetadata) {
        this.assetMetadata = assetMetadata == null ? ImageAssetMetadataStore.disabled() : assetMetadata;
    }

    public Board compose(String userId, FashionSelectedOutfitStore.Option option) {
        verifyColors(userId,List.of(option));
        var result=compose(userId, option, new ConcurrentHashMap<>());
        verifyColors(userId,List.of(option));
        return result;
    }

    public List<Board> composeAll(String userId, List<FashionSelectedOutfitStore.Option> options) {
        List<FashionSelectedOutfitStore.Option> values = options == null ? List.of() : List.copyOf(options);
        verifyColors(userId,values);
        Map<ImageKey, byte[]> imageCache = new ConcurrentHashMap<>();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Board>> futures = values.stream()
                    .map(option -> executor.submit(() -> compose(userId, option, imageCache)))
                    .toList();
            var results=futures.stream().map(FashionSelectedOutfitService::result).toList();
            verifyColors(userId,values);
            return results;
        }
    }

    public List<Composition> composeAllSafely(
            String userId, List<FashionSelectedOutfitStore.Option> options
    ) {
        List<FashionSelectedOutfitStore.Option> values = options == null ? List.of() : List.copyOf(options);
        verifyColors(userId,values);
        Map<ImageKey, byte[]> imageCache = new ConcurrentHashMap<>();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Composition>> futures = values.stream()
                    .map(option -> executor.submit(() -> {
                        try {
                            return new Composition(option.rank(), compose(userId, option, imageCache), "");
                        } catch (RuntimeException failure) {
                            return new Composition(option.rank(), null, failure.getClass().getSimpleName());
                        }
                    })).toList();
            var results=futures.stream().map(FashionSelectedOutfitService::result).toList();
            verifyColors(userId,values);
            return results;
        }
    }

    public List<TransientBoard> composeTransientAll(List<FashionSelectedOutfitStore.Option> options) {
        List<FashionSelectedOutfitStore.Option> values = options == null ? List.of() : List.copyOf(options);
        verifyColors(null,values);
        Map<ImageKey, byte[]> imageCache = new ConcurrentHashMap<>();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<TransientBoard>> futures = values.stream()
                    .map(option -> executor.submit(() -> new TransientBoard(composeBytes(option, imageCache))))
                    .toList();
            var results=futures.stream().map(FashionSelectedOutfitService::result).toList();
            verifyColors(null,values);
            return results;
        }
    }

    private Board compose(
            String userId,
            FashionSelectedOutfitStore.Option option,
            Map<ImageKey, byte[]> imageCache
    ) {
        byte[] boardBytes = composeBytes(option, imageCache);
        StoredImage stored = images.saveGenerated(userId,
                "real-outfit-board:" + option.rank() + ":" + option.summary(), boardBytes, null);
        assetMetadata.record(userId, stored, images instanceof OssImageAssetStore ? "oss" : "local");
        return new Board(stored, boardBytes);
    }

    private byte[] composeBytes(
            FashionSelectedOutfitStore.Option option,
            Map<ImageKey, byte[]> imageCache
    ) {
        if (option == null || option.garments().size() < 2) {
            throw new IllegalArgumentException("A selected outfit requires at least two garments");
        }
        List<OutfitBoardComposer.Source> sources = option.garments().stream()
                .map(garment -> new OutfitBoardComposer.Source(
                        garment.role(), bytes(garment, imageCache)))
                .toList();
        return OutfitBoardComposer.compose(sources, option.rank());
    }

    public StoredImage personImage(String userId, String assetId, int version) {
        return images.find(userId, assetId, version)
                .orElseThrow(() -> new IllegalStateException("人物模板图片已不可用"));
    }

    private byte[] bytes(FashionSelectedOutfitStore.Garment garment, Map<ImageKey, byte[]> imageCache) {
        ImageKey key = new ImageKey(garment.assetOwner(), garment.assetId(), garment.assetVersion());
        return imageCache.computeIfAbsent(key, ignored -> readBytes(garment));
    }

    private byte[] readBytes(FashionSelectedOutfitStore.Garment garment) {
        String owner = garment.assetOwner();
        return images.find(owner, garment.assetId(), garment.assetVersion())
                .map(images::readBytes)
                .orElseThrow(() -> new IllegalStateException(
                        garment.displayName() + " 的固定版本图片已不可用"));
    }

    private static <T> T result(Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Outfit board composition was interrupted", interrupted);
        } catch (ExecutionException failed) {
            Throwable cause = failed.getCause();
            if (cause instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Outfit board composition failed", cause);
        }
    }

    public record Board(StoredImage image, byte[] bytes) {
        public Board {
            bytes = bytes == null ? new byte[0] : bytes.clone();
        }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    public record TransientBoard(byte[] bytes) {
        public TransientBoard { bytes = bytes == null ? new byte[0] : bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    public record Composition(int rank, Board board, String failure) {
        public Composition { failure = failure == null ? "" : failure; }
        public boolean succeeded() { return board != null && board.bytes().length > 0; }
    }

    private record ImageKey(String owner, String assetId, int version) { }
}
