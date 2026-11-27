package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitTryOnService;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class StorefrontTryOnRecoveryServiceTest {
    @Test void onlyTheFailedTaskOfTheCurrentExactOutfitOffersRetryAndPhotoReplacement() {
        var tasks = new ImageTaskStatusStore();
        var task = tasks.start("u", ImageTaskStatusStore.Operation.REVISION, "outfit", "board", 1);
        tasks.fail("u", task.taskId(), "视觉一致性审核未通过");
        var tryOn = mock(FashionSelectedOutfitTryOnService.class);
        when(tryOn.currentTask("u")).thenReturn(tasks.find("u", task.taskId()));
        var refs = mock(TemporaryGarmentReferenceStore.class);
        var images = mock(LocalImageAssetStore.class);
        when(refs.boardReadyForCurrentSelection("u", images)).thenReturn(true);
        when(refs.selectedOutfitIdentity("u", images)).thenReturn(Optional.of("exact-outfit-v2"));
        var service = new StorefrontTryOnRecoveryService(tryOn, mock(FashionSelectedOutfitStore.class), refs, images);
        assertThat(service.actions("u", task.taskId())).extracting(QuickAction::id)
                .containsExactly("TRY_ON", "REPLACE_TRY_ON_PHOTO", "BACK_TO_CANDIDATES", "MORE_OPTIONS");
        assertThat(service.actions("u", "stale-task")).isEmpty();
        assertThat(service.actions("other-user", task.taskId())).isEmpty();
        when(refs.boardReadyForCurrentSelection("u", images)).thenReturn(false);
        assertThat(service.actions("u", task.taskId())).isEmpty();
    }

    @Test void runningTaskDoesNotOfferActionsThatWouldResubmitIt() {
        var tasks = new ImageTaskStatusStore();
        var task = tasks.start("u", ImageTaskStatusStore.Operation.REVISION, "outfit", "board", 1);
        var tryOn = mock(FashionSelectedOutfitTryOnService.class);
        when(tryOn.currentTask("u")).thenReturn(Optional.of(task));
        var service = new StorefrontTryOnRecoveryService(tryOn, mock(FashionSelectedOutfitStore.class),
                mock(TemporaryGarmentReferenceStore.class), mock(LocalImageAssetStore.class));
        assertThat(service.actions("u", task.taskId())).isEmpty();
    }
}
