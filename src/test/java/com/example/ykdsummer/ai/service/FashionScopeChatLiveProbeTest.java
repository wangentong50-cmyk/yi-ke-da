package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** Live Qwen validation of the wardrobe/public/external scope router. */
@EnabledIfEnvironmentVariable(named = "FASHION_CHAT_LIVE_TEST", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=true",
                "app.fashion.reference.enabled=true",
                "app.fashion.reference.import-enabled=false",
                "app.ai.max-agent-rounds=3",
                "app.ai.max-completion-tokens=600",
                "app.ai.reasoning-effort=none"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionScopeChatLiveProbeTest {

    @Autowired
    private SpringAiChatCompletionsGateway gateway;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @Timeout(360)
    void qwenRoutesFashionRequestsToTheDeclaredScope() {
        String userId = jdbc.queryForObject(
                "SELECT external_user_id FROM app_users WHERE id = 23", String.class);
        Logger traceLogger = (Logger) LoggerFactory.getLogger("AI_TRACE");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        traceLogger.addAppender(appender);
        try {
            runCase(userId, new Case(
                    "我衣柜里有没有黑色裤子",
                    Set.of("search_wardrobe", "search_wardrobe_semantic"),
                    false), appender);
            runCase(userId, new Case(
                    "帮我找外面的宽松裤",
                    Set.of("search_fashion_products"),
                    false), appender);
            runCase(userId, new Case(
                    "帮我搭一套衣服",
                    Set.of(),
                    true), appender);
            runCase(userId, new Case(
                    "不要我衣柜里的，找外部候选宽松裤",
                    Set.of("search_fashion_products"),
                    false), appender);
            runCase(userId, new Case(
                    "给我看公共搭配参考里的灰色T恤搭配",
                    Set.of("search_fashion_references"),
                    false), appender);
        } finally {
            traceLogger.detachAppender(appender);
            appender.stop();
        }
    }

    private void runCase(String userId, Case testCase, ListAppender<ILoggingEvent> appender) {
        int before = appender.list.size();
        LlmGateway.ModelReply reply = gateway.generate(userId, List.of(), testCase.prompt());
        assertThat(reply.text()).as("Qwen reply for %s", testCase.prompt()).isNotBlank();

        List<String> traceLines = appender.list.subList(before, appender.list.size()).stream()
                .map(ILoggingEvent::getFormattedMessage)
                .filter(value -> value.contains("[工具开始]"))
                .toList();
        String tools = traceLines.stream()
                .map(FashionScopeChatLiveProbeTest::toolName)
                .filter(value -> !value.isBlank())
                .collect(Collectors.joining(", "));
        String replyPreview = reply.text().replaceAll("\\s+", " ");
        if (replyPreview.length() > 240) replyPreview = replyPreview.substring(0, 240) + "...";
        System.err.printf("[fashion-chat-scope] prompt=%s tools=%s reply=%s%n",
                testCase.prompt(), tools.isBlank() ? "-" : tools, replyPreview);

        if (!testCase.expectedTools().isEmpty()) {
            assertThat(traceLines).as("expected one of %s for %s", testCase.expectedTools(), testCase.prompt())
                    .anyMatch(line -> testCase.expectedTools().stream()
                            .anyMatch(expected -> line.contains("tool=" + expected)));
        }
        if (testCase.expectedTools().contains("search_fashion_products")) {
            assertThat(reply.text()).doesNotContain("¥", "价格：", "库存：", "链接：");
        }
        if (testCase.mustClarify()) {
            assertThat(reply.text()).containsAnyOf("衣柜", "衣橱").containsAnyOf("外部", "来源");
            assertThat(traceLines).noneMatch(line -> line.contains("tool=search_wardrobe")
                    || line.contains("tool=search_wardrobe_semantic")
                    || line.contains("tool=search_fashion_products")
                    || line.contains("tool=search_fashion_references"));
        }
    }

    private static String toolName(String line) {
        int start = line.indexOf("tool=");
        if (start < 0) return "";
        int end = line.indexOf(' ', start + 5);
        return end < 0 ? line.substring(start + 5) : line.substring(start + 5, end);
    }

    private record Case(String prompt, Set<String> expectedTools, boolean mustClarify) { }
}
