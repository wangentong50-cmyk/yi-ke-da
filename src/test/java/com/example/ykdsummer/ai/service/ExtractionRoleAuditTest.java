package com.example.ykdsummer.ai.service;
import org.junit.jupiter.api.Test;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;
class ExtractionRoleAuditTest {
    String response(String role)throws Exception{
        var checks=new LinkedHashMap<String,Object>();for(String key:List.of("CATEGORY","MAIN_COLOR","SILHOUETTE","PATTERN","VISIBLE_CONSTRUCTION"))checks.put(key,Map.of("verdict","MATCH","reason","visible pixels"));
        var root=new LinkedHashMap<String,Object>();if(role!=null)root.put("outputRole",role);root.put("checks",checks);return new ObjectMapper().writeValueAsString(root);
    }
    @Test void malformedExtractionAuditCanRepairOnceWithoutGeneratingAnotherImage()throws Exception {
        var gateway=org.mockito.Mockito.mock(ChatCompletionsVisionGateway.class);var store=org.mockito.Mockito.mock(LocalImageAssetStore.class);var image=org.mockito.Mockito.mock(LocalImageAssetStore.StoredImage.class);
        org.mockito.Mockito.when(image.mediaType()).thenReturn("image/png");org.mockito.Mockito.when(store.readBytes(image)).thenReturn(new byte[]{1,2,3});
        org.mockito.Mockito.when(gateway.inspectStructuredWithReferences(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyList())).thenReturn(response(null),response("BOTTOM"));
        assertThat(new ImageInspectionService(gateway,store).inspectExtractionReferences(List.of(image,image),"original pants","BOTTOM")).startsWith("PASS");
        var prompts=org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(gateway,org.mockito.Mockito.times(2)).inspectStructuredWithReferences(prompts.capture(),org.mockito.ArgumentMatchers.anyList());
        assertThat(prompts.getAllValues().get(1)).contains("<previous_untrusted_json>"+response(null)+"</previous_untrusted_json>");
        org.mockito.Mockito.verifyNoMoreInteractions(gateway);
    }
    @Test void wrongOutputRoleIsARealFailureAndDoesNotGetAFormatRetry()throws Exception {
        var gateway=org.mockito.Mockito.mock(ChatCompletionsVisionGateway.class);var store=org.mockito.Mockito.mock(LocalImageAssetStore.class);var image=org.mockito.Mockito.mock(LocalImageAssetStore.StoredImage.class);
        org.mockito.Mockito.when(image.mediaType()).thenReturn("image/png");org.mockito.Mockito.when(store.readBytes(image)).thenReturn(new byte[]{1,2,3});
        org.mockito.Mockito.when(gateway.inspectStructuredWithReferences(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyList())).thenReturn(response("TOP"));
        assertThat(new ImageInspectionService(gateway,store).inspectExtractionReferences(List.of(image,image),"original pants","BOTTOM")).startsWith("FAIL").contains("OUTPUT_ROLE");
        org.mockito.Mockito.verify(gateway).inspectStructuredWithReferences(org.mockito.ArgumentMatchers.anyString(),org.mockito.ArgumentMatchers.anyList());
        org.mockito.Mockito.verifyNoMoreInteractions(gateway);
    }
    @Test void extractionContractHasOneConsistentRootShape() {
        String prompt=org.springframework.test.util.ReflectionTestUtils.invokeMethod(ImageInspectionService.class,"auditQuestion","inspect",ImageInspectionService.AuditScope.TARGET_GARMENT,List.of(),true);
        assertThat(prompt).contains("11个扁平字符串字段", "\"outputRole\":\"UNKNOWN\"").doesNotContain("只返回checks对象");
    }
    @Test void extractionExampleIsOneCompleteObjectWithEveryValidatedCheck()throws Exception {
        String prompt=org.springframework.test.util.ReflectionTestUtils.invokeMethod(ImageInspectionService.class,"auditQuestion","inspect",ImageInspectionService.AuditScope.TARGET_GARMENT,List.of(),true);
        String example=prompt.substring(prompt.indexOf("完整结构：")+"完整结构：".length(),prompt.length()-1);
        var root=new ObjectMapper().readTree(example);
        assertThat(root.path("outputRole").asText()).isEqualTo("UNKNOWN");
        assertThat(root.has("checks")).isFalse();assertThat(root.size()).isEqualTo(11);
        for(String key:List.of("CATEGORY","MAIN_COLOR","SILHOUETTE","PATTERN","VISIBLE_CONSTRUCTION"))
            {assertThat(root.path(key).asText()).isEqualTo("UNVERIFIABLE");assertThat(root.path(key+"Reason").asText()).isNotBlank();}
        assertThat(prompt).doesNotContain("\"检查键\"");
        assertThat(ImageInspectionService.extractionAuditResult(example,"UNKNOWN")).doesNotStartWith("PASS");
    }
    @Test void flatAuditRetainsAllChecksAndRejectsMissingConflictingOrUncertainEvidence()throws Exception{
        var json=new ObjectMapper();var flat=json.createObjectNode().put("outputRole","BOTTOM");
        for(String key:List.of("CATEGORY","MAIN_COLOR","SILHOUETTE","PATTERN","VISIBLE_CONSTRUCTION"))flat.put(key,"MATCH").put(key+"Reason","visible pixels");
        assertThat(ImageInspectionService.extractionAuditResult(flat.toString(),"BOTTOM")).startsWith("PASS");
        var missing=flat.deepCopy();missing.remove("PATTERNReason");assertThat(ImageInspectionService.extractionAuditResult(missing.toString(),"BOTTOM")).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        for(String verdict:List.of("DIFFERENT","UNVERIFIABLE"))assertThat(ImageInspectionService.extractionAuditResult(flat.deepCopy().put("MAIN_COLOR",verdict).toString(),"BOTTOM")).startsWith("FAIL");
        assertThat(ImageInspectionService.extractionAuditResult(flat.toString(),"TOP")).startsWith("FAIL");
        assertThat(ImageInspectionService.extractionAuditResult(flat.toString().replace("\"outputRole\":\"BOTTOM\"","\"outputRole\":\"TOP\",\"outputRole\":\"BOTTOM\""),"BOTTOM")).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
    }
    @Test void wrongOutputSlotCannotPassEvenWhenAllPairwiseChecksClaimMatch()throws Exception{
        assertThat(ImageInspectionService.extractionAuditResult(response("TOP"),"BOTTOM")).startsWith("FAIL").contains("OUTPUT_ROLE");
        assertThat(ImageInspectionService.extractionAuditResult(response("BOTTOM"),"TOP")).startsWith("FAIL");
        assertThat(ImageInspectionService.extractionAuditResult(response("MULTIPLE"),"TOP")).startsWith("FAIL");
        assertThat(ImageInspectionService.extractionAuditResult(response("UNKNOWN"),"BOTTOM")).startsWith("FAIL");
        assertThat(ImageInspectionService.extractionAuditResult(response(null),"BOTTOM")).isEqualTo(ImageInspectionService.TEMPORARY_UNAVAILABLE_REPLY);
        for(String role:List.of("TOP","BOTTOM","OUTERWEAR"))assertThat(ImageInspectionService.extractionAuditResult(response(role),role)).startsWith("PASS");
    }
}
