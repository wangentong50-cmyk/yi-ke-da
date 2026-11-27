package com.example.ykdsummer.bot.message;

import io.github.morningwn.protocol.ImageItem;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.RefMessage;
import io.github.morningwn.protocol.TextItem;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ILinkQuotedMessageExtractorTest {

    @Test
    void extractsNestedImageAndKeepsTheUserTextAsThePrompt() {
        MessageItem referenced = imageMessage("image-vest");
        MessageItem incoming = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "message-1",
                new RefMessage("牛仔马甲", referenced), new TextItem("给它搭配下装"),
                null, null, null, null
        );

        var quoted = ILinkQuotedMessageExtractor.extract(List.of(incoming));

        assertThat(quoted).hasSize(1);
        assertThat(quoted.getFirst().title()).isEqualTo("牛仔马甲");
        assertThat(quoted.getFirst().referencedMessageId()).isEqualTo("image-vest");
        assertThat(quoted.getFirst().type()).isEqualTo(ILinkMessageType.IMAGE);
        assertThat(ILinkQuotedMessageExtractor.hasReferencedImage(List.of(incoming))).isTrue();
        assertThat(ILinkQuotedMessageExtractor.allImageItems(List.of(incoming)))
                .containsExactly(referenced.imageItem());
    }

    @Test
    void doesNotFollowMoreThanTheConfiguredQuoteDepth() {
        MessageItem thirdLevel = imageMessage("image-too-deep");
        MessageItem secondLevel = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "quote-2",
                new RefMessage("二级", thirdLevel), new TextItem("二级引用"),
                null, null, null, null
        );
        MessageItem firstLevel = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "quote-1",
                new RefMessage("一级", secondLevel), new TextItem("一级引用"),
                null, null, null, null
        );

        assertThat(ILinkQuotedMessageExtractor.extract(List.of(firstLevel)))
                .hasSize(2)
                .extracting(ILinkQuotedMessageExtractor.QuotedMessage::depth)
                .containsExactly(1, 2);
    }

    @Test
    void keepsAQuotedImageWhenILinkOmitsItsNestedTypeDiscriminator() {
        ImageItem image = new ImageItem(null, null, null, null, null, null, null, null, null);
        MessageItem referenced = new MessageItem(
                null, null, null, true, "image-without-type", null, null, image,
                null, null, null);
        MessageItem incoming = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "message-2",
                new RefMessage("衣柜右上裤子", referenced), new TextItem("给它找外部上衣"),
                null, null, null, null);

        assertThat(ILinkQuotedMessageExtractor.hasReferencedItem(List.of(incoming))).isTrue();
        assertThat(ILinkQuotedMessageExtractor.hasReferencedImage(List.of(incoming))).isTrue();
        assertThat(ILinkQuotedMessageExtractor.allImageItems(List.of(incoming))).containsExactly(image);
        assertThat(ILinkQuotedMessageExtractor.extract(List.of(incoming)).getFirst().type())
                .isEqualTo(ILinkMessageType.IMAGE);
    }

    private static MessageItem imageMessage(String msgId) {
        ImageItem image = new ImageItem(null, null, null, null, null, null, null, null, null);
        return new MessageItem(
                ProtocolValues.ITEM_TYPE_IMAGE, null, null, true, msgId,
                null, null, image, null, null, null
        );
    }
}
