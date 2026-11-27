package com.example.ykdsummer.ai.tool;

import com.example.ykdsummer.ai.orchestration.*;
import com.example.ykdsummer.ai.service.*;
import com.example.ykdsummer.fashion.application.RecommendationPreferenceContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ImageToolsQuotedPaymentTest {
    @TempDir Path root;
    @ParameterizedTest @ValueSource(strings={"GENERATE","EDIT","MULTI_EDIT","RETRY"})
    void aModelAuthoredPaidPromptCannotReplaceActualCustomerConsent(String operation)throws Exception{
        var provider=mock(AiImageGenerationService.class);var artifacts=new ToolArtifactCollector();artifacts.begin("user");
        var planner=mock(LlmToolRoutePlanner.class);when(planner.proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),anyString())).thenReturn(Optional.of(new ObjectMapper().readTree("{\"allowed\":false,\"evidence\":\"\"}")));
        var tool=new ImageTools(provider,new LocalImageAssetStore(root),artifacts);ReflectionTestUtils.setField(tool,"quotedAuthorizationPlanner",planner);
        var quote=new QuotedImageContext.Image("RESULT_IMAGE","quoted",1,"hash","","old","","user","journey","这条裤子配我自己的上衣，能做到吗？",List.of(),List.of());
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var q=QuotedImageContext.open(quote)){
            String response=switch(operation){case "GENERATE"->tool.generateImage("用户要求生成一张试穿图");case "EDIT"->tool.createImageRevision("quoted","请修改成试穿效果");case "MULTI_EDIT"->tool.createMultiImageRevision("quoted,another","把两张合成试穿");default->tool.retryFailedTask(null);};
            assertThat(response).contains("QUOTED_PAID_ACTION_NOT_AUTHORIZED");assertThat(artifacts.hasArtifacts()).isFalse();
        }
        verifyNoInteractions(provider);
        verify(planner).proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),argThat(data->data.contains("能做到吗")&&!data.contains("用户要求生成一张试穿图")));
    }
    @ParameterizedTest @ValueSource(strings={"SUBSET","REVERSED","FOREIGN"})
    void multiQuoteEditsCannotDropOrReorderTheUserImageNumbersOrUseLatestVersions(String fault)throws Exception{
        var provider=mock(AiImageGenerationService.class);var assets=mock(LocalImageAssetStore.class);var artifacts=new ToolArtifactCollector();artifacts.begin("user");
        var planner=mock(LlmToolRoutePlanner.class);when(planner.proposeGuideJson(eq(JsonOutputContract.QUOTED_PAID_ACTION),anyString(),anyString())).thenReturn(Optional.of(new ObjectMapper().readTree("{\"allowed\":true,\"evidence\":\"合成这4张图片\"}")));
        var tool=new ImageTools(provider,assets,artifacts);ReflectionTestUtils.setField(tool,"quotedAuthorizationPlanner",planner);
        var sources=new ArrayList<QuotedImageContext.Image>();for(int n=0;n<4;n++)sources.add(new QuotedImageContext.Image("RESULT_IMAGE","image-"+n,n+1,"hash","","source-"+n,"","user","journey","合成这4张图片",List.of(),List.of()));
        String ids=switch(fault){case "SUBSET"->"image-0,image-3";case "FOREIGN"->"image-0,image-1,image-2,foreign";default->"image-3,image-2,image-1,image-0";};
        try(var owner=RecommendationPreferenceContext.open("user","journey","request");var q=QuotedImageContext.openAll(sources)){
            String result=tool.createMultiImageRevision(ids,"使用全部引用图片合成");
            if(fault.equals("REVERSED")){assertThat(result).contains("image-0");verify(assets).find("user","image-0",1);verify(assets,never()).latest(anyString(),anyString());}
            else{assertThat(result).contains("QUOTED_IMAGE_MISMATCH");verifyNoInteractions(assets);}
        }
        verifyNoInteractions(provider);
    }
}
