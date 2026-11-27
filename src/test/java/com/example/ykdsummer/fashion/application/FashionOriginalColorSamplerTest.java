package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class FashionOriginalColorSamplerTest {
    @Test void conflictingVisualBlueLabelAndOriginalCyanPixelsRequireReview()throws Exception {
        var node=json.readTree("""
            {"colors":{"primaryCode":"BLUE"},"colorSampling":{"regionApproved":true,
            "completeVisiblePalette":true,"polygon":[[0,0],[1,0],[1,1],[0,1]]}}
            """);
        assertThat(FashionOriginalColorSampler.observe(image(false),"a".repeat(64),node).path("colorProfile").path("status").asText()).isEqualTo("CONFLICT");
    }
    private final ObjectMapper json=new ObjectMapper();
    private byte[] image(boolean multicolor)throws Exception {
        var image=new BufferedImage(100,100,BufferedImage.TYPE_INT_RGB);
        int[] colors={0xFFFFFF,0xC93B3B,0x45865C,0x386CC7};
        for(int y=0;y<100;y++)for(int x=0;x<100;x++)image.setRGB(x,y,multicolor?colors[x/25]:0x4C96AA);
        var out=new ByteArrayOutputStream();ImageIO.write(image,"png",out);return out.toByteArray();
    }
    @Test void samplesOnlyApprovedOriginalRegionAndPreservesIdentityAndNumericEvidence()throws Exception {
        var node=json.readTree("""
            {"colors":{"primaryCode":"CYAN","secondaryCodes":[]},"colorSampling":{"regionApproved":true,
            "completeVisiblePalette":true,"polygon":[[0,0],[1,0],[1,1],[0,1]]}}
            """);
        var result=FashionOriginalColorSampler.observe(image(false),"a".repeat(64),node);
        var profile=result.path("colorProfile");
        assertThat(profile.path("status").asText()).isEqualTo("ACCEPTED");
        assertThat(profile.path("primaryHex").asText()).isEqualTo("#4C96AA");
        assertThat(profile.path("sourceSha256").asText()).isEqualTo("a".repeat(64));
        assertThat(profile.path("sampleCount").asInt()).isGreaterThan(64);
        assertThat(node.has("colorProfile")).isFalse();
    }
    @Test void fourthSignificantColorIsNotLostByThreeSecondarySummaryLimit()throws Exception {
        var node=json.readTree("""
            {"colors":{"primaryCode":"WHITE","secondaryCodes":["RED","GREEN"]},"colorSampling":{"regionApproved":true,
            "completeVisiblePalette":true,"polygon":[[0,0],[1,0],[1,1],[0,1]]}}
            """);
        var profile=FashionOriginalColorSampler.observe(image(true),"a".repeat(64),node).path("colorProfile");
        assertThat(profile.path("distribution").size()).isEqualTo(4);
        assertThat(profile.path("extraSignificantColors").toString()).contains("BLUE");
    }
    @Test void absentApprovalAndInvalidRegionDoNotInventPhysicalMeasurement()throws Exception {
        assertThat(FashionOriginalColorSampler.observe(image(false),"a".repeat(64),json.readTree("{\"colors\":{\"primaryCode\":\"CYAN\"}}")).has("colorProfile")).isFalse();
        var invalid=json.readTree("{\"colorSampling\":{\"regionApproved\":true,\"polygon\":[[0,0],[2,0],[1,1]]}}");
        assertThat(FashionOriginalColorSampler.observe(image(false),"a".repeat(64),invalid).path("colorProfile").path("status").asText()).isEqualTo("UNUSABLE");
    }
}
