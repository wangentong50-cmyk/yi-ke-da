package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.ImageTaskStatusStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitTryOnService;
import com.example.ykdsummer.localchat.LocalChatCandidateActionService.QuickAction;
import java.util.List;
import java.util.Optional;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Recovery is offered only for the failed task still belonging to the current exact outfit and person. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
@ConditionalOnBean(FashionSelectedOutfitTryOnService.class)
public class StorefrontTryOnRecoveryService {
    private final FashionSelectedOutfitTryOnService tryOn;
    private final FashionSelectedOutfitStore outfits;
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;

    public StorefrontTryOnRecoveryService(FashionSelectedOutfitTryOnService tryOn, FashionSelectedOutfitStore outfits,
            TemporaryGarmentReferenceStore references, LocalImageAssetStore images) {
        this.tryOn = tryOn;
        this.outfits = outfits;
        this.references = references;
        this.images = images;
    }

    public Optional<Recovery> current(String userId) {
        var task = tryOn.currentTask(userId).filter(t -> t.status() == ImageTaskStatusStore.Status.FAILED);
        if (task.isEmpty()) return Optional.empty();
        boolean temporary = references.boardReadyForCurrentSelection(userId, images);
        if (!temporary && !outfits.boardReadyForCurrentSelection(userId)) return Optional.empty();
        String action = temporary ? "TRY_ON_TEMPORARY_OUTFIT" : "TRY_ON_SELECTED_OUTFIT";
        String identity = StorefrontOutfitIdentity.fingerprint(userId, action, outfits, references, images);
        return identity.isBlank() ? Optional.empty() : Optional.of(new Recovery(task.get().taskId(), action, identity));
    }

    public List<QuickAction> actions(String userId, String failedTaskId) {
        return current(userId).filter(r -> r.taskId().equals(failedTaskId)).map(r -> List.of(
                new QuickAction("TRY_ON", "用原照片再试一次"),
                new QuickAction("REPLACE_TRY_ON_PHOTO", "换张照片再试"),
                new QuickAction("BACK_TO_CANDIDATES", "重新选一件"),
                new QuickAction("MORE_OPTIONS", "换一批"))).orElse(List.of());
    }

    public record Recovery(String taskId, String actionCode, String outfitFingerprint) { }
}
