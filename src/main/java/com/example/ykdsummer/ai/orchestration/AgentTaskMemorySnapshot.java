package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Immutable, bounded memory view shared by all read-only child Agents in one run. */
public record AgentTaskMemorySnapshot(
        String snapshotId,
        long revision,
        List<ConversationMessage> recentMessages,
        boolean incomplete,
        String userScope,
        long memoryEpoch,
        long summaryRevision
) {
    private static final int MAX_MESSAGES = 20;
    private static final int MAX_CHARS = 4_000;

    public AgentTaskMemorySnapshot {
        snapshotId = snapshotId == null ? "" : snapshotId.strip();
        revision = Math.max(0L, revision);
        recentMessages = recentMessages == null ? List.of() : List.copyOf(recentMessages);
        userScope = userScope == null ? "" : userScope.strip();
        memoryEpoch = Math.max(0L, memoryEpoch);
        summaryRevision = Math.max(0L, summaryRevision);
    }

    public AgentTaskMemorySnapshot(String snapshotId, long revision,
            List<ConversationMessage> recentMessages, boolean incomplete) {
        this(snapshotId, revision, recentMessages, incomplete, "", 0L, 0L);
    }

    public static AgentTaskMemorySnapshot from(List<ConversationMessage> history) {
        return from("", 0L, 0L, history);
    }

    public static AgentTaskMemorySnapshot from(
            String userScope, long memoryEpoch, long summaryRevision,
            List<ConversationMessage> history
    ) {
        List<ConversationMessage> source = history == null ? List.of() : history;
        java.util.LinkedList<ConversationMessage> kept = new java.util.LinkedList<>();
        int chars = 0;
        for (int i = source.size() - 1; i >= 0 && kept.size() < MAX_MESSAGES; i--) {
            ConversationMessage message = source.get(i);
            if (message == null) continue;
            String text = message.text() == null ? "" : message.text().replace('\u0000', ' ').strip();
            int cost = text.length() + 16;
            if (chars + cost > MAX_CHARS) break;
            kept.addFirst(new ConversationMessage(message.role(), text));
            chars += cost;
        }
        boolean incomplete = kept.size() < source.stream().filter(java.util.Objects::nonNull).count();
        String canonical = kept.stream().map(value -> value.role() + ":" + value.text())
                .reduce("", (left, right) -> left + "|" + right);
        String id;
        long stableRevision;
        try {
            String versioned = (userScope == null ? "" : userScope) + "|epoch="
                    + Math.max(0L, memoryEpoch) + "|summary=" + Math.max(0L, summaryRevision)
                    + "|" + canonical;
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(versioned.getBytes(StandardCharsets.UTF_8)));
            id = "memory-" + digest.substring(0, 16);
            // A revision must identify the snapshot contents, not the wall
            // clock time at which two children happened to be constructed.
            stableRevision = Long.parseUnsignedLong(digest.substring(0, 16), 16)
                    & Long.MAX_VALUE;
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        return new AgentTaskMemorySnapshot(id, stableRevision, kept, incomplete,
                userScope, memoryEpoch, summaryRevision);
    }

    public String render() {
        String value = recentMessages.stream()
                .map(message -> message.role() + ":" + message.text())
                .reduce((left, right) -> left + " | " + right).orElse("无");
        return (incomplete ? "[历史快照有界截断；需要时查询原文] " : "") + value;
    }
}
