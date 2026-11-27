package com.example.ykdsummer.localchat;

import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Component;

/** Short-lived browser-channel completion cursor; image bytes remain in the configured asset store. */
@Component
public class LocalChatEventStore {
    private final LocalChatEventRepository repository;

    public LocalChatEventStore(LocalChatEventRepository repository) {
        this.repository = repository;
    }

    public void completedImage(String userId, String taskId, String assetId, int version, String description) {
        if (!isLocalUser(userId) || assetId == null || assetId.isBlank() || version < 1) return;
        append(userId, "IMAGE", taskId, description, assetId, version);
    }

    public void failed(String userId, String taskId, String reason) {
        if (!isLocalUser(userId)) return;
        append(userId, "TEXT", taskId, "图片任务未完成：" + safe(reason), "", 0);
    }
    public void progress(String userId,String taskId,String message){if(isLocalUser(userId))append(userId,"TEXT",taskId,message,"",0);}

    public List<LocalChatEvent> after(String userId, long cursor) {
        if (!isLocalUser(userId)) return List.of();
        return repository.after(userId, cursor);
    }

    public void clear(String userId) {
        if (isLocalUser(userId)) repository.clear(userId);
    }

    private void append(String userId, String type, String taskId, String text, String assetId, int version) {
        String normalizedTaskId = taskId == null || taskId.isBlank() ? "task-unspecified" : taskId.strip();
        // Replaying the same completed asset with different wording is still the same delivery.
        String eventKey = "IMAGE".equals(type)?String.join("\n",type,normalizedTaskId):String.join("\n", type, normalizedTaskId, assetId, Integer.toString(version),safe(text));
        repository.append(userId, eventKey, type, normalizedTaskId, safe(text), assetId, version, Instant.now());
    }

    private static boolean isLocalUser(String userId) {
        return userId != null && (userId.startsWith("local-web:")
                || userId.startsWith("storefront:guest:") || userId.startsWith("storefront:member:"));
    }

    private static String safe(String value) {
        return value == null ? "请稍后重试" : value.replace('\n', ' ').strip();
    }

    public record LocalChatEvent(long id, String eventKey, String type, String taskId, String text,
                                 String assetId, int assetVersion, Instant createdAt) { }
}
