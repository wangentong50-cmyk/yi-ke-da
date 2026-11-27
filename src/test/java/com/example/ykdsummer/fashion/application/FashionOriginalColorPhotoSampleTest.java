package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.assertj.core.api.Assertions.*;

/** Local-development original photos, never generated cutouts or calibrated textile measurements. */
class FashionOriginalColorPhotoSampleTest {
    @Test void realWebpOriginalsProduceTraceableRegionEvidence()throws Exception {
        var root=Path.of(System.getenv().getOrDefault("FASHION_COLOR_SAMPLE_ROOT","D:/小红书/wet/纯净数据_20260801/原始套装图"));
        assumeTrue(Files.isDirectory(root),"Local original-photo dataset not available");
        var json=new ObjectMapper();var rows=json.createArrayNode();
        String[] prefixes={"003_","005_","007_"},colors={"GRAY","BLUE","BLACK"};
        double[][] boxes={{.43,.38,.53,.50},{.46,.62,.56,.70},{.46,.48,.57,.56}};
        for(int n=0;n<prefixes.length;n++){
            final String prefix=prefixes[n];Path file;try(var paths=Files.list(root)){file=paths.filter(p->p.getFileName().toString().startsWith(prefix)).findFirst().orElseThrow();}
            var bytes=Files.readAllBytes(file);var sha=LocalImageAssetStore.sha256(bytes);var attrs=json.createObjectNode();attrs.putObject("colors").put("primaryCode",colors[n]).putArray("secondaryCodes");
            var sampling=attrs.putObject("colorSampling");sampling.put("regionApproved",true).put("completeVisiblePalette",false);var polygon=sampling.putArray("polygon");var b=boxes[n];
            polygon.addArray().add(b[0]).add(b[1]);polygon.addArray().add(b[2]).add(b[1]);polygon.addArray().add(b[2]).add(b[3]);polygon.addArray().add(b[0]).add(b[3]);
            var observed=FashionOriginalColorSampler.observe(bytes,sha,attrs).path("colorProfile");
            assertThat(observed.path("status").asText()).isIn("ACCEPTED","CONFLICT","NEEDS_REVIEW");
            assertThat(observed.path("sampleCount").asInt()).isGreaterThanOrEqualTo(64);
            assertThat(observed.path("sourceSha256").asText()).isEqualTo(sha);
            assertThat(observed.path("secondaryCoverage").asText()).isEqualTo("PARTIAL");
            var row=rows.addObject();row.put("source",file.toString()).put("declared",colors[n]).put("scope","original photo region; not physical color accuracy");row.set("profile",observed);
            var points=List.of(List.of(b[0],b[1]),List.of(b[2],b[1]),List.of(b[2],b[3]),List.of(b[0],b[3]));
            var evidence=new com.example.ykdsummer.ai.service.PhotoGarmentEvidence(colors[n],"TOP","UNKNOWN","",java.math.BigDecimal.ONE,java.math.BigDecimal.ONE,points,"MODEL_PROPOSED_REGION",null,"NEEDS_CONFIRMATION","","UNRESOLVED");
            var garment=new com.example.ykdsummer.ai.service.TemporaryGarmentImageAnalyzer.Garment("g","TOP",colors[n],"SOLID","","",java.math.BigDecimal.ONE,"UNKNOWN",java.math.BigDecimal.ZERO,evidence);
            var dual=com.example.ykdsummer.ai.service.PhotoPixelColorObserver.observe(bytes,sha,garment,false);assertThat(dual.evidence().pixels().path("sampleCount").asInt()).isGreaterThanOrEqualTo(64);row.set("dualRecognition",json.valueToTree(dual));
        }
        Files.createDirectories(Path.of("target"));json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target/color-original-photo-samples.json").toFile(),rows);
    }
}
