package com.example.ykdsummer.localchat;

import java.time.Instant;
import java.util.List;

/** Persistence boundary for browser-visible asynchronous results. */
public interface LocalChatEventRepository {
    LocalChatEventStore.LocalChatEvent append(
            String userId, String eventKey, String type, String taskId, String text,
            String assetId, int assetVersion, Instant createdAt
    );

    List<LocalChatEventStore.LocalChatEvent> after(String userId, long cursor);

    void clear(String userId);
}
