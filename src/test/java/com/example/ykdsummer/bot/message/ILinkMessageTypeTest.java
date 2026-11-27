package com.example.ykdsummer.bot.message;

import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.ImageItem;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.TextItem;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ILinkMessageTypeTest {

    @Test
    void mapsAllKnownSdkItemTypes() {
        assertEquals(ILinkMessageType.TEXT, ILinkMessageType.from(ProtocolValues.ITEM_TYPE_TEXT));
        assertEquals(ILinkMessageType.IMAGE, ILinkMessageType.from(ProtocolValues.ITEM_TYPE_IMAGE));
        assertEquals(ILinkMessageType.VOICE, ILinkMessageType.from(ProtocolValues.ITEM_TYPE_VOICE));
        assertEquals(ILinkMessageType.FILE, ILinkMessageType.from(ProtocolValues.ITEM_TYPE_FILE));
        assertEquals(ILinkMessageType.VIDEO, ILinkMessageType.from(ProtocolValues.ITEM_TYPE_VIDEO));
    }

    @Test
    void mapsMissingOrFutureTypesToUnknown() {
        assertEquals(ILinkMessageType.UNKNOWN, ILinkMessageType.from(null));
        assertEquals(ILinkMessageType.UNKNOWN, ILinkMessageType.from(999));
    }

    @Test
    void infersAnImageFromThePopulatedUnionFieldWhenTheNestedTypeIsMissing() {
        MessageItem item = new MessageItem(
                null, null, null, true, "quoted-image", null, null,
                new ImageItem(null, null, null, null, null, null, null, null, null),
                null, null, null);

        assertEquals(ILinkMessageType.IMAGE, ILinkMessageType.fromItem(item));
    }

    @Test
    void concreteImageFieldOverridesAMisstatedTextDiscriminatorInAQuote() {
        MessageItem item = new MessageItem(
                ProtocolValues.ITEM_TYPE_TEXT, null, null, true, "quoted-image", null,
                new TextItem("图片引用摘要"),
                new ImageItem(null, null, null, null, null, null, null, null, null),
                null, null, null);

        assertEquals(ILinkMessageType.IMAGE, ILinkMessageType.fromItem(item));
    }
}
