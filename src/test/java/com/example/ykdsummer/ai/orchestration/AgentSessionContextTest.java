package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AgentSessionContextTest {

    @Test
    void stripsIndentedInternalWorkflowContextBeforeRouting() {
        AgentSessionContext.set("user", "chat", "从我的衣橱找。\n    [内部衣橱流程状态]\n加入衣橱");

        try {
            assertThat(AgentSessionContext.currentRequest()).isEqualTo("从我的衣橱找。");
        } finally {
            AgentSessionContext.clear();
        }
    }

    @Test
    void stripsReadOnlyRecoveryContextBeforeRouting() {
        AgentSessionContext.set("user", "chat", "从我的衣橱找。\n"
                + "[只读恢复上下文]\n记录的下一动作是「加入衣橱」\n[/只读恢复上下文]");

        try {
            assertThat(AgentSessionContext.currentRequest()).isEqualTo("从我的衣橱找。");
        } finally {
            AgentSessionContext.clear();
        }
    }

    @Test
    void keepsTheUnmodifiedUserRequestSeparateFromCompressedRoutingPrompt() {
        AgentSessionContext.set("user", "chat", "已压缩的会话摘要与工作流提示");
        AgentSessionContext.setOriginalUserRequest("我选第一套，但暂时不要生成真人换装图");

        try {
            assertThat(AgentSessionContext.currentRequest()).isEqualTo("已压缩的会话摘要与工作流提示");
            assertThat(AgentSessionContext.originalUserRequest())
                    .isEqualTo("我选第一套，但暂时不要生成真人换装图");
        } finally {
            AgentSessionContext.clear();
        }
    }
}
