package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import com.example.ykdsummer.fashion.domain.FashionTryOnContract;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TryOnAttributeReviewTest {
    static FashionTryOnContract contract(){return new FashionTryOnContract(1,List.of(new FashionTryOnContract.Garment("TOP","img_product",2,
            Map.of("LENGTH",new FashionTryOnContract.Fact("LONG","CATALOG_ANNOTATION",.95),"FIT",new FashionTryOnContract.Fact("LOOSE","CATALOG_ANNOTATION",.95)))));}
    private String result(String length,String fit,String top){return """
            {"checks":{"TOP_MATCH":{"verdict":"%s","reason":"衣物对比依据"},"BOTTOM_MATCH":{"verdict":"MATCH","reason":"下装一致"},
            "TOP_LENGTH":{"verdict":"%s","reason":"可见下摆对比"},"TOP_FIT":{"verdict":"%s","reason":"可见宽松廓形"}}}
            """.formatted(top,length,fit);}
    @Test void explicitShorteningOrSlimmingRejectsEvenWhenBaseMatchPassed(){
        for(String[] values:List.of(new String[]{"DIFFERENT","MATCH"},new String[]{"MATCH","DIFFERENT"}))
            assertThat(ImageInspectionService.auditResult(result(values[0],values[1],"MATCH"),ImageInspectionService.AuditScope.TARGET_OUTFIT,contract().reviewKeys())).startsWith("FAIL\n").contains("=DIFFERENT");
    }
    @ParameterizedTest @ValueSource(strings={"NOT_VISIBLE","UNVERIFIABLE"}) void hiddenOptionalFactsAreExplicitlySkippedNotFalselyVerified(String verdict){
        assertThat(ImageInspectionService.auditResult(result(verdict,"MATCH","MATCH"),ImageInspectionService.AuditScope.TARGET_OUTFIT,contract().reviewKeys()))
                .startsWith("PASS\n").contains("TOP_LENGTH=SKIPPED("+verdict+")").doesNotContain("TOP_LENGTH=MATCH");
    }
    @Test void optionalSkipsCannotRelaxMandatoryClothingChecks(){
        assertThat(ImageInspectionService.auditResult(result("NOT_VISIBLE","MATCH","DIFFERENT"),ImageInspectionService.AuditScope.TARGET_OUTFIT,contract().reviewKeys())).startsWith("FAIL\n");
    }
    @Test void missingOrMalformedRequiredReviewKeysAreNotSilentlyAccepted(){
        var missing="{\"checks\":{\"TOP_MATCH\":{\"verdict\":\"MATCH\",\"reason\":\"same\"},\"BOTTOM_MATCH\":{\"verdict\":\"MATCH\",\"reason\":\"same\"}}}";
        assertThat(ImageInspectionService.isTemporaryUnavailableReply(ImageInspectionService.auditResult(missing,ImageInspectionService.AuditScope.TARGET_OUTFIT,contract().reviewKeys()))).isTrue();
        assertThat(ImageInspectionService.isTemporaryUnavailableReply(ImageInspectionService.auditResult(result("MAYBE","MATCH","MATCH"),ImageInspectionService.AuditScope.TARGET_OUTFIT,contract().reviewKeys()))).isTrue();
    }
    @Test void immutableReferencesRoundTripAndLegacyReceiptsDefaultEmpty() throws Exception {
        var json=new ObjectMapper();var refs=new ImageRenderScope.References("user","img_person",1,"img_board",3,"OUTFIT_TOP_AND_BOTTOM",contract());
        assertThat(json.readValue(json.writeValueAsString(refs),ImageRenderScope.References.class)).isEqualTo(refs);
        var legacy="{\"user\":\"user\",\"personAsset\":\"img_person\",\"personVersion\":1,\"garmentAsset\":\"img_board\",\"garmentVersion\":3,\"category\":\"TOP\"}";
        assertThat(json.readValue(legacy,ImageRenderScope.References.class).tryOnContract().present()).isFalse();
    }
    @Test void channelJournalCopiesTheSameFrozenContractWithBothReceipts(){
        var journal=new ImageChannelJournal(new ObjectMapper(),(org.springframework.jdbc.core.JdbcTemplate)null);
        var job=new ImageChannelJournal.Job();job.references=new ImageRenderScope.References("user","img_person",1,"img_board",3,"OUTFIT_TOP_AND_BOTTOM",contract());
        var entry=journal.create("user","a".repeat(64),job);
        journal.update("user",entry.id(),j->{j.tt.taskId="supplier-task";j.kitty.state="SUBMITTED";});
        assertThat(journal.find("user",entry.id()).orElseThrow().data().references.tryOnContract()).isEqualTo(contract());
    }
    @Test void attributeChecksShareOneExistingVisionRequest() throws Exception {
        var root=java.nio.file.Files.createTempDirectory("attribute-review-");
        try {
            var assets=new LocalImageAssetStore(root);var pixels=new java.awt.image.BufferedImage(16,16,java.awt.image.BufferedImage.TYPE_INT_RGB);
            var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(pixels,"png",bytes);
            var output=assets.saveIncoming("user","output",bytes.toByteArray(),"image/png");var garment=assets.saveIncoming("user","garment",bytes.toByteArray(),"image/png");
            var gateway=org.mockito.Mockito.mock(ChatCompletionsVisionGateway.class);
            org.mockito.Mockito.when(gateway.inspectWithReferences(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyList())).thenReturn(result("MATCH","MATCH","MATCH"));
            var service=new ImageInspectionService(gateway,assets);
            assertThat(service.inspectAuditReferences(List.of(output,garment),"Target review",ImageInspectionService.AuditScope.TARGET_OUTFIT,contract())).startsWith("PASS\n");
            var prompt=org.mockito.ArgumentCaptor.forClass(String.class);
            org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(1)).inspectWithReferences(prompt.capture(),org.mockito.ArgumentMatchers.anyList());
            assertThat(prompt.getValue()).contains("TOP_LENGTH=LONG","TOP_FIT=LOOSE","TOP_LENGTH=[MATCH,DIFFERENT,UNVERIFIABLE,NOT_VISIBLE]").doesNotContain("TOP_SLEEVE");
        } finally {
            try(var paths=java.nio.file.Files.walk(root)){for(var p:paths.sorted(java.util.Comparator.reverseOrder()).toList())java.nio.file.Files.deleteIfExists(p);}
        }
    }
}
