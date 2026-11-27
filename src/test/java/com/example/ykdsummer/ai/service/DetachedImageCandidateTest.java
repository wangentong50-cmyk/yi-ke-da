package com.example.ykdsummer.ai.service;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.*;

class DetachedImageCandidateTest {
    @TempDir Path root;
    @Test void stagingAndReviewCannotReplaceCurrentUserPhotoBeforeAcceptance(){var assets=new LocalImageAssetStore(root);var photo=assets.saveIncoming("owner","original photo",new byte[]{1,2,3},"image/png");var candidate=assets.saveGeneratedDetached("owner","unreviewed candidate",new byte[]{4,5,6},null);assets.annotate("owner",candidate.assetId(),"FAIL");assertThat(assets.current("owner").orElseThrow().assetId()).isEqualTo(photo.assetId());var restarted=new LocalImageAssetStore(root);assertThat(restarted.current("owner").orElseThrow().assetId()).isEqualTo(photo.assetId());assertThat(restarted.find("owner",candidate.assetId(),1)).isPresent();assertThat(restarted.find("other",candidate.assetId(),1)).isEmpty();}
    @Test void onlyExplicitAcceptanceChangesCurrentImage(){var assets=new LocalImageAssetStore(root);assets.saveIncoming("owner","original",new byte[]{1},"image/png");var candidate=assets.saveGeneratedDetached("owner","approved",new byte[]{2},null);assets.selectCurrent("owner",candidate.assetId(),1);assertThat(assets.current("owner").orElseThrow().assetId()).isEqualTo(candidate.assetId());}
    @Test void ossCandidatesDoNotRewriteThePrivateCurrentPointer(){
        var p=new com.example.ykdsummer.ai.config.OssImageProperties();p.setEndpoint("https://fixture.invalid");p.setBucketName("fixture");p.setAccessKeyId("fixture");p.setAccessKeySecret("fixture");
        var oss=org.mockito.Mockito.mock(com.aliyun.oss.OSS.class);var assets=new OssImageAssetStore(p,oss,root);
        var original=assets.saveGenerated("owner","original",new byte[]{1},null);var candidate=assets.saveGeneratedDetached("owner","candidate",new byte[]{2},null);
        assertThat(assets.current("owner").orElseThrow().assetId()).isEqualTo(original.assetId());assertThat(candidate.assetId()).isNotEqualTo(original.assetId());
        org.mockito.Mockito.verify(oss,org.mockito.Mockito.times(1)).putObject(org.mockito.ArgumentMatchers.eq("fixture"),org.mockito.ArgumentMatchers.contains("current-image.properties"),org.mockito.ArgumentMatchers.any(java.io.InputStream.class),org.mockito.ArgumentMatchers.any(com.aliyun.oss.model.ObjectMetadata.class));
    }
    @Test void unconfiguredOssUsesTheSameDetachedSemanticsInItsIsolatedFallback(){var assets=new OssImageAssetStore(new com.example.ykdsummer.ai.config.OssImageProperties(),null,root);var original=assets.saveGenerated("owner","original",new byte[]{1},null);assets.saveGeneratedDetached("owner","candidate",new byte[]{2},null);assertThat(assets.current("owner").orElseThrow().assetId()).isEqualTo(original.assetId());}
}
