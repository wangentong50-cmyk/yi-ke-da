package com.example.ykdsummer.bot.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.bot.config.ILinkProperties;
import com.example.ykdsummer.bot.config.VideoProcessingProperties;
import com.example.ykdsummer.bot.runtime.ILinkDeliveryAudit;
import com.example.ykdsummer.bot.runtime.ILinkRuntimeState;
import com.example.ykdsummer.bot.session.ILinkSessionStore;
import com.example.ykdsummer.bot.video.ILinkVideoDownloader;
import com.example.ykdsummer.persistence.JdbcILinkInboxDispatcher;
import com.example.ykdsummer.persistence.JdbcILinkInboxStore;
import com.example.ykdsummer.persistence.JdbcILinkOutboxService;
import io.github.morningwn.client.ILinkBot;
import io.github.morningwn.exception.ILinkProtocolException;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.WeixinMessage;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

class ILinkBotServiceDurableOutboxTest {

    @Test
    void persistsReplyBeforeSendingAndFinalizesItsPart() {
        Fixture fixture = fixture(false);
        try {
            String outcome = ReflectionTestUtils.invokeMethod(fixture.service(), "processDurableInbox", fixture.claimed());

            assertThat(outcome).isEqualTo("ACCEPTED");
            verify(fixture.outbox()).persistReply(eq(44L), eq("user-1"), any(ILinkReply.class), any(Instant.class));
            verify(fixture.outbox()).finish(fixture.part(), "owner-1", "PLATFORM_ACCEPTED", null);
            verify(fixture.bot(), times(1)).replyText(any(WeixinMessage.class), eq("hello"));
        } finally {
            fixture.service().stop();
        }
    }

    @Test
    void marksAmbiguousPlatformFailureUnknownWithoutRetryingThePart() {
        Fixture fixture = fixture(true);
        try {
            String outcome = ReflectionTestUtils.invokeMethod(fixture.service(), "processDurableInbox", fixture.claimed());

            assertThat(outcome).isEqualTo("UNKNOWN");
            verify(fixture.outbox()).finish(fixture.part(), "owner-1", "UNKNOWN", "CDN upload failed");
            verify(fixture.bot(), times(1)).replyText(any(WeixinMessage.class), eq("hello"));
        } finally {
            fixture.service().stop();
        }
    }

    private static Fixture fixture(boolean failSend) {
        ILinkReplyService replies = mock(ILinkReplyService.class);
        ILinkMessageRateLimiter rateLimiter = mock(ILinkMessageRateLimiter.class);
        when(rateLimiter.tryAcquire(anyString(), anyString())).thenReturn(true);
        when(replies.createReply(any(), anyList(), any())).thenReturn(new ILinkReply.Text("hello"));
        JdbcILinkInboxStore inbox = mock(JdbcILinkInboxStore.class);
        when(inbox.extendLease(eq(44L), eq("owner-1"), any(Instant.class))).thenReturn(true);
        JdbcILinkInboxDispatcher dispatcher = mock(JdbcILinkInboxDispatcher.class);
        JdbcILinkOutboxService outbox = mock(JdbcILinkOutboxService.class);
        when(outbox.hasParts(44L)).thenReturn(false);
        when(outbox.claimNext(eq(44L), eq("owner-1"), any(Instant.class), eq("context")))
                .thenReturn(Optional.of(new JdbcILinkOutboxService.Part(
                        "inbox-44-1", 44L, 1, "TEXT", "hello", null, null, 1, "SENDING")),
                        Optional.empty());
        JdbcILinkOutboxService.Part part = new JdbcILinkOutboxService.Part(
                "inbox-44-1", 44L, 1, "TEXT", "hello", null, null, 1, "SENDING");
        when(outbox.finalStatus(44L)).thenReturn(failSend ? "UNKNOWN" : "ACCEPTED");
        when(outbox.finish(any(), anyString(), anyString(), any())).thenReturn(true);

        ILinkBot bot = mock(ILinkBot.class);
        when(bot.isAutoPulling()).thenReturn(true);
        if (failSend) {
            doThrow(new ILinkProtocolException("CDN upload failed", null, null, 500))
                    .when(bot).replyText(any(WeixinMessage.class), eq("hello"));
        }

        ILinkBotService service = new ILinkBotService(new ILinkProperties(), mock(ILinkSessionStore.class),
                new ILinkRuntimeState(), mock(ILinkDeliveryAudit.class), replies, rateLimiter,
                mock(ILinkMediaDownloader.class), mock(ILinkFileDownloader.class),
                mock(ILinkVideoDownloader.class), new VideoProcessingProperties());
        service.configureDurableInbox(inbox, dispatcher);
        service.configureDurableOutbox(outbox);
        ReflectionTestUtils.setField(service, "bot", bot);
        WeixinMessage message = new WeixinMessage(null, 44L, "user-1", "bot", null,
                System.currentTimeMillis(), null, null, null, null, ProtocolValues.MESSAGE_TYPE_USER,
                ProtocolValues.MESSAGE_STATE_FINISH, List.of(), "context");
        return new Fixture(service, bot, outbox,
                new JdbcILinkInboxStore.Claimed(44L, message, 1, "owner-1"), part);
    }

    private record Fixture(ILinkBotService service, ILinkBot bot, JdbcILinkOutboxService outbox,
            JdbcILinkInboxStore.Claimed claimed, JdbcILinkOutboxService.Part part) { }
}
