package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionAttributeCatalog;
import java.util.*;

/** Resolves each source on its own terms before checking colors. No model-authored provenance. */
final class FashionGarmentSourceValidator {
    private final LocalImageAssetStore images;
    private final FashionReferenceService catalog;
    private final FashionCoreService wardrobe;
    private final TemporaryGarmentReferenceStore temporary;
    FashionGarmentSourceValidator(LocalImageAssetStore images,FashionReferenceService catalog,FashionCoreService wardrobe,TemporaryGarmentReferenceStore temporary){
        this.images=images;this.catalog=catalog;this.wardrobe=wardrobe;this.temporary=temporary;
    }
    void verify(String user,FashionSelectedOutfitStore.Garment g,EffectiveColorPolicy policy){
        try {
            verifyOwned(user,g,policy);
            var origin=g.origin();
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("GARMENT_SOURCE_VERIFIED",Map.of(
                "scope",g.scope(),"role",g.role(),"renderAsset",g.assetId(),"renderVersion",g.assetVersion(),
                "originalAsset",origin==null?g.assetId():origin.sourceAssetId(),"originalVersion",origin==null?g.assetVersion():origin.sourceVersion()));
        }catch(FashionGarmentSourceException rejected){
            rejected(g,rejected.code(),rejected.field());throw rejected;
        }catch(RuntimeException unavailable){
            rejected(g,"GARMENT_SOURCE_UNAVAILABLE",unavailable.getClass().getSimpleName());throw failure("GARMENT_SOURCE_UNAVAILABLE");
        }
    }
    private void rejected(FashionSelectedOutfitStore.Garment g,String code,String field){
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("GARMENT_SOURCE_REJECTED",Map.of("scope",g.scope(),"role",g.role(),"code",code,"field",field));
    }
    private void verifyOwned(String user,FashionSelectedOutfitStore.Garment g,EffectiveColorPolicy policy){
        switch(g.scope()) {
            case "TEMPORARY_UPLOAD" -> verifyTemporary(user,g,policy);
            case "EXTERNAL_CANDIDATE" -> {
                if(g.origin()!=null||!policy.constraints().isEmpty())verifyCatalog(user,g,policy);
            }
            case "PERSONAL_WARDROBE" -> {
                if(!Objects.equals(user,g.assetOwner()))throw failure("GARMENT_SOURCE_OWNER");
                if(policy.constraints().isEmpty())return;
                if(wardrobe==null)throw failure("GARMENT_SOURCE_UNAVAILABLE");
                var item=wardrobe.ownedWardrobeItem(user,g.wardrobeItemId()).orElseThrow(()->failure("GARMENT_SOURCE_CHANGED"));
                if(!policy.accepts(item))throw failure("GARMENT_COLOR_CONFLICT");
            }
            default -> {if(!policy.constraints().isEmpty())throw failure("GARMENT_SOURCE_MISSING");}
        }
    }
    private void verifyTemporary(String user,FashionSelectedOutfitStore.Garment g,EffectiveColorPolicy policy){
        var origin=origin(g);
        if(temporary==null)throw failure("GARMENT_SOURCE_UNAVAILABLE");
        if(user==null||!user.equals(origin.sourceOwner())||!g.assetOwner().equals(TemporaryGarmentImageOwners.cutout(user,origin.referenceId())))throw failure("GARMENT_SOURCE_OWNER");
        var anchor=temporary.find(user,origin.referenceId(),images).orElseThrow(()->failure("GARMENT_SOURCE_CHANGED"));
        if(!anchor.assetId().equals(origin.sourceAssetId())||anchor.version()!=origin.sourceVersion()
                ||!Objects.equals(anchor.contentHash(),origin.sourceHash())||!anchor.category().equals(g.categoryCode())
                ||!anchor.color().equals(g.colorPrimary())||!FashionAttributeCatalog.sameCategoryFamily(g.role(),anchor.category()))throw failure("GARMENT_SOURCE_CHANGED");
        verifyImages(g,origin);
        // A coarse original observation cannot satisfy a fine-color/pattern-coverage condition.
        // Empty optional evidence stays unknown; it is never marked as pixel-verified here.
        if(!policy.acceptsVisualFacts(g.role(),anchor.category(),anchor.color(),List.of(),"{}"))throw failure("GARMENT_COLOR_CONFLICT");
    }
    private void verifyCatalog(String user,FashionSelectedOutfitStore.Garment g,EffectiveColorPolicy policy){
        if(catalog==null)throw failure("GARMENT_SOURCE_UNAVAILABLE");
        var source=resolveCatalog(g.candidateCode());var origin=g.origin()==null?null:origin(g);
        String asset=origin==null?g.assetId():origin.sourceAssetId();int version=origin==null?g.assetVersion():origin.sourceVersion();
        var garment=source.filter(item->asset.equals(item.cutoutAssetId())&&version==item.cutoutAssetVersion())
            .orElseThrow(()->new FashionGarmentSourceException("GARMENT_SOURCE_CHANGED","catalog_image_version"));
        if(!Objects.equals(g.colorPrimary(),garment.colorPrimary())||!FashionAttributeCatalog.categoryMatches(g.categoryCode(),garment.categoryCode(),garment.subCategoryCode())
                ||!FashionAttributeCatalog.sameCategoryFamily(g.role(),garment.categoryCode()))throw new FashionGarmentSourceException("GARMENT_SOURCE_CHANGED","catalog_color_category");
        if(origin==null){if(!FashionReferenceImportService.PUBLIC_ASSET_OWNER.equals(g.assetOwner()))throw failure("GARMENT_SOURCE_OWNER");}
        else {
            if(user==null||!FashionReferenceImportService.PUBLIC_ASSET_OWNER.equals(origin.sourceOwner())
                    ||!g.assetOwner().equals(TemporaryGarmentImageOwners.candidate(user,origin.sessionId(),g.candidateCode(),origin.sourceVersion())))throw failure("GARMENT_SOURCE_OWNER");
            if(temporary==null)throw failure("GARMENT_SOURCE_UNAVAILABLE");
            if(temporary.find(user,origin.referenceId(),images).isEmpty())throw failure("GARMENT_SOURCE_CHANGED");
            verifyImages(g,origin);
            if(!origin.sourceHash().equals(origin.renderedHash()))throw failure("GARMENT_SOURCE_CHANGED");
        }
        if(!policy.accepts(garment))throw failure("GARMENT_COLOR_CONFLICT");
    }
    private Optional<FashionReferenceGarment> resolveCatalog(String code){
        try {
            if(code.startsWith("DATASET-")){int end=code.lastIndexOf('-');if(end<=8)throw failure("GARMENT_SOURCE_MISSING");
                int item=Integer.parseInt(code.substring(end+1));
                return catalog.activeByReferenceCode(code.substring(8,end)).flatMap(l->l.garments().stream().filter(g->g.itemIndex()==item).findFirst());}
            if(code.matches("[0-9]+:[0-9]+")){
                int index=Integer.parseInt(code.substring(code.indexOf(':')+1));
                return catalog.activeById(Long.parseLong(code.substring(0,code.indexOf(':')))).flatMap(l->l.garments().stream().filter(g->g.itemIndex()==index).findFirst());
            }
            throw failure("GARMENT_SOURCE_MISSING");
        }catch(NumberFormatException invalid){throw failure("GARMENT_SOURCE_MISSING");}
    }
    private void verifyImages(FashionSelectedOutfitStore.Garment g,FashionSelectedOutfitStore.GarmentOrigin o){
        var original=images.find(o.sourceOwner(),o.sourceAssetId(),o.sourceVersion()).orElseThrow(()->failure("GARMENT_SOURCE_CHANGED"));
        var rendered=images.find(g.assetOwner(),g.assetId(),g.assetVersion()).orElseThrow(()->failure("GARMENT_SOURCE_CHANGED"));
        if(!verifiedHash(original).equalsIgnoreCase(o.sourceHash()))throw new FashionGarmentSourceException("GARMENT_SOURCE_CHANGED","original_hash");
        if(!verifiedHash(rendered).equalsIgnoreCase(o.renderedHash()))throw new FashionGarmentSourceException("GARMENT_SOURCE_CHANGED","rendered_hash");
    }
    private String verifiedHash(LocalImageAssetStore.StoredImage asset){
        String stored=Objects.toString(asset.contentHash(),"");if(stored.matches("[0-9a-fA-F]{64}"))return stored;
        // Legacy imported resources predate StoredImage.contentHash. Read the owned original
        // and compare its actual SHA, rather than disabling the copy/original comparison.
        String hash=LocalImageAssetStore.sha256(images.readBytes(asset));
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("GARMENT_ORIGINAL_HASH_RECOMPUTED",Map.of("assetId",asset.assetId(),"version",asset.version()));
        return hash;
    }
    private static FashionSelectedOutfitStore.GarmentOrigin origin(FashionSelectedOutfitStore.Garment g){
        var o=g.origin();if(o==null||blank(o.referenceId())||blank(o.sessionId())||blank(o.sourceOwner())||blank(o.sourceAssetId())
            ||o.sourceVersion()<1||blank(o.sourceHash())||blank(o.renderedHash()))throw failure("GARMENT_SOURCE_MISSING");return o;
    }
    private static boolean blank(String value){return value==null||value.isBlank();}
    private static FashionGarmentSourceException failure(String code){return new FashionGarmentSourceException(code);}
}
