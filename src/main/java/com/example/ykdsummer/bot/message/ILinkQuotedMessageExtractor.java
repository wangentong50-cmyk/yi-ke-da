package com.example.ykdsummer.bot.message;

import io.github.morningwn.protocol.ImageItem;
import io.github.morningwn.protocol.MessageItem;
import io.github.morningwn.protocol.RefMessage;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads the quoted item carried by iLink's {@code MessageItem.refMsg()} field.
 *
 * <p>A WeChat quote is usually delivered as a top-level text item whose nested
 * {@code RefMessage.messageItem()} is the image the user selected.  Keeping this
 * traversal in one place prevents the reply router, media downloader and future
 * fashion identity resolver from implementing different interpretations.</p>
 */
public final class ILinkQuotedMessageExtractor {

    /** Do not follow unbounded protocol data supplied by a remote peer. */
    public static final int MAX_QUOTE_DEPTH = 2;

    private ILinkQuotedMessageExtractor() {
    }

    /**
     * Extracts referenced items, excluding ordinary top-level message items.
     */
    public static List<QuotedMessage> extract(List<MessageItem> items) {
        List<QuotedMessage> result = new ArrayList<>();
        if (items == null) {
            return List.of();
        }
        for (MessageItem item : items) {
            collect(item, 1, result);
        }
        return List.copyOf(result);
    }

    /**
     * Returns direct images and images nested inside quote references.
     */
    public static List<ImageItem> allImageItems(List<MessageItem> items) {
        List<ImageItem> result = new ArrayList<>();
        if (items == null) {
            return List.of();
        }
        for (MessageItem item : items) {
            addDirectImage(item, result);
        }
        for (QuotedMessage quoted : extract(items)) {
            if (quoted.type() == ILinkMessageType.IMAGE && quoted.messageItem().imageItem() != null) {
                result.add(quoted.messageItem().imageItem());
            }
        }
        return List.copyOf(result);
    }

    public static boolean hasReferencedImage(List<MessageItem> items) {
        return extract(items).stream().anyMatch(quoted -> quoted.type() == ILinkMessageType.IMAGE
                && quoted.messageItem().imageItem() != null);
    }

    /** True when iLink carried a quote, even if the nested media discriminator is malformed. */
    public static boolean hasReferencedItem(List<MessageItem> items) {
        return !extract(items).isEmpty();
    }

    private static void collect(MessageItem owner, int depth, List<QuotedMessage> result) {
        if (owner == null || depth > MAX_QUOTE_DEPTH) {
            return;
        }
        RefMessage ref = owner.refMsg();
        if (ref == null || ref.messageItem() == null) {
            return;
        }
        MessageItem referenced = ref.messageItem();
        result.add(new QuotedMessage(
                ref.title() == null ? "" : ref.title(),
                referenced.msgId(),
                referenced,
                depth
        ));
        collect(referenced, depth + 1, result);
    }

    private static void addDirectImage(MessageItem item, List<ImageItem> result) {
        if (item != null
                && ILinkMessageType.fromItem(item) == ILinkMessageType.IMAGE
                && item.imageItem() != null) {
            result.add(item.imageItem());
        }
    }

    public record QuotedMessage(
            String title,
            String referencedMessageId,
            MessageItem messageItem,
            int depth
    ) {
        public ILinkMessageType type() {
            return ILinkMessageType.fromItem(messageItem);
        }
    }
}
