package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.model.AiImage;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.LocalChatController;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable 12-second image/text window. Only a due row is handed to the Agent. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontPhotoDraftService {
    private static final Logger log = LoggerFactory.getLogger(StorefrontPhotoDraftService.class);
    private static final Duration WAIT = Duration.ofSeconds(12);
    private static final Duration TRY_ON_WAIT = Duration.ofSeconds(2);
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final LocalImageAssetStore assets;
    private final StorefrontMessageProcessor messages;
    private final TransactionTemplate transactions;
    private final StorefrontTurnStore turns;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0L,
            TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(20), task -> {
        Thread thread = new Thread(task, "storefront-photo-worker");
        thread.setDaemon(true);
        return thread;
    }, new ThreadPoolExecutor.AbortPolicy());

    public StorefrontPhotoDraftService(JdbcTemplate jdbc, ObjectMapper json, LocalImageAssetStore assets,
                                       StorefrontMessageProcessor messages, TransactionTemplate transactions,
                                       StorefrontTurnStore turns) {
        this.jdbc = jdbc;
        this.json = json;
        this.assets = assets;
        this.messages = messages;
        this.transactions = transactions;
        this.turns = turns;
    }

    public DraftView create(Session session, String draftId, List<AiImage> images) {
        return create(session, draftId, images, StorefrontPhotoPurpose.AUTO);
    }

    public DraftView create(Session session, String draftId, List<AiImage> images, StorefrontPhotoPurpose purpose) {
        if (!validId(draftId) || images == null || images.isEmpty())
            throw new DraftFailure(HttpStatus.BAD_REQUEST, "INVALID_DRAFT", "请选择照片后重试");
        if (purpose != StorefrontPhotoPurpose.AUTO && images.size() != 1)
            throw new DraftFailure(HttpStatus.BAD_REQUEST, "INVALID_PERSON_PHOTO", "请单独上传一张人物全身照");
        String hash = purpose == StorefrontPhotoPurpose.AUTO ? fingerprint(images)
                : StorefrontTurnStore.fingerprint(fingerprint(images) + ":" + purpose);
        DraftView existing = get(session.journeyId(), draftId);
        if (existing != null) return existingIfMatching(session.journeyId(), draftId, hash);
        DraftView active = active(session.journeyId());
        if (active != null) throw new DraftFailure(HttpStatus.CONFLICT, "DRAFT_PENDING", "上一组照片仍在等待或处理中");
        List<ImageRef> refs = new ArrayList<>();
        for (int index = 0; index < images.size(); index++) {
            AiImage image = images.get(index);
            var saved = assets.saveIncomingIdempotent("storefront-timeline:" + session.journeyId(),
                    "待分析照片", image.bytes(), image.mediaType(), draftId + ":draft:" + index);
            refs.add(new ImageRef(saved.assetId(), saved.version(), image.mediaType()));
        }
        return transactions.execute(ignored -> {
            jdbc.queryForObject("SELECT id FROM storefront_journeys WHERE id = ? FOR UPDATE",
                    String.class, session.journeyId());
            DraftView repeated = get(session.journeyId(), draftId);
            if (repeated != null) return existingIfMatching(session.journeyId(), draftId, hash);
            if (active(session.journeyId()) != null)
                throw new DraftFailure(HttpStatus.CONFLICT, "DRAFT_PENDING", "上一组照片仍在等待或处理中");
            StorefrontTurnStore.PendingWorkflow workflow = purpose == StorefrontPhotoPurpose.TRY_ON || purpose == StorefrontPhotoPurpose.REPLACE_PERSON
                    ? turns.pendingTryOnPhoto(session.journeyId()) : null;
            Instant due = Instant.now().plus(purpose == StorefrontPhotoPurpose.AUTO ? WAIT : TRY_ON_WAIT);
            jdbc.update("""
                    INSERT INTO storefront_photo_drafts
                      (journey_id, draft_id, request_hash, state, image_refs_json, prompt_text,
                       workflow_action, workflow_source_request_id, workflow_outfit_fingerprint, due_at, photo_purpose)
                    VALUES (?, ?, ?, 'WAITING', ?, '', ?, ?, ?, ?, ?)
                    """, session.journeyId(), draftId, hash, write(refs),
                    workflow == null ? null : workflow.actionCode(),
                    workflow == null ? null : workflow.sourceRequestId(),
                    workflow == null ? null : workflow.outfitFingerprint(), Timestamp.from(due), purpose.name());
            String timelineText = workflow == null ? "请看这些照片" : "已收到全身照，正在准备试穿这套搭配";
            turns.saveDraftUser(session.journeyId(), draftId, timeline(timelineText, refs));
            return new DraftView(draftId, "WAITING", due.toString(), workflow == null ? "" : workflow.actionCode());
        });
    }

    public DraftView appendText(Session session, String draftId, String text) {
        if (!validId(draftId) || text == null || text.isBlank())
            throw new DraftFailure(HttpStatus.BAD_REQUEST, "INVALID_DRAFT_TEXT", "请补充文字需求");
        String prompt = text.strip();
        if (prompt.length() > 4000) throw new DraftFailure(HttpStatus.BAD_REQUEST, "TEXT_TOO_LONG", "文字内容过长");
        int changed = transactions.execute(ignored -> {
            int updated = jdbc.update("""
                    UPDATE storefront_photo_drafts SET prompt_text = ?, due_at = CURRENT_TIMESTAMP(6)
                     WHERE journey_id = ? AND draft_id = ? AND state = 'WAITING' AND prompt_text = ''
                       AND due_at > CURRENT_TIMESTAMP(6)
                    """, prompt, session.journeyId(), draftId);
            if (updated == 1) {
                String refsJson = jdbc.queryForObject("""
                        SELECT image_refs_json FROM storefront_photo_drafts
                         WHERE journey_id = ? AND draft_id = ?
                        """, String.class, session.journeyId(), draftId);
                turns.saveDraftUser(session.journeyId(), draftId, timeline(prompt, read(refsJson)));
            }
            return updated;
        });
        DraftView current = get(session.journeyId(), draftId);
        if (changed == 1) return current;
        String savedText = jdbc.query("""
                SELECT prompt_text FROM storefront_photo_drafts WHERE journey_id = ? AND draft_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, session.journeyId(), draftId);
        if (prompt.equals(savedText)) return current;
        throw new DraftFailure(HttpStatus.CONFLICT, "DRAFT_CLOSED", "这组照片已经开始分析，请把补充要求作为新消息发送");
    }

    public DraftView active(String journeyId) {
        return jdbc.query("""
                SELECT draft_id, state, due_at, workflow_action FROM storefront_photo_drafts
                 WHERE journey_id = ? AND state IN ('WAITING', 'RUNNING')
                 ORDER BY created_at DESC LIMIT 1
                """, rs -> rs.next() ? view(rs.getString(1), rs.getString(2), rs.getTimestamp(3), rs.getString(4)) : null,
                journeyId);
    }

    public DraftView latest(String journeyId) {
        return jdbc.query("""
                SELECT draft_id, state, due_at, workflow_action FROM storefront_photo_drafts
                 WHERE journey_id = ? ORDER BY created_at DESC LIMIT 1
                """, rs -> rs.next() ? view(rs.getString(1), rs.getString(2), rs.getTimestamp(3), rs.getString(4)) : null,
                journeyId);
    }

    public DraftView get(String journeyId, String draftId) {
        if (!validId(draftId)) return null;
        return jdbc.query("""
                SELECT draft_id, state, due_at, workflow_action FROM storefront_photo_drafts
                 WHERE journey_id = ? AND draft_id = ?
                """, rs -> rs.next() ? view(rs.getString(1), rs.getString(2), rs.getTimestamp(3), rs.getString(4)) : null,
                journeyId, draftId);
    }

    @Scheduled(initialDelay = 1000, fixedDelay = 1000)
    public void dispatchDue() {
        List<DraftWork> due = jdbc.query("""
                SELECT d.journey_id, d.draft_id, d.image_refs_json, d.prompt_text,
                       j.scoped_user_id, d.workflow_action, d.workflow_source_request_id,
                       d.workflow_outfit_fingerprint, d.photo_purpose
                  FROM storefront_photo_drafts d JOIN storefront_journeys j ON j.id = d.journey_id
                 WHERE d.state = 'WAITING' AND d.due_at <= CURRENT_TIMESTAMP(6)
                 ORDER BY d.due_at LIMIT 10
                """, (rs, row) -> new DraftWork(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), StorefrontPhotoPurpose.parse(rs.getString(9))));
        for (DraftWork item : due) {
            if (jdbc.update("""
                    UPDATE storefront_photo_drafts SET state = 'RUNNING'
                     WHERE journey_id = ? AND draft_id = ? AND state = 'WAITING'
                    """, item.journeyId(), item.draftId()) != 1) continue;
            try { workers.execute(() -> process(item)); }
            catch (RejectedExecutionException saturated) {
                log.warn("Storefront photo worker queue full; draft remains pending, draft={}", item.draftId());
                jdbc.update("""
                        UPDATE storefront_photo_drafts SET state = 'WAITING'
                         WHERE journey_id = ? AND draft_id = ? AND state = 'RUNNING'
                        """, item.journeyId(), item.draftId());
            }
        }
    }

    private void process(DraftWork item) {
        if (!journeyActive(item.journeyId())) {
            finish(item, "ABANDONED");
            return;
        }
        try {
            List<AiImage> images = new ArrayList<>();
            for (ImageRef ref : read(item.refsJson())) {
                var stored = assets.find("storefront-timeline:" + item.journeyId(), ref.assetId(), ref.version())
                        .orElseThrow(() -> new IllegalStateException("Draft image missing"));
                images.add(new AiImage(ref.mediaType(), assets.readBytes(stored), AiImage.Detail.AUTO));
            }
            var submitted = messages.enqueue(item.journeyId(), item.scopedUserId(), item.draftId(),
                    item.promptText(), null, images, item.workflowAction(), item.workflowSourceRequestId(),
                    item.workflowOutfitFingerprint(), item.photoPurpose());
            if ("INVALID".equals(submitted.state()) || "CONFLICT".equals(submitted.state()))
                finish(item, "UNKNOWN");
        } catch (RuntimeException failure) {
            log.warn("Storefront photo draft result is unknown, draft={}, cause={}",
                    item.draftId(), failure.getClass().getSimpleName());
            finish(item, "UNKNOWN");
        }
    }

    @PreDestroy
    public void shutdown() { workers.shutdownNow(); }

    private boolean journeyActive(String journeyId) {
        Boolean active = jdbc.queryForObject("""
                SELECT ended_at IS NULL AND expires_at > CURRENT_TIMESTAMP(6)
                  FROM storefront_journeys WHERE id = ?
                """, Boolean.class, journeyId);
        return Boolean.TRUE.equals(active);
    }

    @Scheduled(initialDelay = 300000, fixedDelay = 300000)
    public void reconcileStale() {
        Timestamp cutoff = Timestamp.from(Instant.now().minus(Duration.ofMinutes(15)));
        jdbc.update("""
                UPDATE storefront_photo_drafts d
                  JOIN storefront_web_request r ON r.journey_id = d.journey_id
                      AND r.request_id = d.draft_id
                   SET d.state = 'COMPLETE'
                 WHERE d.state = 'RUNNING' AND d.updated_at < ?
                   AND r.status IN ('COMPLETE', 'FAILED')
                """, cutoff);
        jdbc.update("""
                UPDATE storefront_photo_drafts SET state = 'UNKNOWN'
                 WHERE state = 'RUNNING' AND updated_at < ?
                """, cutoff);
    }

    @Scheduled(fixedDelay = 1000)
    public void reconcileCompletedOperations() {
        jdbc.update("""
                UPDATE storefront_photo_drafts d
                  JOIN storefront_web_request r ON r.journey_id = d.journey_id
                      AND r.request_id = d.draft_id
                   SET d.state = CASE WHEN r.status = 'COMPLETE' THEN 'COMPLETE' ELSE 'UNKNOWN' END
                 WHERE d.state = 'RUNNING' AND r.status IN ('COMPLETE', 'FAILED', 'UNKNOWN')
                """);
    }

    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    public void recoverDraftsNotYetEnqueued() {
        jdbc.update("""
                UPDATE storefront_photo_drafts d
                  LEFT JOIN storefront_web_request r ON r.journey_id = d.journey_id
                      AND r.request_id = d.draft_id
                   SET d.state = 'WAITING', d.due_at = CURRENT_TIMESTAMP(6)
                 WHERE d.state = 'RUNNING' AND r.request_id IS NULL
                """);
    }

    private void finish(DraftWork item, String state) {
        jdbc.update("""
                UPDATE storefront_photo_drafts SET state = ?
                 WHERE journey_id = ? AND draft_id = ? AND state = 'RUNNING'
                """, state, item.journeyId(), item.draftId());
    }

    private static StorefrontAgentController.TimelineMessage timeline(String text, List<ImageRef> refs) {
        List<LocalChatController.AttachmentView> attachments = refs.stream()
                .map(ref -> new LocalChatController.AttachmentView("上传照片", ref.mediaType(),
                        "/api/storefront/timeline-assets/" + ref.assetId() + "/" + ref.version(), 0, null))
                .toList();
        return new StorefrontAgentController.TimelineMessage("user", text, attachments, List.of(), "");
    }

    private DraftView existingIfMatching(String journeyId, String draftId, String hash) {
        String saved = jdbc.queryForObject("""
                SELECT request_hash FROM storefront_photo_drafts WHERE journey_id = ? AND draft_id = ?
                """, String.class, journeyId, draftId);
        if (!hash.equals(saved))
            throw new DraftFailure(HttpStatus.CONFLICT, "DRAFT_CONFLICT", "这组照片的请求编号已经用于其他内容");
        return get(journeyId, draftId);
    }

    private static String fingerprint(List<AiImage> images) {
        StringBuilder value = new StringBuilder();
        for (AiImage image : images) value.append(image.mediaType()).append(':')
                .append(LocalImageAssetStore.sha256(image.bytes())).append(';');
        return StorefrontTurnStore.fingerprint(value.toString());
    }

    private List<ImageRef> read(String value) {
        try { return json.readValue(value, json.getTypeFactory().constructCollectionType(List.class, ImageRef.class)); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Invalid draft image references", invalid); }
    }

    private String write(List<ImageRef> value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) { throw new IllegalStateException("Cannot save draft images", invalid); }
    }

    private static boolean validId(String value) {
        if (value == null) return false;
        try { return UUID.fromString(value).toString().equals(value); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private static DraftView view(String id, String state, Timestamp due, String workflowAction) {
        return new DraftView(id, state, due.toInstant().toString(), workflowAction);
    }

    public record DraftView(String id, String state, String dueAt, String workflowAction) {
        public DraftView(String id, String state, String dueAt) { this(id, state, dueAt, ""); }
        public DraftView { workflowAction = workflowAction == null ? "" : workflowAction; }
    }
    public record ImageRef(String assetId, int version, String mediaType) { }
    private record DraftWork(String journeyId, String draftId, String refsJson, String promptText,
                             String scopedUserId, String workflowAction, String workflowSourceRequestId,
                             String workflowOutfitFingerprint, StorefrontPhotoPurpose photoPurpose) { }
    public static class DraftFailure extends RuntimeException {
        private final HttpStatus status;
        private final String code;
        private final String publicMessage;
        DraftFailure(HttpStatus status, String code, String publicMessage) {
            super(code);
            this.status = status;
            this.code = code;
            this.publicMessage = publicMessage;
        }
        public HttpStatus status() { return status; }
        public String code() { return code; }
        public String publicMessage() { return publicMessage; }
    }
}
