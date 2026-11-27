package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class PendingVisualEditContextTest {
    @Test
    void restoresOnlyTheUnfinishedEditExchangeForADeicticImageFollowUp() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage(ConversationMessage.Role.USER, "把这件上衣换到默认模特身上"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "你指的是哪件上衣？"),
                new ConversationMessage(ConversationMessage.Role.USER, "嗯嗯，指的上面的长袖"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "好，请发一下那件长袖的图片。"));

        var continuation = PendingVisualEditContext.find("这个", history, true);

        assertThat(continuation.history()).containsExactlyElementsOf(history);
        assertThat(continuation.modelContext())
                .contains("内部待续接视觉换装", "把这件上衣换到默认模特身上", "那件长袖");
    }

    @Test
    void doesNotResumeOldEditForAnUnrelatedImageRequestOrUnrelatedLatestTurn() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage(ConversationMessage.Role.USER, "把这件上衣换到默认模特身上"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "请发一下要换上的上衣图片。"));

        assertThat(PendingVisualEditContext.find("请描述这张图片", history, true).modelContext()).isEmpty();
        assertThat(PendingVisualEditContext.find("这个", history, false).modelContext()).isEmpty();

        List<ConversationMessage> interruptedHistory = List.of(
                history.get(0),
                history.get(1),
                new ConversationMessage(ConversationMessage.Role.USER, "另外帮我看看天气"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "今天有小雨"));
        assertThat(PendingVisualEditContext.find("这个", interruptedHistory, true).modelContext()).isEmpty();
    }

    @Test
    void recognizesGarmentReferenceButNotGenericImageDescriptionAsContinuation() {
        assertThat(PendingVisualEditContext.isShortVisualReference("嗯嗯，指的上面的长袖")).isTrue();
        assertThat(PendingVisualEditContext.isShortVisualReference("请描述这张图片")).isFalse();
    }

    @Test
    void resumesTheActualDefaultModelTopExchangeAfterTheUserSendsTheReferencedGarment() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage(ConversationMessage.Role.USER,
                        "给当前启用的默认模特换上衣，其他保持不变。"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT,
                        "你想把默认模特的上衣换成哪一件？可以告诉我具体款式或颜色，我帮你从衣橱里找出来替换。"),
                new ConversationMessage(ConversationMessage.Role.USER,
                        "不是的，是刚才我发你的那个上衣"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT,
                        "你说的“刚才发你的那个上衣”，我这边没法确定具体指哪一件。麻烦你说一下是哪个，"
                                + "比如白色条纹短袖T恤、白色字母印花T恤，或者描述一下颜色和款式，"
                                + "我帮你换到默认模特身上。"),
                new ConversationMessage(ConversationMessage.Role.USER, "这个\n[本轮附带了 1 张图片]"));

        var continuation = PendingVisualEditContext.find("这个", history, true);

        assertThat(continuation.history()).containsExactlyElementsOf(history.subList(0, 4));
        assertThat(continuation.modelContext()).contains(
                "默认模特换上衣", "刚才我发你的那个上衣", "描述一下颜色和款式");
    }

    @Test
    void ignoresCurrentPendingUserRowWhenReadingPersistentHistory() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage(ConversationMessage.Role.USER, "把这件上衣换到默认模特身上"),
                new ConversationMessage(ConversationMessage.Role.ASSISTANT, "请发一下要换上的上衣图片。"),
                new ConversationMessage(ConversationMessage.Role.USER, "这个\n[本轮附带了 1 张图片]"));

        var continuation = PendingVisualEditContext.find("这个", history, true);

        assertThat(continuation.history()).containsExactly(history.get(0), history.get(1));
    }
}
