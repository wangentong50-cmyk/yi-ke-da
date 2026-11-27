package com.example.ykdsummer.fashion.application;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Short-lived per-user gate for a quoted image whose garment identity is not yet unique.
 *
 * <p>A quoted message must never fall back to an older garment anchor. The model may
 * resolve a contact-sheet position with {@code select_wardrobe_preview_item}; that tool
 * clears this gate after it has established a real wardrobe identity.</p>
 */
@Component
public class FashionQuoteReferenceStore {
    private final Cache<String, PendingQuote> pending = Caffeine.newBuilder()
            .maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(30))
            .build();

    public void markPending(String userId, String referencedMessageId, String reason) {
        String key = safe(userId);
        if (key.isBlank()) return;
        pending.put(key, new PendingQuote(safe(referencedMessageId), safe(reason)));
    }

    public void clear(String userId) {
        String key = safe(userId);
        if (!key.isBlank()) pending.invalidate(key);
    }

    public boolean isBlocked(String userId) {
        return pending.getIfPresent(safe(userId)) != null;
    }

    public String contextFor(String userId) {
        PendingQuote value = pending.getIfPresent(safe(userId));
        if (value == null) return "";
        boolean mediaMissing = value.reason().contains("没有携带可下载的 imageItem");
        String opening = mediaMissing
                ? "[内部引用身份门禁：微信这次只提供了引用消息编号，没有提供被引用图片媒体"
                : "[内部引用身份门禁：当前用户刚引用了一张尚未唯一绑定到具体服装的图片";
        return opening
                + (value.referencedMessageId().isBlank() ? "" : "，引用消息=" + value.referencedMessageId())
                + "。原因=" + value.reason() + "。不得使用旧的衣服锚点，不得调用跨来源搭配或按旧 ID 推荐；"
                + (mediaMissing
                ? "微信没有传来图片内容。若当前存在已发送候选会话且用户明确选择序号，"
                        + "调用 select_temporary_garment_candidate 锁定该序号；否则请用户重新发送单品图。"
                        + "在选择成功前不得使用旧锚点。][/内部引用身份门禁]"
                : "若用户说了衣橱联系表位置，先调用 select_wardrobe_preview_item 锁定该位置；"
                        + "否则只向用户追问一个必要的位置或请用户重新发送单品图][/内部引用身份门禁]");
    }

    public String userMessage(String userId) {
        PendingQuote value = pending.getIfPresent(safe(userId));
        if (value != null && value.reason().contains("没有携带可下载的 imageItem")) {
            return "这次微信引用只传来了消息编号，没有把被引用图片内容传给机器人，"
                    + "所以无法确认它对应哪件衣服。请直接重新发送那张衣服单品图；重新引用同一条消息仍可能只有编号。";
        }
        return "我收到你引用的图片了，但还没有把它唯一锁定到具体单品。"
                + "如果引用的是衣橱拼图，直接告诉我位置（例如“右上”）；否则请重新发送那件衣服的单品图。";
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').replace('\n', ' ').strip();
    }

    private record PendingQuote(String referencedMessageId, String reason) { }
}
