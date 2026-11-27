package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract;
import java.time.Duration;

/** Replaceable provider port for rendering a saved garment on a saved person template. */
public interface VirtualTryOnService {
    default boolean recoverableChannels(){return false;}
    TryOnResult render(String externalUserId, StoredImage personImage, StoredImage garmentImage,
                       String garmentCategoryCode, Duration timeout);

    /** Renders again after a visual audit rejected the previous image. */
    default TryOnResult render(String externalUserId, StoredImage personImage, StoredImage garmentImage,
                               String garmentCategoryCode, Duration timeout, String auditCorrection) {
        return render(externalUserId, personImage, garmentImage, garmentCategoryCode, timeout);
    }

    /** Optional visual facts; old adapters and tasks continue using the original rendering contract. */
    default TryOnResult render(String externalUserId, StoredImage personImage, StoredImage garmentImage,
                               String garmentCategoryCode, Duration timeout, String auditCorrection, FashionTryOnContract contract) {
        return render(externalUserId, personImage, garmentImage, garmentCategoryCode, timeout, auditCorrection);
    }

    record TryOnResult(byte[] imageBytes, String remoteUrl, String failureSummary,boolean pendingOutcome,String reviewEvidence) {
        public TryOnResult(byte[] imageBytes,String remoteUrl,String failureSummary){this(imageBytes,remoteUrl,failureSummary,false,"");}
        public static TryOnResult image(byte[] imageBytes, String remoteUrl) {
            return new TryOnResult(imageBytes == null ? null : imageBytes.clone(), remoteUrl, null);
        }
        public static TryOnResult failed(String failureSummary) { return new TryOnResult(null, null, failureSummary); }
        public static TryOnResult pending(String message){return new TryOnResult(null,null,message,true,"");}
        public static TryOnResult reviewed(byte[] bytes,String url,String evidence){return new TryOnResult(bytes.clone(),url,null,false,evidence==null?"":evidence);}
        public boolean hasImage() { return imageBytes != null && imageBytes.length > 0; }
        @Override public byte[] imageBytes() { return imageBytes == null ? null : imageBytes.clone(); }
    }
}
