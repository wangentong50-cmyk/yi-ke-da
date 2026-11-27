package com.example.ykdsummer.ai.tool;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.model.AiArtifact;
import com.example.ykdsummer.ai.model.ToolExecutionEvidence;
import org.junit.jupiter.api.Test;

class ToolArtifactCollectorTest {
    @Test void aNewRecommendationPageSupersedesOldOptionsAndProofButKeepsOtherMedia() {
        ToolArtifactCollector collector=new ToolArtifactCollector();collector.begin("user");
        var board=AiArtifact.image(new byte[]{99},"搭配板","board",1);collector.add(board);
        for(int i=1;i<=6;i++)collector.add(option("old",i));
        collector.recordEvidence(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","OLD",6));
        collector.recordEvidence(ToolExecutionEvidence.imageInspected("analyze_image_garments"));
        for(int i=1;i<=6;i++)collector.add(option("new",i));
        collector.recordEvidence(ToolExecutionEvidence.retrievalCompleted("search_temporary_garment_candidates","NEW",6));
        var result=collector.finishSnapshot();
        assertThat(result.artifacts()).hasSize(7).contains(board);
        assertThat(result.artifacts().stream().filter(a->!a.recommendationPageKey().isBlank())).hasSize(6)
            .allSatisfy(a->assertThat(a.selectionAction().selectionSessionId()).isEqualTo("new"));
        assertThat(result.evidence()).hasSize(2).noneMatch(e->e.state().equals("OLD"));
    }
    private static AiArtifact option(String page,int rank) {
        return AiArtifact.selectableImage(new byte[]{(byte)page.hashCode(),(byte)rank},"裤子","asset-"+page+rank,1,rank,
            AiArtifact.SelectionAction.temporaryExternalCandidate(page,page+rank,rank));
    }

    @Test
    void suppressesSameImagePayloadProducedByTwoToolsInOneTurn() {
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("wechat-user");

        collector.add(AiArtifact.image(new byte[]{1, 2, 3}, "首次场景拼图", "asset-1", 1));
        collector.add(AiArtifact.image(new byte[]{1, 2, 3}, "重复展示拼图", "asset-2", 1));
        collector.add(AiArtifact.image(new byte[]{4, 5, 6}, "第二套拼图", "asset-3", 1));

        assertThat(collector.finish()).hasSize(2)
                .extracting(AiArtifact::description)
                .containsExactly("首次场景拼图", "第二套拼图");
    }

    @Test
    void preservesCompletedZeroHitRetrievalEvidence() {
        ToolArtifactCollector collector = new ToolArtifactCollector();
        collector.begin("wechat-user");
        collector.recordEvidence(ToolExecutionEvidence.retrievalCompleted(
                "search_wardrobe", "STRUCTURED_FILTER", 0));

        ToolArtifactCollector.Snapshot snapshot = collector.finishSnapshot();

        assertThat(snapshot.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.count()).isZero();
            assertThat(evidence.provesRetrieval()).isTrue();
        });
    }
}
