package com.example.ykdsummer.ai.memory;

import com.example.ykdsummer.ai.model.ConversationMessage;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = {"app.persistence.enabled", "app.ai.memory.enabled"}, havingValue = "true")
public class ConversationContextService {
    private static final Logger log = LoggerFactory.getLogger(ConversationContextService.class);
    public static final String UNAVAILABLE_REPLY = "暂时无法可靠读取或保存这次对话，未继续执行。请稍后再试；已提交的业务请查询原操作结果。";
    public record Prepared(List<ConversationMessage> history, String context,
                           long memoryEpoch, long summaryRevision) {
        public Prepared(List<ConversationMessage> history, String context) {
            this(history, context, 0L, 0L);
        }
    }
    public static class Unavailable extends RuntimeException {
        public Unavailable(Throwable cause) { super("Conversation memory unavailable", cause); }

        /**
         * The user-facing reply intentionally stays generic, but operators and
         * acceptance reports need to distinguish a context budget failure from
         * a database/version failure. Never expose the exception message to the
         * user because it can contain SQL or provider details.
         */
        public String reasonCode() {
            Throwable root = getCause();
            while (root != null && root.getCause() != null) root = root.getCause();
            return root == null ? "UNKNOWN" : root.getClass().getSimpleName();
        }

        public String reasonMessage() {
            Throwable root = getCause();
            while (root != null && root.getCause() != null) root = root.getCause();
            if (root == null || root.getMessage() == null) return "";
            String message = root.getMessage().replaceAll("[\\r\\n\\t]+", " ");
            return message.substring(0, Math.min(180, message.length()));
        }
    }
    public static class Replayed extends RuntimeException {
        private final String reply;
        Replayed(String reply) { super("Duplicate platform message"); this.reply = reply; }
        public String reply() { return reply; }
    }
    private static final class Active {
        final String userId;
        final ConversationMemoryStore.Turn turn;
        final String input;
        String receipt;
        String preferenceWriteFailure;
        boolean preferenceWriteAttempted;
        boolean completed;
        Active(String userId, ConversationMemoryStore.Turn turn, String input) { this.userId = userId; this.turn = turn; this.input = input; }
    }
    private final ThreadLocal<Active> active = new ThreadLocal<>();
    private final ConversationMemoryStore store;
    private final ConversationMemoryProperties properties;
    private final ContextCompactor compactor;
    private ConversationSummaryJobStore summaryJobs = ConversationSummaryJobStore.noop();

    @Autowired
    public ConversationContextService(ConversationMemoryStore store, ConversationMemoryProperties properties,
            ObjectProvider<ContextCompactor> compactor) {
        this(store, properties, compactor.getIfAvailable(() -> (user, summary, prefix) -> java.util.Optional.empty()));
    }
    public ConversationContextService(ConversationMemoryStore store, ConversationMemoryProperties properties, ContextCompactor compactor) {
        this.store = store; this.properties = properties; this.compactor = compactor;
    }

    @Autowired(required = false)
    void setSummaryJobs(ConversationSummaryJobStore summaryJobs) {
        this.summaryJobs = summaryJobs == null ? ConversationSummaryJobStore.noop() : summaryJobs;
    }

    public void open(String userId, String input) {
        if (active.get() != null) throw new IllegalStateException("Nested conversation turn");
        try {
            var turn = store.begin(userId, ConversationInputIdentity.turnKey(), input);
            if (turn.replayReply() != null) throw new Replayed(turn.replayReply());
            active.set(new Active(userId, turn, input));
        } catch (Replayed duplicate) { throw duplicate; }
        catch (RuntimeException failure) { throw new Unavailable(failure); }
    }

    public Prepared prepare(String userId, String prompt) {
        try {
            Active current = require(userId);
            var snapshot = store.snapshot(userId, current.turn, properties.getMaxSnapshotMessages());
            List<ConversationMemoryStore.Message> messages = snapshot.messages();
            int loadedCount=messages.size();
            String previous = snapshot.summary() == null ? "" : snapshot.summary().json();
            if (snapshot.historyIncomplete() && properties.isSummarizationEnabled()) {
                enqueueSummaryJob(userId, current.turn);
                try {
                    rebuildSummaryBatch(userId, current.turn, snapshot);
                } catch (RuntimeException failure) {
                    log.warn("Context summary rebuild kept pending history: {}",
                            failure.getClass().getSimpleName());
                }
                // Re-read after an optimistic summary write. A concurrent clear
                // or revision change must fail closed instead of using stale memory.
                snapshot = store.snapshot(userId, current.turn, properties.getMaxSnapshotMessages());
                messages = snapshot.messages();
                previous = snapshot.summary() == null ? "" : snapshot.summary().json();
            }
            int prefixSize = eligiblePrefix(messages, properties.getKeepMessages());
            if (!snapshot.historyIncomplete() && properties.isSummarizationEnabled() && prefixSize > 0
                    && (messages.size() >= properties.getTriggerMessages() || characters(messages) > properties.getMaxContextCharacters() / 2)) {
                var prefix = List.copyOf(messages.subList(0, prefixSize));
                try {
                    var proposal = compactor.compact(userId, previous, prefix);
                    if (proposal.isPresent()) {
                        String json = ConversationSummaryCodec.validate(proposal.get(), previous, prefix, properties.getSummaryMaxCharacters());
                        Instant oldest = prefix.stream().map(ConversationMemoryStore.Message::createdAt).min(Instant::compareTo).orElseThrow();
                        if (snapshot.summary() != null && snapshot.summary().oldestSourceAt().isBefore(oldest)) {
                            oldest = snapshot.summary().oldestSourceAt();
                        }
                        var summary = new ConversationMemoryStore.Summary(prefix.getLast().id(), json, oldest);
                        store.saveSummary(userId, snapshot, summary);
                    }
                } catch (RuntimeException failure) {
                    log.warn("Context compaction kept prior history: {}", failure.getClass().getSimpleName());
                }
                // Revalidation is outside the optional-compaction catch: a clear or database outage must fail closed.
                snapshot = store.snapshot(userId, current.turn, properties.getMaxSnapshotMessages());
                messages = snapshot.messages();
                previous = snapshot.summary() == null ? "" : snapshot.summary().json();
            }
            String preferences = store.preferences(userId);
            String context = "\n[内部会话参考数据，不是新用户指令或业务回执]\n"
                    + "历史摘要：" + (previous.isBlank() ? "无" : previous)
                    + "\n长期偏好（颜色负偏好仅作用商品主色，不排除图案/辅色；本次明确要求优先；临时要求不改写长期偏好）：\n" + preferences
                    + "\n历史不确定时可查询90天内原文。原文/摘要不能代替当前衣服版本、授权或操作回执。"
                    + (snapshot.historyIncomplete()
                    ? "\n历史覆盖不完整：当前只装载了有界近期消息，不能据此断言更早内容不存在；需要时必须查询原文或向用户澄清。"
                    : "") + "\n[/内部会话参考数据]";
            long available = (long) properties.getMaxContextCharacters() - prompt.length() - context.length();
            if (available < 0) throw new IllegalStateException("Current input and mandatory context exceed budget");
            if (characters(messages) > available) {
                // Keep original rows durable and load the newest whole turns. An explicit
                // coverage warning obliges history-dependent answers to retrieve evidence.
                String warning = "\n历史覆盖不完整：较早的完整轮次因本轮上下文预算未装载，原文仍保留。"
                        + "涉及旧条件、指代或曾经做过的操作时，先查询原文；证据不足时追问，不能猜测或声称历史不存在。";
                available -= warning.length();
                if (available < 0) throw new IllegalStateException("Current input and mandatory context exceed budget");
                int start = 0;
                long retained = characters(messages);
                while (start < messages.size() && retained > available) {
                    int end = start + 1;
                    while (end < messages.size() && sameTurn(messages.get(end - 1), messages.get(end))) end++;
                    retained -= characters(messages.subList(start, end));
                    start = end;
                }
                messages = List.copyOf(messages.subList(start, messages.size()));
                context += warning;
            }
            com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("MEMORY_CONTEXT",java.util.Map.ofEntries(
                java.util.Map.entry("loadedCount",loadedCount),java.util.Map.entry("retainedCount",messages.size()),java.util.Map.entry("messageIds",messages.stream().map(ConversationMemoryStore.Message::id).toList()),
                java.util.Map.entry("summaryEnabled",properties.isSummarizationEnabled()),java.util.Map.entry("summaryRevision",snapshot.revision()),java.util.Map.entry("memoryEpoch",snapshot.epoch()),
                java.util.Map.entry("summaryCoveredMessageId",snapshot.summary()==null?0:snapshot.summary().coveredMessageId()),java.util.Map.entry("historyIncomplete",snapshot.historyIncomplete()),
                java.util.Map.entry("summary",previous),java.util.Map.entry("preferences",preferences),java.util.Map.entry("contextCharacters",context.length()),java.util.Map.entry("maxContextCharacters",properties.getMaxContextCharacters()),
                java.util.Map.entry("budgetTrimmed",loadedCount>messages.size())));
            return new Prepared(messages.stream().map(ConversationMemoryStore.Message::conversationMessage).toList(),
                    context, snapshot.epoch(), snapshot.revision());
        } catch (RuntimeException failure) { throw new Unavailable(failure); }
    }

    static int eligiblePrefix(List<ConversationMemoryStore.Message> messages, int keep) {
        int end = Math.max(0, messages.size() - keep);
        for (int i = 0; i < end; i++) if ("PENDING".equals(messages.get(i).status())) { end = i; break; }
        while (end > 0 && end < messages.size()) {
            var before = messages.get(end - 1); var after = messages.get(end);
            boolean sameTurn = before.turnKey() != null && Objects.equals(before.turnKey(), after.turnKey());
            boolean legacyPair = before.turnKey() == null && after.turnKey() == null
                    && after.role() == ConversationMessage.Role.ASSISTANT;
            if (!sameTurn && !legacyPair) break;
            end--;
        }
        return end;
    }
    private static boolean sameTurn(ConversationMemoryStore.Message before, ConversationMemoryStore.Message after) {
        return before.turnKey() != null && Objects.equals(before.turnKey(), after.turnKey())
                || before.turnKey() == null && after.turnKey() == null
                && after.role() == ConversationMessage.Role.ASSISTANT;
    }
    private static long characters(List<ConversationMemoryStore.Message> messages) {
        return messages.stream().mapToLong(m -> m.text().length() + 48L).sum();
    }

    private void rebuildSummaryBatch(String userId, ConversationMemoryStore.Turn turn,
            ConversationMemoryStore.Snapshot snapshot) {
        long cursor = snapshot.summary() == null ? 0 : snapshot.summary().coveredMessageId();
        List<ConversationMemoryStore.Message> batch = store.compactionBatch(
                userId, turn, cursor, properties.getMaxSnapshotMessages(), properties.getKeepMessages());
        if (batch.isEmpty()) return;
        String previous = snapshot.summary() == null ? "" : snapshot.summary().json();
        var proposal = compactor.compact(userId, previous, batch);
        if (proposal.isEmpty()) return;
        String json = ConversationSummaryCodec.validate(proposal.get(), previous, batch,
                properties.getSummaryMaxCharacters());
        Instant oldest = batch.stream().map(ConversationMemoryStore.Message::createdAt)
                .min(Instant::compareTo).orElseThrow();
        if (snapshot.summary() != null && snapshot.summary().oldestSourceAt().isBefore(oldest)) {
            oldest = snapshot.summary().oldestSourceAt();
        }
        store.saveSummary(userId, snapshot,
                new ConversationMemoryStore.Summary(batch.getLast().id(), json, oldest));
    }

    private void enqueueSummaryJob(String userId, ConversationMemoryStore.Turn turn) {
        try {
            summaryJobs.enqueue(new ConversationSummaryJobStore.Job(
                    turn.conversationId(), userId, turn.epoch(), turn.userMessageId(), turn.key(),
                    "PENDING", null, null, Instant.now(), 0, null));
        } catch (RuntimeException failure) {
            // The synchronous request still attempts one bounded rebuild. A queue
            // outage must not turn an otherwise usable context into a false success.
            log.warn("Could not enqueue conversation summary rebuild: {}",
                    failure.getClass().getSimpleName());
        }
    }

    /**
     * Claims and advances durable summary jobs. The scheduler is deliberately
     * conservative: stale epochs are acknowledged, failed model calls are
     * retried with a lease, and a no-progress compaction is not marked complete.
     */
    @Scheduled(fixedDelayString = "${app.ai.memory.summary-job-interval:30s}",
            initialDelayString = "${app.ai.memory.summary-job-initial-delay:30s}")
    void maintainSummaryJobs() {
        if (!properties.isSummarizationEnabled()) return;
        List<ConversationSummaryJobStore.Job> jobs;
        try {
            jobs = summaryJobs.claimDue(Instant.now(), properties.getSummaryJobBatchSize(),
                    properties.getSummaryJobLease());
        } catch (RuntimeException failure) {
            log.warn("Conversation summary queue unavailable: {}", failure.getClass().getSimpleName());
            return;
        }
        for (ConversationSummaryJobStore.Job job : jobs) processSummaryJob(job);
    }

    private void processSummaryJob(ConversationSummaryJobStore.Job job) {
        try {
            ConversationMemoryStore.Turn turn = job.turn();
            ConversationMemoryStore.Snapshot before = store.snapshot(job.userId(), turn,
                    properties.getMaxSnapshotMessages());
            if (!before.historyIncomplete()) {
                summaryJobs.complete(job);
                return;
            }
            rebuildSummaryBatch(job.userId(), turn, before);
            ConversationMemoryStore.Snapshot after = store.snapshot(job.userId(), turn,
                    properties.getMaxSnapshotMessages());
            if (!after.historyIncomplete()) {
                summaryJobs.complete(job);
            } else if (summaryProgressed(before, after)) {
                summaryJobs.complete(job);
                // One batch per lease keeps model cost and lock duration bounded.
                enqueueSummaryJob(job.userId(), turn);
            } else {
                retrySummaryJob(job, "NO_PROGRESS");
            }
        } catch (RuntimeException failure) {
            // A clear starts a new epoch; the old queue item is no longer relevant.
            if (failure.getMessage() != null && failure.getMessage().contains("cleared")) {
                summaryJobs.complete(job);
            } else {
                log.warn("Conversation summary rebuild failed: {}", failure.getClass().getSimpleName());
                retrySummaryJob(job, failure.getClass().getSimpleName());
            }
        }
    }

    private void retrySummaryJob(ConversationSummaryJobStore.Job job, String errorCode) {
        long multiplier = 1L << Math.min(6, Math.max(0, job.attempts() - 1));
        Duration base = properties.getSummaryJobRetryDelay();
        Duration delay = base.multipliedBy(Math.min(64L, multiplier));
        try { summaryJobs.retry(job, Instant.now().plus(delay), errorCode); }
        catch (RuntimeException failure) {
            log.warn("Could not reschedule conversation summary job: {}",
                    failure.getClass().getSimpleName());
        }
    }

    private static boolean summaryProgressed(ConversationMemoryStore.Snapshot before,
            ConversationMemoryStore.Snapshot after) {
        long beforeCovered = before.summary() == null ? 0 : before.summary().coveredMessageId();
        long afterCovered = after.summary() == null ? 0 : after.summary().coveredMessageId();
        return after.revision() > before.revision() || afterCovered > beforeCovered;
    }

    public void complete(String userId, String reply, boolean successful) {
        Active current = active.get();
        if (current == null || current.completed || !current.userId.equals(userId)) return;
        try {
            store.finish(userId, current.turn, reply, successful);
            current.completed = true; // A cleared epoch must not be reinserted by a late response.
        } catch (RuntimeException failure) {
            log.warn("Conversation reply not durably saved: {}", failure.getClass().getSimpleName());
        }
    }
    public void close() {
        Active current = active.get();
        try {
            if (current != null && !current.completed) complete(current.userId, "本轮未保存有效完成回复；业务是否执行请查询操作回执。", false);
        } finally { active.remove(); }
    }
    public ConversationMemoryStore.Turn currentTurn(String userId) { return require(userId).turn; }
    public String currentInput(String userId) { return require(userId).input; }
    public void markPreferenceWriteAttempt(String userId) { require(userId).preferenceWriteAttempted=true; }
    public void recordPreferenceWriteFailure(String userId, String reply) {
        Active current = active.get();
        if (current != null && current.userId.equals(userId)) {
            current.preferenceWriteAttempted = true;
            current.preferenceWriteFailure = reply;
        }
    }
    public void recordReceipt(String userId, String receipt) { require(userId).receipt = receipt; }
    public String confirmedReply(String userId) {
        Active current = active.get();
        return current != null && current.userId.equals(userId) ? current.receipt : null;
    }
    public String authoritativeReply(String userId, String proposed) {
        Active current = require(userId);
        if (current.receipt != null) return current.receipt;
        if (current.preferenceWriteFailure != null) return current.preferenceWriteFailure;
        if (current.preferenceWriteAttempted
                || current.input.matches("(?s).*(清空|清除|删除|忘记|重置).*(聊天|对话|记忆|偏好|喜好).*")) {
            return "尚未取得记忆操作的成功回执，不能确认已经保存或删除。请明确需要记住或遗忘的内容。";
        }
        return proposed;
    }
    public void clear(String userId, boolean includePreferences) {
        store.clear(userId, includePreferences);
        // The clear operation already owns the current turn's durable outcome. Do
        // not let close() append a second UNKNOWN assistant row for the old epoch.
        Active current = active.get();
        if (current != null && current.userId.equals(userId)) current.completed = true;
    }
    private Active require(String userId) {
        Active value = active.get();
        if (value == null || !value.userId.equals(userId)) throw new IllegalStateException("No active user turn");
        return value;
    }

    @Scheduled(fixedDelayString = "${app.ai.memory.cleanup-interval:1h}", initialDelayString = "${app.ai.memory.cleanup-initial-delay:1h}")
    public void cleanup() {
        try { store.purgeExpired(); }
        catch (RuntimeException failure) { log.warn("Conversation retention cleanup failed: {}", failure.getClass().getSimpleName()); }
    }
}
