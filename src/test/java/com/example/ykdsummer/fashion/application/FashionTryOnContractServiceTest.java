package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.fashion.domain.*;
import com.example.ykdsummer.fashion.persistence.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FashionTryOnContractServiceTest {
    @Test void copiedCatalogGarmentRetainsOriginalOptionalAttributesOnItsRenderedImage() {
        when(product.attributesJson()).thenReturn("{\"tryOnAttributes\":{\"length\":{\"value\":\"LONG\",\"confidence\":0.95}}}");
        var g=selected();var copy=new FashionSelectedOutfitStore.Garment(g.scope(),g.wardrobeItemId(),g.candidateCode(),g.displayName(),g.role(),g.categoryCode(),g.colorPrimary(),"temporary-external:fixture","copy-image",1,
            new FashionSelectedOutfitStore.GarmentOrigin("ref","session",g.assetOwner(),g.assetId(),g.assetVersion(),"hash","hash"));
        assertThat(service.contract("user",List.of(copy)).reviewKeys()).contains("TOP_LENGTH");
    }
    FashionReferenceRepository references=mock(FashionReferenceRepository.class);
    FashionCoreRepository wardrobe=mock(FashionCoreRepository.class);
    FashionReferenceGarment product=mock(FashionReferenceGarment.class);
    FashionTryOnContractService service=new FashionTryOnContractService(references,wardrobe,new ObjectMapper());
    FashionSelectedOutfitStore.Garment selected(String scope,String owner,String asset,int version){
        return new FashionSelectedOutfitStore.Garment(scope,5,"DATASET-example-2","product","TOP","TOP","BLACK",owner,asset,version);
    }
    FashionSelectedOutfitStore.Garment selected(){return selected("EXTERNAL_CANDIDATE",FashionReferenceImportService.PUBLIC_ASSET_OWNER,"img_product",2);}
    @BeforeEach void setup(){
        var look=mock(FashionReferenceLook.class);when(look.status()).thenReturn("ACTIVE");when(look.garments()).thenReturn(List.of(product));
        when(references.findByReferenceCode("example")).thenReturn(Optional.of(look));
        when(product.itemIndex()).thenReturn(2);when(product.cutoutAssetId()).thenReturn("img_product");when(product.cutoutAssetVersion()).thenReturn(2);
        when(product.confidence()).thenReturn(new BigDecimal(".96"));when(product.attributesJson()).thenReturn("{}");
        when(product.lengthCode()).thenReturn("LONG");when(product.sleeveCode()).thenReturn("LONG_SLEEVE");when(product.fitCode()).thenReturn("LOOSE");
    }
    @Test void reusesExistingTrustedFieldsWithoutAnyRecognitionDependency(){
        var c=service.contract("user",List.of(selected()));
        assertThat(c.reviewKeys()).containsExactly("TOP_FIT","TOP_LENGTH","TOP_SLEEVE");
        verify(references).findByReferenceCode("example");verifyNoInteractions(wardrobe);
    }
    @Test void fieldSpecificLowConfidenceOverridesStrongAggregate(){
        when(product.attributesJson()).thenReturn("{\"confidence\":{\"fit\":0.4}}");
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).contains("TOP_LENGTH").doesNotContain("TOP_FIT");
    }
    @Test void absentOrWeakConfidenceSkipsFieldsRatherThanInventingThem(){
        when(product.confidence()).thenReturn(new BigDecimal(".72"));
        assertThat(service.contract("user",List.of(selected())).present()).isFalse();
        when(product.attributesJson()).thenReturn("{\"confidence\":{\"length\":0.92}}");
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).containsExactly("TOP_LENGTH");
    }
    @Test void explicitFutureMetadataSupportsShoulderHemAndWearingMode(){
        when(product.attributesJson()).thenReturn("""
                {"tryOnAttributes":{"shoulder":{"value":"DROP_SHOULDER","confidence":0.95},
                "hemShape":{"value":"HIGH_LOW","confidence":0.9},"wearingMode":{"value":"UNTUCKED","confidence":0.99}}}
                """);
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).contains("TOP_SHOULDER","TOP_HEM_SHAPE","TOP_WEARING_MODE");
    }
    @Test void explicitMetadataWithoutConfidenceCannotBorrowAggregateConfidence(){
        when(product.attributesJson()).thenReturn("{\"tryOnAttributes\":{\"fit\":{\"value\":\"SLIM\"}}}");
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).doesNotContain("TOP_FIT");
    }
    @Test void sourceVersionOrOwnerMismatchSkipsOptionalFacts(){
        assertThat(service.contract("user",List.of(selected("EXTERNAL_CANDIDATE",FashionReferenceImportService.PUBLIC_ASSET_OWNER,"img_other",2))).present()).isFalse();
        assertThat(service.contract("user",List.of(selected("EXTERNAL_CANDIDATE",FashionReferenceImportService.PUBLIC_ASSET_OWNER,"img_product",1))).present()).isFalse();
        clearInvocations(references);
        assertThat(service.contract("user",List.of(selected("EXTERNAL_CANDIDATE","foreign","img_product",2))).present()).isFalse();
        assertThat(service.contract("user",List.of(selected("PERSONAL_WARDROBE","foreign","img_product",2))).present()).isFalse();
        verifyNoInteractions(wardrobe,references);
    }
    @Test void databaseOutageOrRemovedSourceCannotBreakOriginalTryOn(){
        when(references.findByReferenceCode("example")).thenThrow(new IllegalStateException("offline"));
        assertThat(service.contract("user",List.of(selected())).present()).isFalse();
        doReturn(Optional.empty()).when(references).findByReferenceCode("example");
        assertThat(service.contract("user",List.of(selected())).present()).isFalse();
    }
    @Test void malformedOptionalJsonDoesNotDiscardOtherwiseTrustedTypedFields(){
        when(product.attributesJson()).thenReturn("invalid-json");
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).contains("TOP_LENGTH");
    }
    @Test void malformedFieldConfidenceCannotBorrowAggregateConfidence(){
        when(product.attributesJson()).thenReturn("{\"confidence\":{\"fit\":\"untrusted\"}}");
        assertThat(service.contract("user",List.of(selected())).reviewKeys()).doesNotContain("TOP_FIT");
    }
    @Test void missingRepositoriesAndTemporaryPhotosKeepOriginalPath(){
        var optional=new FashionTryOnContractService((FashionReferenceRepository)null,null,new ObjectMapper());
        assertThat(optional.contract("user",List.of(selected())).present()).isFalse();
        assertThat(service.contract("user",List.of(selected("TEMPORARY_UPLOAD","user","img_product",2))).present()).isFalse();
        verifyNoInteractions(wardrobe);
    }
    @Test void frozenFactsDoNotChangeWhenCatalogLaterChanges(){
        var frozen=service.contract("user",List.of(selected()));when(product.lengthCode()).thenReturn("CROPPED");
        assertThat(frozen.guidance()).contains("TOP_LENGTH=LONG").doesNotContain("CROPPED");
    }
    @Test void ownedWardrobeFactsRequireBothOwnershipAndExactImageVersion(){
        var image=mock(FashionImageAsset.class);when(image.assetId()).thenReturn("img_product");when(image.version()).thenReturn(2);
        var item=mock(WardrobeItem.class);when(item.fitCode()).thenReturn("RELAXED");when(item.attributeConfidence()).thenReturn(new BigDecimal(".96"));
        when(item.attributesJson()).thenReturn("{}");when(wardrobe.primaryWardrobeImage("user",5)).thenReturn(Optional.of(image));
        when(wardrobe.findOwnedWardrobeItem("user",5)).thenReturn(Optional.of(item));
        var garment=selected("PERSONAL_WARDROBE","user","img_product",2);
        assertThat(service.contract("user",List.of(garment)).reviewKeys()).containsExactly("TOP_FIT");
        assertThat(service.contract("user",List.of(selected("PERSONAL_WARDROBE","user","img_product",1))).present()).isFalse();
        verify(wardrobe,times(1)).findOwnedWardrobeItem("user",5);
    }
}
