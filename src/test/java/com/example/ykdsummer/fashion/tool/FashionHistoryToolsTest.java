package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionHistorySearchService;
import com.example.ykdsummer.fashion.application.FashionHistorySearchService.Match;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Entry;
import com.example.ykdsummer.fashion.persistence.FashionHistoryRepository.Kind;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class FashionHistoryToolsTest {
    @Test
    void attachesExactResultImageAndKeepsInternalAssetIdsOutOfToolText() {
        FashionHistorySearchService history = org.mockito.Mockito.mock(FashionHistorySearchService.class);
        LocalImageAssetStore images = org.mockito.Mockito.mock(LocalImageAssetStore.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        FashionHistoryTools tools = new FashionHistoryTools(history, images, artifacts, AiTraceLogger.disabled());
        Entry entry = new Entry(Kind.MULTI_IMAGE_EDIT, Instant.parse("2026-09-20T12:30:00Z"),
                "__ykd_multi_refs__:img_aaaaaaaaaaaa#1\n"
                        + "[[ykd_visual_plan_person=img_aaaaaaaaaaaa#1]]\n"
                        + "黑色宽松长裤换到人物身上 img_aaaaaaaaaaaa",
                "img_bbbbbbbbbbbb", 4);
        StoredImage image = new StoredImage("img_bbbbbbbbbbbb", 4, Path.of("effect.png"),
                "历史结果", "", Instant.parse("2026-09-20T12:30:00Z"), "image/png",
                "generated-revision", "");
        when(history.search("user", "黑色长裤", null, null, 3))
                .thenReturn(List.of(new Match(entry, 9)));
        when(images.find("user", "img_bbbbbbbbbbbb", 4)).thenReturn(Optional.of(image));
        when(images.readBytes(image)).thenReturn(new byte[] {1, 2, 3});
        artifacts.begin("user");

        String result = tools.searchSuccessfulFashionHistory("黑色长裤", "", "", null);
        ToolArtifactCollector.Snapshot snapshot = artifacts.finishSnapshot();

        assertThat(result).contains("2026-09-20 20:30", "黑色宽松长裤换到人物身上")
                .doesNotContain("img_", "__ykd_multi_refs__", "ykd_visual_plan_person");
        assertThat(snapshot.artifacts()).hasSize(1);
        assertThat(snapshot.artifacts().getFirst().bytes()).containsExactly(1, 2, 3);
        assertThat(snapshot.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.kind()).isEqualTo("RETRIEVAL_COMPLETED");
            assertThat(evidence.provesRetrieval()).isTrue();
            assertThat(evidence.state()).isEqualTo("SUCCEEDED");
            assertThat(evidence.count()).isEqualTo(1);
        });
    }

    @Test
    void recordsNoMatchAsCompletedRetrievalRatherThanTaskStatusRead() {
        FashionHistorySearchService history = org.mockito.Mockito.mock(FashionHistorySearchService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        FashionHistoryTools tools = new FashionHistoryTools(history,
                org.mockito.Mockito.mock(LocalImageAssetStore.class), artifacts,
                AiTraceLogger.disabled());
        when(history.search("user", "紫色西装", null, null, 3)).thenReturn(List.of());
        artifacts.begin("user");

        String result = tools.searchSuccessfulFashionHistory("紫色西装", "", "", null);
        ToolArtifactCollector.Snapshot snapshot = artifacts.finishSnapshot();

        assertThat(result).contains("没有找到符合这段描述");
        assertThat(snapshot.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence).isEqualTo(
                    ToolExecutionEvidence.retrievalCompleted(
                            "search_successful_fashion_history", "NO_MATCH", 0));
            assertThat(evidence.provesRetrieval()).isTrue();
        });
    }

    @Test
    void invalidDateFailsSafelyWithoutQueryingHistory() {
        FashionHistorySearchService history = org.mockito.Mockito.mock(FashionHistorySearchService.class);
        FashionHistoryTools tools = new FashionHistoryTools(history,
                org.mockito.Mockito.mock(LocalImageAssetStore.class), new ToolArtifactCollector(),
                AiTraceLogger.disabled());

        assertThat(tools.searchSuccessfulFashionHistory("黑色裤子", "not-a-date", "", 3))
                .contains("日期我没有解析准确");
        org.mockito.Mockito.verifyNoInteractions(history);
    }
}
