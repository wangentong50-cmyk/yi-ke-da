package com.example.ykdsummer.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Replay already obtained model observations locally; no new transmission or model call. */
class PhotoConflictRealReplayTest {
    @Test void latestStripedShirtDoesNotRequireConfirmingItsPantsShoesAndBag()throws Exception {
        var file=Path.of("target/photo-user-latest-original.webp");var record=Path.of("target/photo-latest-diagnosis-private.json");assumeTrue(Files.exists(file)&&Files.exists(record),"Explicit local diagnostic photo unavailable");
        var json=new ObjectMapper().findAndRegisterModules();var row=json.readTree(Files.readString(record)).get(0);var original=json.readValue(row.path("original_json").asText(),TemporaryGarmentImageAnalyzer.Result.class);var bytes=Files.readAllBytes(file);assertThat(LocalImageAssetStore.sha256(bytes)).isEqualTo(original.contentHash());
        var garments=PhotoGarmentTargetSelector.select(original.garments(),row.path("resume_prompt").asText()).stream().map(g->"IGNORED".equals(g.evidence().state())?g:PhotoPixelColorObserver.observe(bytes,original.contentHash(),g,false)).toList();garments=PhotoPixelColorObserver.checkOverlaps(garments);
        assertThat(garments.getFirst().category()).isEqualTo("TOP");assertThat(garments.getFirst().pattern()).isEqualTo("STRIPED");assertThat(garments.getFirst().evidence().state()).isEqualTo("READY");assertThat(garments.getFirst().evidence().effectiveSource()).isEqualTo("VISION_WITH_PARTIAL_PIXEL_SUPPORT");assertThat(garments.subList(1,garments.size())).allSatisfy(g->assertThat(g.evidence().state()).isEqualTo("IGNORED"));
        var proof=json.createObjectNode();proof.put("source","local user-requested diagnostic replay").put("newModelCalls",0).put("sourceHashVerified",true).put("relevantGarments",1).put("unrelatedGarments",garments.size()-1);proof.put("pattern",garments.getFirst().pattern()).put("color",garments.getFirst().color()).put("state",garments.getFirst().evidence().state()).put("sourceKind",garments.getFirst().evidence().effectiveSource());proof.put("pixelNearest",garments.getFirst().evidence().pixels().path("observedNearestCode").asText());json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/photo-conflict-real-replay.json").toFile(),proof);
    }
}
