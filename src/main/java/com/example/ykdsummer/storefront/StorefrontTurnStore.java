package com.example.ykdsummer.storefront;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.example.ykdsummer.localchat.LocalChatWorkflowActionService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.time.Instant;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** MySQL-backed browser request deduplication and journey-scoped conversation history. */
@Component
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontTurnStore {
    private StorefrontActionContextService actionContexts;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setActionContexts(StorefrontActionContextService value){actionContexts=value;}
    private StorefrontOutfitHistoryService outfitHistory;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setOutfitHistory(StorefrontOutfitHistoryService value){outfitHistory=value;}
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;

    public StorefrontTurnStore(JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.json = json;
    }

    public Claim claim(String journeyId, String requestId, String kind, String fingerprint) {
        if (!validId(requestId)) return new Claim(State.INVALID, null);
        int inserted = jdbc.update("""
                INSERT IGNORE INTO storefront_web_request
                  (journey_id, request_id, request_kind, request_hash, status)
                VALUES (?, ?, ?, ?, 'RUNNING')
                """, journeyId, requestId, kind, fingerprint);
        if (inserted == 1) return new Claim(State.NEW, null);
        return jdbc.queryForObject("""
                SELECT request_kind, request_hash, status, http_status, response_json
                  FROM storefront_web_request WHERE journey_id = ? AND request_id = ?
                """, (rs, row) -> {
            if (!kind.equals(rs.getString(1)) || !fingerprint.equals(rs.getString(2))) {
                return new Claim(State.CONFLICT, null);
            }
            if ("QUEUED".equals(rs.getString(3)) || "RUNNING".equals(rs.getString(3))) {
                return new Claim(State.RUNNING, null);
            }
            String response = rs.getString(5);
            try {
                return new Claim(State.REPLAY, ResponseEntity.status(rs.getInt(4))
                        .body(response == null ? null : json.readTree(response)));
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Persisted storefront reply is invalid", invalid);
            }
        }, journeyId, requestId);
    }

    /** Internal continuation has no synthetic user message; the original demand is already durable. */
    public boolean enqueuePhotoMatchResume(String journey,String request,String sourceRequest){
        return Boolean.TRUE.equals(transactions.execute(ignored->{
            var owned=jdbc.queryForList("SELECT id FROM storefront_journeys WHERE id=? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6) FOR UPDATE",String.class,journey);
            if(owned.isEmpty())return false;
            String payload=serialize(java.util.Map.of("sourceRequestId",sourceRequest));
            jdbc.update("INSERT IGNORE INTO storefront_web_request(journey_id,request_id,request_kind,request_hash,status,payload_json) VALUES(?,?,'PHOTO_RESUME',?,'QUEUED',?)",journey,request,fingerprint(payload),payload);
            return true;
        }));
    }
    public void discardPhotoMatchResume(Operation operation,String worker){
        if(!"PHOTO_RESUME".equals(operation.kind()))throw new IllegalArgumentException("Only internal photo continuations can be discarded");
        if(jdbc.update("UPDATE storefront_web_request SET status='COMPLETE',http_status=200,response_json='{}',lease_owner=NULL,lease_until=NULL WHERE journey_id=? AND request_id=? AND status='RUNNING' AND lease_owner=?",operation.journeyId(),operation.requestId(),worker)!=1)throw new IllegalStateException("Photo continuation lease lost");
    }
    /** Persist the operation, idempotency key, payload and user turn before execution. */
    public OperationSnapshot enqueue(String journeyId, String requestId, String kind, String fingerprint,
                                     Object payload, Object userTimeline) {
        if (!validId(requestId)) return new OperationSnapshot(requestId, "INVALID", 400, null);
        String payloadJson = serialize(payload);
        String userJson = serialize(userTimeline);
        return transactions.execute(ignored -> {
            jdbc.queryForObject("SELECT id FROM storefront_journeys WHERE id = ? FOR UPDATE",
                    String.class, journeyId);
            int inserted = jdbc.update("""
                    INSERT IGNORE INTO storefront_web_request
                      (journey_id, request_id, request_kind, request_hash, status, payload_json)
                    VALUES (?, ?, ?, ?, 'QUEUED', ?)
                    """, journeyId, requestId, kind, fingerprint, payloadJson);
            if (inserted == 1) {
                Integer pending = jdbc.queryForObject("""
                        SELECT COUNT(*) FROM storefront_web_request
                         WHERE journey_id = ? AND status IN ('QUEUED', 'RUNNING')
                        """, Integer.class, journeyId);
                if (pending != null && pending > 12) {
                    jdbc.update("DELETE FROM storefront_web_request WHERE journey_id = ? AND request_id = ?",
                            journeyId, requestId);
                    return new OperationSnapshot(requestId, "FULL", 429, null);
                }
                jdbc.update("""
                        INSERT IGNORE INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                        VALUES (?, ?, 'user', ?)
                        """, journeyId, requestId, userJson);
            } else {
                String[] existing = jdbc.queryForObject("""
                        SELECT request_kind, request_hash FROM storefront_web_request
                         WHERE journey_id = ? AND request_id = ?
                        """, (rs, row) -> new String[]{rs.getString(1), rs.getString(2)}, journeyId, requestId);
                if (!kind.equals(existing[0]) || !fingerprint.equals(existing[1]))
                    return new OperationSnapshot(requestId, "CONFLICT", 409, null);
            }
            var snapshot=operation(journeyId, requestId);
            org.slf4j.LoggerFactory.getLogger("PIPELINE_TRACE").info("event=REQUEST_ENQUEUED request={} journey={} state={} replay={}",requestId,journeyId,snapshot.state(),inserted==0);
            return snapshot;
        });
    }

    public java.util.Map<String,Object> diagnosticState(Operation operation){
        try{
            var rows=jdbc.queryForList("SELECT request_kind,status,attempt_count,created_at,updated_at,lease_owner,lease_until,TIMESTAMPDIFF(MICROSECOND,created_at,CURRENT_TIMESTAMP(6))/1000 AS queueAgeMs FROM storefront_web_request WHERE journey_id=? AND request_id=?",operation.journeyId(),operation.requestId());
            return rows.isEmpty()?java.util.Map.of("state","MISSING"):rows.getFirst();
        }catch(RuntimeException unavailable){return java.util.Map.of("state","DIAGNOSTICS_UNAVAILABLE","type",unavailable.getClass().getSimpleName());}
    }
    public OperationSnapshot operation(String journeyId, String requestId) {
        if (!validId(requestId)) return null;
        return jdbc.query("""
                SELECT status, http_status, response_json, progress_json FROM storefront_web_request
                 WHERE journey_id = ? AND request_id = ?
                """, rs -> {
            if (!rs.next()) return null;
            String raw = rs.getString(3);
            try {
                return new OperationSnapshot(requestId, rs.getString(1),
                        rs.getObject(2) == null ? null : rs.getInt(2), raw == null ? null : json.readTree(raw),rs.getString(4)==null?null:publicProgress(json.readTree(rs.getString(4))));
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Persisted storefront operation result is invalid", invalid);
            }
        }, journeyId, requestId);
    }

    static JsonNode publicProgress(JsonNode value){
        if(value==null||!value.isObject())return value;
        var copy=((com.fasterxml.jackson.databind.node.ObjectNode)value).deepCopy();copy.remove(java.util.List.of("internalGarmentTask","internalPlanningRetry","internalPlanningRetryRoot","internalQuoteChoices","internalQuoteSelectionPayload","internalQuoteSelectedRequest","internalQuoteSelectedImage"));return copy;
    }
    /** Persist a normal clarification, separately from failure/retry and without another state table. */
    public boolean markQuoteSelection(Operation op,String worker,java.util.List<Integer> choices){
        if(choices==null||choices.size()<2||choices.size()>4||choices.stream().anyMatch(i->i==null||i<1||i>4)||choices.stream().distinct().count()!=choices.size())return false;
        int epoch=progressEpoch(op,worker);if(epoch<1)return false;
        return jdbc.update("UPDATE storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id SET r.progress_json=JSON_SET(COALESCE(r.progress_json,JSON_OBJECT()),'$.internalQuoteChoices',CAST(? AS JSON),'$.internalQuoteSelectionPayload',?) WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.status='RUNNING' AND r.lease_owner=? AND r.attempt_count=? AND r.lease_until>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",serialize(choices),op.payloadJson(),op.journeyId(),op.requestId(),op.scopedUserId(),worker,epoch)==1;
    }
    /** Only a server-offered choice from this owned, live journey may resume its frozen request. */
    public String quoteSelectionPayload(Operation op,String worker,String source,int imageNumber){
        if(!validId(source)||imageNumber<1||imageNumber>4)throw new IllegalArgumentException("请使用原消息中的衣物选择按钮");
        var rows=jdbc.query("SELECT JSON_UNQUOTE(JSON_EXTRACT(r.progress_json,'$.internalQuoteSelectionPayload')) FROM storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.status='COMPLETE' AND JSON_CONTAINS(JSON_EXTRACT(r.progress_json,'$.internalQuoteChoices'),CAST(? AS JSON)) AND JSON_EXTRACT(r.progress_json,'$.internalQuoteSelectionPayload') IS NOT NULL AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",(rs,n)->rs.getString(1),op.journeyId(),source,op.scopedUserId(),Integer.toString(imageNumber));
        if(rows.size()!=1||rows.getFirst()==null)throw new IllegalArgumentException("这个衣物选择已过期，或不属于当前账号和会话，请重新引用图片");
        int epoch=progressEpoch(op,worker);
        int changed=epoch<1?0:jdbc.update("UPDATE storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id JOIN storefront_web_request current_request ON current_request.journey_id=r.journey_id AND current_request.request_id=? SET r.progress_json=JSON_SET(r.progress_json,'$.internalQuoteSelectedRequest',?,'$.internalQuoteSelectedImage',?) WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.status='COMPLETE' AND (JSON_EXTRACT(r.progress_json,'$.internalQuoteSelectedRequest') IS NULL OR JSON_UNQUOTE(JSON_EXTRACT(r.progress_json,'$.internalQuoteSelectedRequest'))=?) AND current_request.status='RUNNING' AND current_request.lease_owner=? AND current_request.attempt_count=? AND current_request.lease_until>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",op.requestId(),op.requestId(),imageNumber,op.journeyId(),source,op.scopedUserId(),op.requestId(),worker,epoch);
        if(changed!=1)throw new IllegalArgumentException("这次选择已经提交或已变化，请在刚才的结果中继续");
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("QUOTE_SELECTION_RESUMED",java.util.Map.of("sourceRequest",source,"imageNumber",imageNumber,"originalRequirementsPreserved",true));
        return rows.getFirst();
    }
    /** A planning failure is resumable only after this server-issued, lease-guarded marker. */
    public boolean markPlanningRetry(Operation op,String worker){
        int epoch=progressEpoch(op,worker);if(epoch<1)return false;
        return jdbc.update("UPDATE storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id SET r.progress_json=JSON_SET(COALESCE(r.progress_json,JSON_OBJECT()),'$.internalPlanningRetry',TRUE,'$.internalPlanningRetryRoot',COALESCE(JSON_UNQUOTE(JSON_EXTRACT(r.progress_json,'$.internalPlanningRetryRoot')),r.request_id)) WHERE r.journey_id=? AND r.request_id=? AND j.scoped_user_id=? AND r.status='RUNNING' AND r.lease_owner=? AND r.attempt_count=? AND r.lease_until>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",op.journeyId(),op.requestId(),op.scopedUserId(),worker,epoch)==1;
    }
    /** The browser supplies no prompt, asset or inferred parameters when retrying. */
    public String planningRetryPayload(Operation op,String worker,String source){
        if(!validId(source))throw new IllegalArgumentException("原请求无效，请使用原消息的重试按钮");
        var rows=jdbc.query("SELECT original.request_id,original.payload_json FROM storefront_web_request failed JOIN storefront_journeys j ON j.id=failed.journey_id JOIN storefront_web_request original ON original.journey_id=failed.journey_id AND original.request_id=JSON_UNQUOTE(JSON_EXTRACT(failed.progress_json,'$.internalPlanningRetryRoot')) WHERE failed.journey_id=? AND failed.request_id=? AND j.scoped_user_id=? AND failed.status='COMPLETE' AND JSON_EXTRACT(failed.progress_json,'$.internalPlanningRetry')=TRUE AND original.request_kind='MESSAGE' AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",(rs,n)->java.util.Map.of("root",rs.getString(1),"payload",rs.getString(2)),op.journeyId(),source,op.scopedUserId());
        if(rows.size()!=1)throw new IllegalArgumentException("原请求不可重试，或不属于当前账号和会话");
        var row=rows.getFirst();int epoch=progressEpoch(op,worker);
        int changed=epoch<1?0:jdbc.update("UPDATE storefront_web_request SET progress_json=JSON_SET(COALESCE(progress_json,JSON_OBJECT()),'$.internalPlanningRetryRoot',?) WHERE journey_id=? AND request_id=? AND status='RUNNING' AND lease_owner=? AND attempt_count=? AND lease_until>CURRENT_TIMESTAMP(6)",row.get("root"),op.journeyId(),op.requestId(),worker,epoch);
        if(changed!=1)throw new IllegalArgumentException("重试任务已变化，请稍后再试");
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("MESSAGE_RETRY_RESUMED",java.util.Map.of("sourceRequest",source,"originalRequest",row.get("root"),"samePayload",true));
        return row.get("payload");
    }
    public int progressEpoch(Operation op,String worker){
        try{var epochs=jdbc.query("SELECT attempt_count FROM storefront_web_request WHERE journey_id=? AND request_id=? AND status='RUNNING' AND lease_owner=?",(rs,n)->rs.getInt(1),op.journeyId(),op.requestId(),worker);return epochs.isEmpty()?-1:epochs.getFirst();}catch(RuntimeException unavailable){return -1;}
    }
    public void progress(Operation op,String worker,int epoch,com.example.ykdsummer.fashion.application.FashionPipelineProgress.Update update){
        if(epoch<1)return;
        String payload="CUTOUT_UNAVAILABLE".equals(update.stage())?serialize(java.util.Map.of("notice","单品图准备未完成，候选推荐可继续；需要搭配图时再处理。")):serialize(update);
        jdbc.update("UPDATE storefront_web_request r JOIN storefront_journeys j ON j.id=r.journey_id SET r.progress_json=JSON_MERGE_PATCH(COALESCE(r.progress_json,JSON_OBJECT()),CAST(? AS JSON)) WHERE r.journey_id=? AND r.request_id=? AND r.status='RUNNING' AND r.lease_owner=? AND r.attempt_count=? AND r.lease_until>CURRENT_TIMESTAMP(6) AND j.ended_at IS NULL AND j.expires_at>CURRENT_TIMESTAMP(6)",payload,op.journeyId(),op.requestId(),worker,epoch);
    }
    public List<OperationSnapshot> activeOperations(String journeyId) {
        return jdbc.query("""
                SELECT request_id, status, http_status, response_json, progress_json FROM storefront_web_request
                 WHERE journey_id = ? AND status IN ('QUEUED', 'RUNNING') AND request_kind NOT IN ('AUTO_BOARD','PHOTO_RESUME') ORDER BY created_at LIMIT 50
                """, (rs, row) -> {
            String raw = rs.getString(4);
            try {
                return new OperationSnapshot(rs.getString(1), rs.getString(2),
                        rs.getObject(3) == null ? null : rs.getInt(3), raw == null ? null : json.readTree(raw),rs.getString(5)==null?null:publicProgress(json.readTree(rs.getString(5))));
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Persisted storefront operation result is invalid", invalid);
            }
        }, journeyId);
    }

    /** Claim the oldest runnable operation for a journey; each journey has at most one active lease. */
    public Operation claimNext(String workerId, Duration lease) {
        return transactions.execute(ignored -> {
            List<Operation> found = jdbc.query("""
                    SELECT r.journey_id, r.request_id, r.request_kind, r.payload_json, j.scoped_user_id
                      FROM storefront_web_request r
                      JOIN storefront_journeys j ON j.id = r.journey_id
                     WHERE r.status = 'QUEUED' AND j.ended_at IS NULL AND j.expires_at > CURRENT_TIMESTAMP(6)
                       AND NOT EXISTS (
                           SELECT 1 FROM storefront_web_request running
                            WHERE running.journey_id = r.journey_id AND running.status = 'RUNNING'
                       )
                       AND NOT EXISTS (
                           SELECT 1 FROM storefront_web_request earlier
                            WHERE earlier.journey_id = r.journey_id
                              AND earlier.status IN ('QUEUED', 'RUNNING')
                              AND earlier.request_kind <> 'AUTO_BOARD'
                              AND (r.request_kind = 'AUTO_BOARD' OR earlier.created_at < r.created_at
                                   OR (earlier.created_at = r.created_at AND earlier.request_id < r.request_id))
                       )
                       AND (r.lease_until IS NULL OR r.lease_until < CURRENT_TIMESTAMP(6))
                     ORDER BY r.created_at, r.request_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, (rs, row) -> new Operation(rs.getString(1), rs.getString(2), rs.getString(3),
                    rs.getString(4), rs.getString(5)));
            if (found.isEmpty()) return null;
            Operation operation = found.get(0);
            int changed = jdbc.update("""
                    UPDATE storefront_web_request
                       SET status = 'RUNNING', lease_owner = ?,
                           lease_until = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6)),
                           attempt_count = attempt_count + 1
                     WHERE journey_id = ? AND request_id = ? AND status = 'QUEUED'
                    """, workerId, Math.max(30, lease.toSeconds()), operation.journeyId(), operation.requestId());
            return changed == 1 ? operation : null;
        });
    }

    public void renewLeases(String workerId, Duration lease) {
        jdbc.update("""
                UPDATE storefront_web_request
                   SET lease_until = TIMESTAMPADD(SECOND, ?, CURRENT_TIMESTAMP(6))
                 WHERE lease_owner = ? AND status = 'RUNNING'
                """, Math.max(30, lease.toSeconds()), workerId);
    }

    public void release(Operation operation, String workerId) {
        jdbc.update("""
                UPDATE storefront_web_request
                   SET status = 'QUEUED', lease_owner = NULL, lease_until = NULL
                 WHERE journey_id = ? AND request_id = ? AND status = 'RUNNING' AND lease_owner = ?
                """, operation.journeyId(), operation.requestId(), workerId);
    }

    public record BoardPayload(String identity, long deadlineMillis) { }

    public static String boardRequestId(String requestId) {
        return UUID.nameUUIDFromBytes((requestId + ":board").getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Called inside selection completion, so acknowledgement and durable continuation commit together. */
    private void enqueueBoard(Operation operation, String identity) {
        jdbc.update("""
                UPDATE storefront_web_request SET status='COMPLETE', http_status=200,
                    response_json='{"superseded":true}', lease_owner=NULL, lease_until=NULL
                WHERE journey_id=? AND request_kind='AUTO_BOARD' AND status='QUEUED'
                """, operation.journeyId());
        var payload = new BoardPayload(identity, Instant.now().plusSeconds(180).toEpochMilli());
        jdbc.update("""
                INSERT IGNORE INTO storefront_web_request
                (journey_id,request_id,request_kind,request_hash,status,payload_json)
                VALUES (?,?,'AUTO_BOARD',?,'QUEUED',?)
                """, operation.journeyId(), boardRequestId(operation.requestId()), identity, serialize(payload));
    }

    public void deferBoard(Operation operation, String workerId) {
        jdbc.update("""
                UPDATE storefront_web_request SET status='QUEUED',lease_owner=NULL,
                    lease_until=TIMESTAMPADD(SECOND,2,CURRENT_TIMESTAMP(6))
                WHERE journey_id=? AND request_id=? AND request_kind='AUTO_BOARD'
                    AND status='RUNNING' AND lease_owner=?
                """, operation.journeyId(), operation.requestId(), workerId);
    }

    public OperationSnapshot latestBoard(String journeyId, String identity) {
        if (identity == null || identity.isBlank()) return null;
        var ids = jdbc.query("""
                SELECT request_id FROM storefront_web_request
                WHERE journey_id=? AND request_kind='AUTO_BOARD' AND request_hash=?
                    AND NOT EXISTS (SELECT 1 FROM storefront_web_request selecting
                        WHERE selecting.journey_id=storefront_web_request.journey_id
                            AND selecting.request_kind='SELECT' AND selecting.status IN ('QUEUED','RUNNING'))
                ORDER BY created_at DESC,request_id DESC LIMIT 1
                """, (rs,n)->rs.getString(1),journeyId,identity);
        if (ids.isEmpty()) return null;
        var snapshot = operation(journeyId,ids.getFirst());
        return snapshot.response()!=null && snapshot.response().path("superseded").asBoolean() ? null : snapshot;
    }

    public boolean boardPublicationAllowed(Operation operation) {
        Integer count = jdbc.queryForObject("""
                SELECT COUNT(*) FROM storefront_journeys j
                WHERE j.id=? AND j.scoped_user_id=? AND j.ended_at IS NULL
                    AND j.expires_at>CURRENT_TIMESTAMP(6)
                    AND NOT EXISTS (SELECT 1 FROM storefront_web_request r
                        WHERE r.journey_id=j.id AND r.request_kind='SELECT' AND r.status='QUEUED')
                """,Integer.class,operation.journeyId(),operation.scopedUserId());
        return count != null && count == 1;
    }

    public void discardBoard(Operation operation, String workerId) {
        jdbc.update("""
                UPDATE storefront_web_request SET status='COMPLETE',http_status=200,
                    response_json='{"superseded":true}',lease_owner=NULL,lease_until=NULL
                WHERE journey_id=? AND request_id=? AND status='RUNNING' AND lease_owner=?
                """,operation.journeyId(),operation.requestId(),workerId);
    }

    /** A queued replacement is only a proposal: retain the old continuation if replacement is rejected. */
    public void deferOrDiscardBoard(Operation operation,String workerId) {
        Integer active=jdbc.queryForObject("""
                SELECT COUNT(*) FROM storefront_journeys WHERE id=? AND scoped_user_id=?
                    AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6)
                """,Integer.class,operation.journeyId(),operation.scopedUserId());
        if(active!=null&&active==1)deferBoard(operation,workerId);
        else discardBoard(operation,workerId);
    }

    /** Result JSON and timeline are committed together and can be replayed after a browser reconnect. */
    public void completeOperation(Operation operation, String workerId, int httpStatus, Object response,
                                  Object assistantTimeline) {
        completeOperation(operation, workerId, httpStatus, response, assistantTimeline, WorkflowTransition.none());
    }

    /** Atomically commits the reply and its durable workflow transition. */
    public void completeOperation(Operation operation, String workerId, int httpStatus, Object response,
                                  Object assistantTimeline, WorkflowTransition transition) {
        completeOperation(operation,workerId,httpStatus,response,assistantTimeline,transition,"");
    }

    public void completeOperation(Operation operation, String workerId, int httpStatus, Object response,
                                  Object assistantTimeline, WorkflowTransition transition, String boardIdentity) {
        String responseJson = serialize(operationResponse(operation,response));
        String assistantJson = serialize(assistantTimeline);
        WorkflowTransition safeTransition = transition == null ? WorkflowTransition.none() : transition;
        transactions.executeWithoutResult(ignored -> {
            if ("AUTO_BOARD".equals(operation.kind())) {
                jdbc.queryForObject("SELECT id FROM storefront_journeys WHERE id=? FOR UPDATE",String.class,operation.journeyId());
                if (!boardPublicationAllowed(operation)) { deferOrDiscardBoard(operation,workerId); return; }
            }
            int changed = jdbc.update("""
                    UPDATE storefront_web_request SET status = ?, http_status = ?, response_json = ?,
                           lease_owner = NULL, lease_until = NULL
                     WHERE journey_id = ? AND request_id = ? AND status = 'RUNNING' AND lease_owner = ?
                       AND (request_kind <> 'AUTO_BOARD' OR lease_until > CURRENT_TIMESTAMP(6))
                    """, httpStatus < 500 ? "COMPLETE" : "FAILED", httpStatus, responseJson,
                    operation.journeyId(), operation.requestId(), workerId);
            if (changed != 1) throw new IllegalStateException("Storefront operation lease was lost");
            if (!boardIdentity.isBlank()) enqueueBoard(operation, boardIdentity);
            jdbc.update("""
                    INSERT INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                    VALUES (?, ?, 'assistant', ?)
                    ON DUPLICATE KEY UPDATE payload_json = VALUES(payload_json)
                    """, operation.journeyId(), operation.requestId(), assistantJson);
            if (safeTransition.kind() == WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO) {
                if (safeTransition.outfitFingerprint().isBlank()) {
                    throw new IllegalArgumentException("Cannot wait for a try-on photo without a selected outfit");
                }
                jdbc.update("""
                        INSERT INTO storefront_pending_workflows
                          (journey_id, action_code, source_request_id, outfit_fingerprint, expires_at)
                        VALUES (?, ?, ?, ?, TIMESTAMPADD(MINUTE, 20, CURRENT_TIMESTAMP(6)))
                        ON DUPLICATE KEY UPDATE action_code = VALUES(action_code),
                          source_request_id = VALUES(source_request_id),
                          outfit_fingerprint = VALUES(outfit_fingerprint), expires_at = VALUES(expires_at)
                        """, operation.journeyId(), safeTransition.actionCode(), operation.requestId(),
                        safeTransition.outfitFingerprint());
            } else if (safeTransition.kind() == WorkflowTransitionKind.CLEAR) {
                jdbc.update("DELETE FROM storefront_pending_workflows WHERE journey_id = ?", operation.journeyId());
            }
            if(outfitHistory!=null&&httpStatus<400&&safeTransition.kind()==WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO)
                outfitHistory.capture(operation,assistantJson);
            if(plans!=null&&httpStatus<400&&safeTransition.kind()==WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO)
                plans.boardCommitted(operation.journeyId(),operation.scopedUserId(),operation.requestId(),safeTransition.actionCode(),safeTransition.outfitFingerprint());
            if(actionContexts!=null&&httpStatus<400)actionContexts.capture(operation,assistantJson);
        });
        try{
            if("AUTO_BOARD".equals(operation.kind())){
                var saved=jdbc.queryForObject("SELECT response_json FROM storefront_web_request WHERE journey_id=? AND request_id=?",String.class,operation.journeyId(),operation.requestId());
                if(saved==null||!json.readTree(saved).equals(json.readTree(responseJson))){
                    com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RESPONSE_NOT_PUBLISHED",java.util.Map.of("state","DEFERRED_OR_SUPERSEDED","requestId",operation.requestId()));return;
                }
            }
        var diagnosticReply=json.valueToTree(response);var visible=diagnosticReply.has("reply")?diagnosticReply.path("reply"):diagnosticReply;
        int cards=visible.path("attachments").size();
        String outcome=com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome();
        if("UNCLASSIFIED".equals(outcome))outcome=httpStatus>=400?"REQUEST_REJECTED":cards>0?"RESULTS_RETURNED":"REPLY_RETURNED";
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.outcome(outcome);
        com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.record("RESPONSE_COMMITTED",java.util.Map.of("state",httpStatus<400?"COMPLETE":"FAILED","businessOutcome",outcome,"httpStatus",httpStatus,"attachmentCount",cards,"responseHash",com.example.ykdsummer.ai.orchestration.PipelineDiagnostics.hash(responseJson)));

        }catch(Exception auditFailure){org.slf4j.LoggerFactory.getLogger("PIPELINE_TRACE").warn("Response diagnostic unavailable request={} type={}",operation.requestId(),auditFailure.getClass().getSimpleName());}

    }
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}

    public PendingWorkflow pendingTryOnPhoto(String journeyId) {
        return jdbc.query("""
                SELECT action_code, source_request_id, outfit_fingerprint FROM storefront_pending_workflows
                 WHERE journey_id = ? AND expires_at > CURRENT_TIMESTAMP(6)
                """, rs -> rs.next() ? new PendingWorkflow(rs.getString(1), rs.getString(2), rs.getString(3)) : null,
                journeyId);
    }

    public boolean pendingTryOnPhoto(String journeyId, String sourceRequestId) {
        PendingWorkflow pending = pendingTryOnPhoto(journeyId);
        return pending != null && (pending.actionCode().equals("TRY_ON_SELECTED_OUTFIT")
                || pending.actionCode().equals("TRY_ON_TEMPORARY_OUTFIT") || pending.actionCode().equals("TRY_ON_SINGLE"))
                && pending.sourceRequestId().equals(sourceRequestId == null ? "" : sourceRequestId.strip());
    }

    public void complete(String journeyId, String requestId, int httpStatus, Object response,
                         Object userTimeline, Object assistantTimeline) {
        String responseJson = serialize(response);
        String userJson = serialize(userTimeline);
        String assistantJson = serialize(assistantTimeline);
        transactions.executeWithoutResult(ignored -> {
            int changed = jdbc.update("""
                    UPDATE storefront_web_request SET status = ?, http_status = ?, response_json = ?
                     WHERE journey_id = ? AND request_id = ? AND status = 'RUNNING'
                    """, httpStatus < 500 ? "COMPLETE" : "FAILED", httpStatus, responseJson,
                    journeyId, requestId);
            if (changed != 1) throw new IllegalStateException("Storefront request state changed unexpectedly");
            jdbc.update("""
                    INSERT IGNORE INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                    VALUES (?, ?, 'user', ?)
                    """, journeyId, requestId, userJson);
            jdbc.update("""
                    INSERT INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                    VALUES (?, ?, 'assistant', ?)
                    """, journeyId, requestId, assistantJson);
        });
    }

    public void recordUser(String journeyId, String requestId, Object userTimeline) {
        jdbc.update("""
                INSERT IGNORE INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                VALUES (?, ?, 'user', ?)
                """, journeyId, requestId, serialize(userTimeline));
    }

    public void saveDraftUser(String journeyId, String requestId, Object userTimeline) {
        jdbc.update("""
                INSERT INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                VALUES (?, ?, 'user', ?)
                ON DUPLICATE KEY UPDATE payload_json = VALUES(payload_json)
                """, journeyId, requestId, serialize(userTimeline));
    }

    /** Ambiguous work must be reconciled before retry; running it again may duplicate an image job. */
    @Scheduled(initialDelay = 30000, fixedDelay = 30000)
    public void reconcileStaleRequests() { markStaleUnknown(Instant.now()); }

    public int markStaleUnknown(Instant now) {
        Instant cutoff = now.minus(Duration.ofMinutes(15));
        return transactions.execute(ignored -> {
            List<String[]> expiredQueued = jdbc.query("""
                    SELECT r.journey_id, r.request_id FROM storefront_web_request r
                      JOIN storefront_journeys j ON j.id = r.journey_id
                     WHERE r.status = 'QUEUED'
                       AND (j.ended_at IS NOT NULL OR j.expires_at <= ?)
                     FOR UPDATE
                    """, (rs, row) -> new String[]{rs.getString(1), rs.getString(2)},
                    java.sql.Timestamp.from(now));
            for (String[] item : expiredQueued) {
                String message = "本次体验已结束，尚未开始的操作已停止。";
                jdbc.update("""
                        UPDATE storefront_web_request
                           SET status = 'UNKNOWN', http_status = 410, response_json = ?
                         WHERE journey_id = ? AND request_id = ? AND status = 'QUEUED'
                        """, serialize(new StorefrontAgentController.ErrorView("JOURNEY_ENDED", message)),
                        item[0], item[1]);
                jdbc.update("""
                        INSERT IGNORE INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                        VALUES (?, ?, 'assistant', ?)
                        """, item[0], item[1], serialize(new StorefrontAgentController.TimelineMessage(
                                "assistant", message, List.of(), List.of(), "体验已结束")));
            }
            List<String[]> stale = jdbc.query("""
                    SELECT journey_id, request_id FROM storefront_web_request
                    WHERE status = 'RUNNING' AND ((lease_owner IS NOT NULL AND lease_until < ?)
                         OR (lease_owner IS NULL AND updated_at < ?)) FOR UPDATE
                    """, (rs, row) -> new String[]{rs.getString(1), rs.getString(2)},
                    java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(cutoff));
            for (String[] item : stale) {
                // Composition is local and idempotent; supplier generation remains in its existing task.
                int restored = jdbc.update("""
                        UPDATE storefront_web_request SET status='QUEUED',lease_owner=NULL,lease_until=NULL
                        WHERE journey_id=? AND request_id=? AND status='RUNNING' AND request_kind='AUTO_BOARD'
                        """,item[0],item[1]);
                if(restored==1)continue;
                var response = new StorefrontAgentController.ErrorView("REQUEST_UNKNOWN",
                        "这次操作的结果暂时无法确认。当前对话已保留，请稍后查询或继续描述需求");
                jdbc.update("""
                        UPDATE storefront_web_request SET status = 'UNKNOWN', http_status = 503, response_json = ?,
                               lease_owner = NULL, lease_until = NULL
                        WHERE journey_id = ? AND request_id = ? AND status = 'RUNNING'
                        """, serialize(response), item[0], item[1]);
                jdbc.update("""
                        INSERT IGNORE INTO storefront_web_timeline (journey_id, request_id, role, payload_json)
                        VALUES (?, ?, 'assistant', ?)
                        """, item[0], item[1], serialize(new StorefrontAgentController.TimelineMessage(
                                "assistant", response.message(), List.of(), List.of(), "状态待确认")));
            }
            return stale.size() + expiredQueued.size();
        });
    }

    public List<JsonNode> timeline(String journeyId) {
        return jdbc.query("""
                SELECT recent.payload_json, recent.request_kind, recent.id, recent.request_id, recent.created_at FROM (
                  SELECT t.id, t.journey_id, t.request_id, t.role, t.payload_json, t.created_at, r.request_kind
                    FROM storefront_web_timeline t
                    LEFT JOIN storefront_web_request r
                      ON r.journey_id = t.journey_id AND r.request_id = t.request_id
                   WHERE t.journey_id = ? ORDER BY t.id DESC LIMIT 200
                ) recent ORDER BY recent.id ASC
                """, (rs, row) -> {
            try {
                JsonNode message = json.readTree(rs.getString(1));
                if (message instanceof ObjectNode object) {
                    object.put("timelineId", rs.getLong(3));
                    object.put("requestId", rs.getString(4));
                    object.put("createdAt", rs.getTimestamp(5).toInstant().toString());
                }
                if ("WORKFLOW".equals(rs.getString(2)) && message instanceof ObjectNode object
                        && "user".equals(object.path("role").asText())) {
                    object.put("text", LocalChatWorkflowActionService.displayLabel(object.path("text").asText()));
                }
                return message;
            }
            catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Persisted storefront timeline is invalid", invalid);
            }
        }, journeyId);
    }

    /** Resolve only receipts belonging to this user AND this journey, never the user's current selection. */
    public java.util.Map<String, String> eventOrigins(String journeyId, String userId, List<String> taskIds) {
        if (taskIds.isEmpty()) return java.util.Map.of();
        var parameters = new java.util.ArrayList<Object>(List.of(journeyId, userId, userId));
        parameters.addAll(taskIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(taskIds.size(), "?"));
        var origins = new java.util.HashMap<String, String>();
        jdbc.query("""
                SELECT receipt.task_id, receipt.request_id
                  FROM agent_plan_receipts receipt
                  JOIN agent_plans plan ON plan.plan_id = receipt.plan_id
                  JOIN storefront_web_request request ON request.journey_id = plan.journey_id
                       AND request.request_id = receipt.request_id
                 WHERE plan.journey_id = ? AND receipt.scoped_user_id = ?
                   AND plan.scoped_user_id = ? AND receipt.task_id IN (
                """ + placeholders + ")", (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                origins.put(rs.getString(1), rs.getString(2)), parameters.toArray());
        return java.util.Map.copyOf(origins);
    }

    /** Session-only recommendation feedback reconstructed from durable workflow events, never a member profile. */
    public String sessionFeedbackContext(String journeyId) {
        Integer acceptedDislikes = jdbc.query("""
                SELECT t.payload_json, r.status, r.http_status, r.response_json
                  FROM storefront_web_timeline t
                  JOIN storefront_web_request r
                    ON r.journey_id = t.journey_id AND r.request_id = t.request_id
                 WHERE t.journey_id = ? AND t.role = 'user' AND r.request_kind = 'WORKFLOW'
                 ORDER BY t.id
                """, rs -> {
            int count = 0;
            while (rs.next()) {
                if (!"COMPLETE".equals(rs.getString(2)) || rs.getObject(3) == null || rs.getInt(3) >= 400) {
                    continue;
                }
                try {
                    JsonNode message = json.readTree(rs.getString(1));
                    if (!"WORKFLOW:DISLIKE".equals(message.path("meta").asText())) continue;
                    JsonNode response = json.readTree(rs.getString(4));
                    if (response.path("accepted").asBoolean(false)) count++;
                } catch (JsonProcessingException invalid) {
                    throw new IllegalStateException("Persisted storefront feedback is invalid", invalid);
                }
            }
            return count;
        }, journeyId);
        int dislikes = acceptedDislikes == null ? 0 : acceptedDislikes;
        if (dislikes == 0) return "";
        return "[可信门店本轮反馈：用户在本次会话中明确点过“不喜欢这套”（累计 " + dislikes + " 次）。"
                + "下一次推荐请换一套，并结合当前候选会话继续处理；不要仅凭这条反馈推断用户讨厌某种颜色、版型或风格；"
                + "只把它用于当前门店会话，不写入长期会员偏好。]";
    }

    public static String fingerprint(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    private String serialize(Object value) {
        try { return json.writeValueAsString(value); }
        catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Storefront response cannot be serialized", invalid);
        }
    }

    static Object operationResponse(Operation operation,Object response){
        if("MESSAGE_RETRY".equals(operation.kind())&&response instanceof com.example.ykdsummer.localchat.LocalChatController.MessageView view)
            return new StorefrontAgentController.WorkflowView(true,view.text(),view,view.actions());
        return response;
    }
    private static boolean validId(String id) {
        if (id == null) return false;
        try { return UUID.fromString(id).toString().equals(id); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    public enum State { NEW, REPLAY, RUNNING, CONFLICT, INVALID }
    public enum WorkflowTransitionKind { NONE, AWAIT_TRY_ON_PHOTO, CLEAR }
    public record WorkflowTransition(WorkflowTransitionKind kind, String outfitFingerprint, String actionCode) {
        public WorkflowTransition(WorkflowTransitionKind kind, String outfitFingerprint) {
            this(kind, outfitFingerprint, "TRY_ON_SELECTED_OUTFIT");
        }
        public WorkflowTransition {
            kind = kind == null ? WorkflowTransitionKind.NONE : kind;
            outfitFingerprint = outfitFingerprint == null ? "" : outfitFingerprint.strip();
            actionCode = actionCode == null || actionCode.isBlank() ? "TRY_ON_SELECTED_OUTFIT" : actionCode.strip();
        }
        public static WorkflowTransition none() {
            return new WorkflowTransition(WorkflowTransitionKind.NONE, "", "TRY_ON_SELECTED_OUTFIT");
        }
        public static WorkflowTransition awaitTryOnPhoto(String fingerprint) {
            return awaitTryOnPhoto("TRY_ON_SELECTED_OUTFIT", fingerprint);
        }
        public static WorkflowTransition awaitTryOnPhoto(String actionCode, String fingerprint) {
            if (!"TRY_ON_SELECTED_OUTFIT".equals(actionCode)
                    && !"TRY_ON_TEMPORARY_OUTFIT".equals(actionCode) && !"TRY_ON_SINGLE".equals(actionCode)) {
                throw new IllegalArgumentException("Unsupported try-on workflow action");
            }
            return new WorkflowTransition(WorkflowTransitionKind.AWAIT_TRY_ON_PHOTO, fingerprint, actionCode);
        }
        public static WorkflowTransition clear() {
            return new WorkflowTransition(WorkflowTransitionKind.CLEAR, "", "TRY_ON_SELECTED_OUTFIT");
        }
    }
    public record PendingWorkflow(String actionCode, String sourceRequestId, String outfitFingerprint) { }
    public record OperationSnapshot(String requestId, String state, Integer httpStatus, JsonNode response,JsonNode progress) {
        public OperationSnapshot(String requestId,String state,Integer httpStatus,JsonNode response){this(requestId,state,httpStatus,response,null);}
    }
    public record Operation(String journeyId, String requestId, String kind, String payloadJson, String scopedUserId) { }
    public record Claim(State state, ResponseEntity<?> replay) {
        public ResponseEntity<?> reject() {
            return switch (state) {
                case REPLAY -> replay;
                case RUNNING -> ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new StorefrontAgentController.ErrorView("REQUEST_RUNNING", "正在处理，请稍后用同一请求编号查询"));
                case CONFLICT -> ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new StorefrontAgentController.ErrorView("REQUEST_CONFLICT", "请求编号已用于其他内容"));
                case INVALID -> ResponseEntity.badRequest()
                        .body(new StorefrontAgentController.ErrorView("INVALID_REQUEST_ID", "请求编号无效"));
                case NEW -> throw new IllegalStateException("New request cannot be rejected");
            };
        }
    }
}
