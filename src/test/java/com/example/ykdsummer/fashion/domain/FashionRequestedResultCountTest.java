package com.example.ykdsummer.fashion.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import com.example.ykdsummer.ai.orchestration.AgentSessionContext;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FashionRequestedResultCountTest {
    @Test
    void explicitArabicCountOverridesModelLimit() {
        assertThat(FashionRequestedResultCount.cap("给它配1条裤子", 3, 3, 3)).isEqualTo(1);
    }

    @Test
    void replacementWithoutAnExplicitCountKeepsThePreviousPageSize() {
        assertThat(FashionRequestedResultCount.capReplacement(true, 3, 3, 3, 1))
                .isEqualTo(1);
        assertThat(FashionRequestedResultCount.capReplacement(true, 2, 3, 3, 1))
                .isEqualTo(2);
    }

    @Test
    void replaceOneOutfitMeansANewDefaultPageInsteadOfOneResult() {
        assertThat(FashionRequestedResultCount.capReplacement(true, null, 3, 10, 1))
                .isEqualTo(1);
    }

    @Test
    void acceptsExplicitCountsUpToTen() {
        assertThat(FashionRequestedResultCount.cap("给我10套", 3, 3, 10)).isEqualTo(10);
        assertThat(FashionRequestedResultCount.cap("给我十套", 3, 3, 10)).isEqualTo(10);
        assertThat(FashionRequestedResultCount.cap("给我八套", 3, 3, 10)).isEqualTo(8);
        assertThat(FashionRequestedResultCount.cap("给我12套", 12, 3, 10)).isEqualTo(10);
    }

    @Test
    void explicitChineseCountOverridesModelLimit() {
        assertThat(FashionRequestedResultCount.cap("只给我两套", 3, 3, 3)).isEqualTo(2);
    }

    @Test
    void ignoresPersistedWorkflowCountsAppendedAfterTheUserRequest() {
        AgentSessionContext.set("user", "chat", """
                我今天想去约会，帮我搭一套
                [内部最近穿搭推荐：来自 MySQL]
                用户明确选择第1/2/3套时调用工具。
                """);
        try {
            assertThat(FashionRequestedResultCount.cap(
                    AgentSessionContext.currentRequest(), 3, 3, 3)).isEqualTo(1);
        } finally {
            AgentSessionContext.clear();
        }
    }

    @Test
    void absentCountKeepsModelLimit() {
        assertThat(FashionRequestedResultCount.cap("帮我找一些适合约会的", 2, 3, 3)).isEqualTo(2);
    }
}
