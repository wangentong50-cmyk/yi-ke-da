package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.config.AiProperties;
import com.openai.client.OpenAIClient;
import org.junit.jupiter.api.Test;

class AiImageGenerationServiceRoutingTest {

    @Test
    void routesTextToImageToDashScopeWithoutUsingKittyClient() {
        OpenAIClient kittyClient = mock(OpenAIClient.class);
        AsyncImageEditGateway kittyEditGateway = mock(AsyncImageEditGateway.class);
        DashScopeImageGenerationGateway dashScopeGateway = mock(DashScopeImageGenerationGateway.class);
        AiProperties properties = new AiProperties();
        properties.setImageProvider("dashscope");
        properties.setDashscopeImageModel("wanx2.1-t2i-turbo");
        when(dashScopeGateway.generate("夏日通勤概念图"))
                .thenReturn(DashScopeImageGenerationGateway.Result.image(new byte[] {7, 8, 9}));

        AiImageGenerationService.Result result = new AiImageGenerationService(
                kittyClient, properties, kittyEditGateway, dashScopeGateway)
                .generate("routing-user", "夏日通勤概念图");

        assertThat(result.hasImage()).isTrue();
        assertThat(result.imageBytes()).containsExactly(7, 8, 9);
        verify(dashScopeGateway).generate("夏日通勤概念图");
        verifyNoInteractions(kittyClient, kittyEditGateway);
    }
}
