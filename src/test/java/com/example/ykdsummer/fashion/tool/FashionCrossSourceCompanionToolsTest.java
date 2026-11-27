package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionCrossSourceCompanionService;
import com.example.ykdsummer.fashion.application.FashionQuoteReferenceStore;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitService;
import com.example.ykdsummer.fashion.application.FashionSelectedOutfitStore;
import org.junit.jupiter.api.Test;

class FashionCrossSourceCompanionToolsTest {

    @Test
    void unresolvedQuotedImageStopsBeforeAnyCrossSourceRetrieval() {
        FashionCrossSourceCompanionService recommendations = mock(FashionCrossSourceCompanionService.class);
        FashionSelectedOutfitService boards = mock(FashionSelectedOutfitService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("quote-user");
        FashionCrossSourceCompanionTools tools = new FashionCrossSourceCompanionTools(
                recommendations, new FashionSelectedOutfitStore(), boards,
                artifacts, AiTraceLogger.disabled());
        FashionQuoteReferenceStore quoteReferences = new FashionQuoteReferenceStore();
        quoteReferences.markPending("quote-user", "quoted-message", "contact sheet slot is unresolved");
        tools.setQuoteReferences(quoteReferences);

        String result = tools.recommendCrossSourceCompanion(
                "PERSONAL_WARDROBE", "EXTERNAL_CANDIDATE", 42L, "TOP",
                null, null, null, "约会", "夏季", "简约", null, 3);

        assertThat(result).contains("还没有把它唯一锁定到具体单品", "直接告诉我位置");
        verifyNoInteractions(recommendations, boards);
        artifacts.finish();
    }
}
