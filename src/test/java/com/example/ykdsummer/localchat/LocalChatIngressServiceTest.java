package com.example.ykdsummer.localchat;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.example.ykdsummer.bot.service.ILinkReplyService;
import org.junit.jupiter.api.Test;

class LocalChatIngressServiceTest {
    @Test
    void startingANewConversationResetsStateWithoutSendingAKeywordTurnToTheAgent() {
        ILinkReplyService replies = mock(ILinkReplyService.class);
        LocalChatIngressService ingress = new LocalChatIngressService(replies);

        ingress.startNewConversation("local-web:guest-1");

        verify(replies).clearLocalConversation("local-web:guest-1");
        verify(replies, never()).createLocalReply("local-web:guest-1", "清空", java.util.List.of());
    }
}
