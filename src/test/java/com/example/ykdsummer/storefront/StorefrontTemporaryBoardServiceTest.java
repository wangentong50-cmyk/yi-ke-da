package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.tool.TemporaryGarmentOutfitBoardTools;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

class StorefrontTemporaryBoardServiceTest {
    @Test void returnsOnlyAnImageBoundToTheCurrentlyVerifiedPairAndAlwaysClearsTheCollector() {
        var refs = mock(TemporaryGarmentReferenceStore.class);
        var images = mock(LocalImageAssetStore.class);
        var collector = new ToolArtifactCollector();
        var composer = mock(TemporaryGarmentOutfitBoardTools.class);
        @SuppressWarnings("unchecked") ObjectProvider<TemporaryGarmentOutfitBoardTools> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(composer);
        when(refs.selectedOutfitIdentity("storefront:u", images)).thenReturn(Optional.of("exact-pair"));
        when(refs.boardReadyForCurrentSelection("storefront:u", images)).thenReturn(true);
        when(composer.composeTemporaryGarmentOutfitBoard(null, null)).thenAnswer(call -> {
            collector.add(AiArtifact.transientImage(new byte[]{9, 8, 7}, "当前搭配"));
            return "完成";
        });
        var service = new StorefrontTemporaryBoardService(refs, images, collector, provider);
        var result = service.compose("storefront:u");
        assertThat(result.accepted()).isTrue();
        assertThat(((ILinkReply.Image) result.reply()).bytes()).containsExactly((byte)9, (byte)8, (byte)7);
        assertThat(collector.userId()).isEqualTo("unknown");
        when(refs.boardReadyForCurrentSelection("storefront:u", images)).thenReturn(false);
        assertThat(service.compose("storefront:u").accepted()).isFalse();
        assertThat(service.compose("other:u").statusCode()).isEqualTo(409);
        verify(composer, times(2)).composeTemporaryGarmentOutfitBoard(null, null);
    }
}
