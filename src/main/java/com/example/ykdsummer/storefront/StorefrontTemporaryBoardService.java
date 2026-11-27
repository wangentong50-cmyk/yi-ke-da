package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.TemporaryGarmentReferenceStore;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.bot.service.ILinkReply;
import com.example.ykdsummer.fashion.tool.TemporaryGarmentOutfitBoardTools;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Executes a confirmed UI selection using the same identity-checked composer as the Agent. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontTemporaryBoardService {
    private final TemporaryGarmentReferenceStore references;
    private final LocalImageAssetStore images;
    private final ToolArtifactCollector artifacts;
    private final ObjectProvider<TemporaryGarmentOutfitBoardTools> composers;

    public StorefrontTemporaryBoardService(TemporaryGarmentReferenceStore references,
            LocalImageAssetStore images, ToolArtifactCollector artifacts,
            ObjectProvider<TemporaryGarmentOutfitBoardTools> composers) {
        this.references = references;
        this.images = images;
        this.artifacts = artifacts;
        this.composers = composers;
    }

    public boolean supports(String userId) {
        return userId != null && userId.startsWith("storefront:")
                && composers.getIfAvailable() != null
                && references.selectedOutfitIdentity(userId, images).isPresent();
    }

    public LocalChatWorkflowActionService.Result compose(String userId) {
        if (!supports(userId)) return new LocalChatWorkflowActionService.Result(false,
                "当前衣物或候选已变化，请重新选款。", null, 409);
        artifacts.begin(userId);
        try (var scope = AgentSessionContext.open(new AgentSessionContext.Snapshot(
                userId, "storefront-workflow", "MAKE_BOARD", "MAKE_BOARD", null))) {
            String text = composers.getIfAvailable().composeTemporaryGarmentOutfitBoard(null, null);
            var snapshot = artifacts.finishSnapshot();
            var boards = snapshot.artifacts().stream().filter(a -> a.type() == AiArtifact.Type.IMAGE
                    && a.selectionRank() == 0 && a.bytes() != null && a.bytes().length > 0).toList();
            if (boards.size() != 1 || !references.boardReadyForCurrentSelection(userId, images))
                return new LocalChatWorkflowActionService.Result(false, text, new ILinkReply.Text(text), 409);
            var board = boards.getFirst();
            return new LocalChatWorkflowActionService.Result(true, "搭配图已完成",
                    new ILinkReply.Image(board.bytes(), text, board.description()), 200);
        } finally {
            artifacts.discard();
        }
    }
}
