package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;

class ReturnDirectToolCallbackTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"generate_image","create_image_revision","create_multi_image_revision"})
    void submittedImageToolsAreTerminalRatherThanStartingAnotherModelToolRound(String tool) {
        assertThat(com.example.ykdsummer.ai.orchestration.AgentToolCatalog.find(tool).orElseThrow().routeTerminal()).isTrue();
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"\"红色\" \"蓝色\"","\"红色\"、\"蓝色\""})
    void doesNotTruncateOrdinaryTextThatStartsAndEndsWithQuotes(String text) {
        ToolCallback delegate=mock(ToolCallback.class);when(delegate.call("{}")).thenReturn(text);
        assertThat(new ReturnDirectToolCallback(delegate).call("{}")).isEqualTo(text);
    }

    @Test
    void unwrapsJsonEncodedStringForUserFacingDirectOutput() {
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.call("{}"))
                .thenReturn("\"已生成 1 套真实拼图。\\n请回复第一套。\"");

        String result = new ReturnDirectToolCallback(delegate).call("{}");

        assertThat(result).isEqualTo("已生成 1 套真实拼图。\n请回复第一套。");
    }

    @Test
    void preservesNonStringJsonToolOutput() {
        ToolCallback delegate = mock(ToolCallback.class);
        when(delegate.call("{}"))
                .thenReturn("{\"status\":\"ok\"}");

        String result = new ReturnDirectToolCallback(delegate).call("{}");

        assertThat(result).isEqualTo("{\"status\":\"ok\"}");
    }
}
