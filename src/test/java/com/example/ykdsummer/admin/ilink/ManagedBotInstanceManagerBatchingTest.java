package com.example.ykdsummer.admin.ilink;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.morningwn.protocol.FileItem;
import io.github.morningwn.protocol.ImageItem;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.ProtocolValues;
import io.github.morningwn.protocol.TextItem;
import io.github.morningwn.protocol.VideoItem;
import io.github.morningwn.protocol.VoiceItem;
import java.util.List;
import org.junit.jupiter.api.Test;

class ManagedBotInstanceManagerBatchingTest {

    @Test
    void batchesTextImageVideoVoiceAndFileMessages() {
        assertThat(List.of(text("补充要求"), image(), video(), voice(), file()))
                .allMatch(item -> ManagedBotInstanceManager.isBatchableMessage(List.of(item)));
        assertThat(ManagedBotInstanceManager.isBatchableMessage(
                List.of(image(), text("保存到衣柜")))).isTrue();
    }

    @Test
    void keepsFixedCommandsAndUnknownItemsOutsideBusinessBatches() {
        assertThat(ManagedBotInstanceManager.isBatchableMessage(List.of(text("帮助")))).isFalse();
        assertThat(ManagedBotInstanceManager.isBatchableMessage(List.of(text("状态")))).isFalse();
        assertThat(ManagedBotInstanceManager.isBatchableMessage(List.of(text("清空")))).isFalse();
        assertThat(ManagedBotInstanceManager.isBatchableMessage(List.of(
                new MessageItem(999, null, null, true, null, null, null, null, null, null, null)))).isFalse();
    }

    private static MessageItem text(String value) {
        return new MessageItem(ProtocolValues.ITEM_TYPE_TEXT, null, null, true, null, null,
                new TextItem(value), null, null, null, null);
    }

    private static MessageItem image() {
        return new MessageItem(ProtocolValues.ITEM_TYPE_IMAGE, null, null, true, null, null, null,
                new ImageItem(null, null, null, null, null, null, null, null, null), null, null, null);
    }

    private static MessageItem video() {
        return new MessageItem(ProtocolValues.ITEM_TYPE_VIDEO, null, null, true, null, null, null, null, null, null,
                new VideoItem(null, null, null, null, null, null, null, null));
    }

    private static MessageItem voice() {
        return new MessageItem(ProtocolValues.ITEM_TYPE_VOICE, null, null, true, null, null, null, null,
                new VoiceItem(null, null, null, null, null, null), null, null);
    }

    private static MessageItem file() {
        return new MessageItem(ProtocolValues.ITEM_TYPE_FILE, null, null, true, null, null, null, null, null,
                new FileItem(null, "look.txt", null, null), null);
    }
}
