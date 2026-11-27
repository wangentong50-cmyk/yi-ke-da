package com.example.ykdsummer.fashion.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.AiTraceLogger;
import com.example.ykdsummer.ai.tool.ToolArtifactCollector;
import com.example.ykdsummer.fashion.application.FashionPersonTemplateService;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplate;
import com.example.ykdsummer.fashion.domain.FashionPersonTemplateStatus;
import com.example.ykdsummer.fashion.domain.PersonTemplateAssessment;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;

class FashionPersonTemplateToolsCallbackTest {

    @Test
    void callbackPassesTheSelectedImageAndVersionToThePersistenceService() {
        FashionPersonTemplateService templates = mock(FashionPersonTemplateService.class);
        ToolArtifactCollector artifacts = new ToolArtifactCollector();
        artifacts.begin("user-template");
        AiTraceLogger trace = AiTraceLogger.disabled();
        FashionPersonTemplate saved = new FashionPersonTemplate(
                "template-1", 1L, "test", 101L, "img_person_1", 2,
                "默认模特", FashionPersonTemplateStatus.READY, "单人全身清晰", "",
                BigDecimal.ONE, true, Instant.now(), Instant.now());
        when(templates.saveFromPhoto("user-template", "img_person_1", 2, "默认模特"))
                .thenReturn(new FashionPersonTemplateService.SaveResult(
                        saved, new PersonTemplateAssessment(
                                FashionPersonTemplateStatus.READY, "单人全身清晰", "", BigDecimal.ONE)));

        FashionPersonTemplateTools tools = new FashionPersonTemplateTools(templates, artifacts, trace);
        String result = callback(tools, "save_person_tryon_template").call(
                "{\"imageAssetId\":\"img_person_1\",\"imageVersion\":2,\"templateName\":\"默认模特\"}");

        assertThat(result).contains("已保存并启用试衣模板", "默认模特");
        verify(templates).saveFromPhoto("user-template", "img_person_1", 2, "默认模特");
        artifacts.finish();
    }

    private static ToolCallback callback(Object tools, String name) {
        return java.util.Arrays.stream(ToolCallbacks.from(tools))
                .filter(value -> value.getToolDefinition().name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
