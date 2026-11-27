package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.ImageInspectionService;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FashionPersonFramingPolicyTest {
    final ImageInspectionService inspection=mock(ImageInspectionService.class);
    final ObjectMapper json=new ObjectMapper();
    final FashionPersonTemplateAnalyzer analyzer=new FashionPersonTemplateAnalyzer(inspection,json);

    String evidence(String status,String issue) throws Exception {
        var node=json.createObjectNode();node.put("status",status);node.put("confidence",.91);
        node.put("summary","单人全身清楚");node.put("retakeGuidance","请正面拍摄，并在脚下保留地面");
        var issues=node.putArray("blockingIssues");if(!issue.isEmpty())issues.add(issue);
        var frame=node.putObject("framing");frame.put("singlePerson",true);frame.put("headInFrame",true);
        frame.put("feetInFrame",true);frame.put("clothingPlacementClear",true);
        return json.writeValueAsString(node);
    }

    @ParameterizedTest @ValueSource(strings={"","SIDE_VIEW","NOT_FRONTAL","FACE_PROFILE","NO_GROUND_MARGIN"})
    void clearFullBodyEvidenceCannotBeOverruledByFacingOrMarginPreferences(String issue) throws Exception {
        var result=analyzer.parse(evidence("RETAKE_REQUIRED",issue));
        assertThat(result.ready()).isTrue();assertThat(result.retakeGuidance()).isEmpty();
    }

    @ParameterizedTest @ValueSource(strings={"正面全身","侧身全身","四分之三侧身","鞋底贴近画面边缘","一只脚自然被另一条腿遮住","宽松衣服并背包","戴帽子和眼镜"})
    void clearFullBodyViewsAndNormalPosesAreAccepted(String summary) throws Exception {
        var node=json.readTree(evidence("READY",""));((com.fasterxml.jackson.databind.node.ObjectNode)node).put("summary",summary);
        var result=analyzer.parse(json.writeValueAsString(node));assertThat(result.ready()).isTrue();assertThat(result.retakeGuidance()).isEmpty();
    }

    @ParameterizedTest @CsvSource({"NO_PERSON,人物","MULTIPLE_PEOPLE,人物","BODY_CROPPED,从头到脚","SEVERE_BLUR_OR_DARKNESS,光线","MAJOR_OCCLUSION,遮挡"})
    void actualBlockingEvidenceStillRequiresAUsefulRetake(String issue,String expected) throws Exception {
        var result=analyzer.parse(evidence("READY",issue));
        assertThat(result.status()).isEqualTo(FashionPersonTemplateStatus.RETAKE_REQUIRED);
        assertThat(result.retakeGuidance()).contains(expected).doesNotContain("正面","正脸","地面","留白");
    }

    @ParameterizedTest @CsvSource({"singlePerson,人物","headInFrame,从头到脚","feetInFrame,从头到脚","clothingPlacementClear,遮挡"})
    void visibleFramingDefectsOverrideAnIncorrectReadyStatus(String field,String expected) throws Exception {
        var node=json.readTree(evidence("READY",""));((com.fasterxml.jackson.databind.node.ObjectNode)node.path("framing")).put(field,false);
        var result=analyzer.parse(json.writeValueAsString(node));assertThat(result.ready()).isFalse();assertThat(result.retakeGuidance()).contains(expected);
    }

    @ParameterizedTest @ValueSource(strings={"not json","null","{}","{\"status\":\"UNKNOWN\",\"confidence\":.9}","{\"status\":\"READY\",\"confidence\":0.2}","{\"status\":\"READY\",\"confidence\":null}"})
    void failedOrUncertainInspectionIsNotMisreportedAsAPhotoDefect(String raw) {
        assertThatThrownBy(()->analyzer.parse(raw)).isInstanceOf(IllegalStateException.class).hasMessageContaining("检查暂时没完成");
    }

    @Test void rejectsAnUnexplainedRetakeWithoutPositiveFramingEvidence() {
        assertThatThrownBy(()->analyzer.parse("{\"status\":\"RETAKE_REQUIRED\",\"confidence\":0.9,\"blockingIssues\":[],\"framing\":{}}"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test void remainsCompatibleWithAClearReadyResponseWithoutOptionalNewEvidence() {
        assertThat(analyzer.parse("{\"status\":\"READY\",\"confidence\":0.9,\"summary\":\"单人侧身全身清楚\"}").ready()).isTrue();
        assertThat(analyzer.parse("{\"status\":\"READY\",\"confidence\":0.9,\"blockingIssues\":[]}").ready()).isTrue();
    }

    @Test void aRealFramingCallRequestsTheFullImageWithoutAddingAFrontFacingOrGroundMarginGate() throws Exception {
        when(inspection.inspectFraming(any(),anyString())).thenReturn(evidence("READY","SIDE_VIEW"));
        var photo=new StoredImage("fixture",1,Path.of("fixture.jpg"),"",null,Instant.now(),"image/jpeg","uploaded","");
        assertThat(analyzer.analyze(photo).ready()).isTrue();
        var prompt=ArgumentCaptor.forClass(String.class);verify(inspection,times(1)).inspectFraming(eq(photo),prompt.capture());
        assertThat(prompt.getValue()).contains("side/profile views are equally acceptable","frontal face is NOT required","Extra ground","are NOT required")
                .doesNotContain("a visible frontal or near-frontal face","no visible face","a back-only view");
    }

    @Test void mainChatInstructionsUseTheSameRelaxedPoseRule() {
        assertThat(com.example.ykdsummer.ai.config.AiProperties.DEFAULT_SYSTEM_PROMPT)
                .contains("侧身也可用，不要求正脸或脚下留白").doesNotContain("只要能看清正脸");
    }

    @Test void suspectedFootCropIsRecheckedOnTheSamePhotoBeforeRequestingAnotherUpload() throws Exception {
        var photo=new StoredImage("boundary",1,Path.of("fixture.webp"),"",null,Instant.now(),"image/webp","uploaded","");
        when(inspection.inspectFraming(eq(photo),anyString())).thenReturn(evidence("RETAKE_REQUIRED","BODY_CROPPED"));
        when(inspection.inspectFramingBoundary(eq(photo),anyString())).thenReturn(evidence("READY",""));
        assertThat(analyzer.analyze(photo).ready()).isTrue();
        verify(inspection).inspectFramingBoundary(eq(photo),contains("Slight clipping of a shoe sole/tip"));
    }
    @Test void verifiedCropStillRequiresRetakeAndIsNeverConvertedToReady() throws Exception {
        var photo=new StoredImage("crop",1,Path.of("fixture.png"),"",null,Instant.now(),"image/png","uploaded","");
        when(inspection.inspectFraming(eq(photo),anyString())).thenReturn(evidence("RETAKE_REQUIRED","BODY_CROPPED"));
        when(inspection.inspectFramingBoundary(eq(photo),anyString())).thenReturn(evidence("RETAKE_REQUIRED","BODY_CROPPED"));
        assertThat(analyzer.analyze(photo).ready()).isFalse();
    }
    @Test void missingPersonCannotBeOverruledByBoundaryRecheck() throws Exception {
        var photo=new StoredImage("empty",1,Path.of("fixture.png"),"",null,Instant.now(),"image/png","uploaded","");
        when(inspection.inspectFraming(eq(photo),anyString())).thenReturn(evidence("RETAKE_REQUIRED","NO_PERSON"));
        assertThat(analyzer.analyze(photo).ready()).isFalse();verify(inspection,never()).inspectFramingBoundary(any(),anyString());
    }

    @ParameterizedTest @ValueSource(strings={"singlePerson","headInFrame","feetInFrame","clothingPlacementClear"})
    void malformedFramingEvidenceCannotSilentlyBecomeAReadyPhoto(String field) throws Exception {
        var node=json.readTree(evidence("READY",""));((com.fasterxml.jackson.databind.node.ObjectNode)node.path("framing")).put(field,"false");
        assertThatThrownBy(()->analyzer.parse(json.writeValueAsString(node))).isInstanceOf(IllegalStateException.class);
    }
}
