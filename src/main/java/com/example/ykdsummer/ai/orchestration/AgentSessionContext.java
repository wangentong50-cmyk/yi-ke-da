package com.example.ykdsummer.ai.orchestration;

import com.example.ykdsummer.ai.service.LlmToolRoutePlanner;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;

/**
 * 请求级会话上下文，通过 ThreadLocal 在工具方法间传递 userId/sessionId。
 *
 * <p>{@code ILinkReplyService} 在调用 gateway 前设置，工具方法内通过
 * {@link #currentUserId()} / {@link #currentSessionId()} 获取，调用结束后清除。</p>
 */
public final class AgentSessionContext {

    /**
     * Internal workflow blocks are appended as indented text blocks by a few
     * context providers.  Matching only "\n[内部" lets the indentation leak
     * into the routing request, where words such as "加入衣橱" can be mistaken
     * for the user's current command.
     */
    private static final Pattern INTERNAL_WORKFLOW_MARKER =
            Pattern.compile("\\n\\s*(?:\\[内部|\\[只读恢复上下文\\])");

    private static final ThreadLocal<String> userIdHolder = new ThreadLocal<>();
    private static final ThreadLocal<String> sessionIdHolder = new ThreadLocal<>();
    private static final ThreadLocal<String> requestHolder = new ThreadLocal<>();
    private static final ThreadLocal<String> policyRequestHolder = new ThreadLocal<>();
    private static final ThreadLocal<String> originalUserRequestHolder = new ThreadLocal<>();
    private static final ThreadLocal<LlmToolRoutePlanner.Plan> routePlanHolder = new ThreadLocal<>();
    private static final ThreadLocal<Set<String>> currentImageHashesHolder = new ThreadLocal<>();

    private AgentSessionContext() { }

    public static void set(String userId, String sessionId) {
        set(userId, sessionId, "");
    }

    public static void set(String userId, String sessionId, String request) {
        userIdHolder.set(userId);
        sessionIdHolder.set(sessionId);
        requestHolder.set(request == null ? "" : request);
        policyRequestHolder.set(request == null ? "" : request);
    }

    /** Backend-only request after inherited, non-user-visible constraints are attached. */
    public static void setPolicyRequest(String request) {
        policyRequestHolder.set(request == null ? "" : request);
    }

    /** The unmodified user sentence for policy gates that must survive prompt compression. */
    public static void setOriginalUserRequest(String request) {
        originalUserRequestHolder.set(request == null ? "" : request);
    }

    /** Stores the validated semantic plan for the current turn. */
    public static void setRoutePlan(LlmToolRoutePlanner.Plan plan) {
        if (plan == null) {
            routePlanHolder.remove();
        } else {
            routePlanHolder.set(plan);
        }
    }

    public static LlmToolRoutePlanner.Plan currentRoutePlan() {
        return routePlanHolder.get();
    }

    /** Exact source-image hashes supplied in this model turn, for stale-reference checks. */
    public static void setCurrentImageHashes(Set<String> hashes) {
        if (hashes == null || hashes.isEmpty()) currentImageHashesHolder.remove();
        else currentImageHashesHolder.set(Set.copyOf(hashes));
    }

    public static Set<String> currentImageHashes() {
        Set<String> hashes = currentImageHashesHolder.get();
        return hashes == null ? Set.of() : hashes;
    }

    public static void clearRoutePlan() {
        routePlanHolder.remove();
        currentImageHashesHolder.remove();
    }

    public static String originalUserRequest() {
        String request = originalUserRequestHolder.get();
        return request == null ? "" : request;
    }

    public static void clearOriginalUserRequest() {
        originalUserRequestHolder.remove();
    }

    /** Full backend policy request; unlike currentRequest(), this retains private policy markers. */
    public static String currentPolicyRequest() {
        String request = policyRequestHolder.get();
        return request == null ? "" : request;
    }

    /** Captures the current user scope for an explicitly delegated read-only task. */
    public static Snapshot snapshot() {
        return new Snapshot(userIdHolder.get(), sessionIdHolder.get(), requestHolder.get(),
                policyRequestHolder.get(), routePlanHolder.get());
    }

    /** Installs a captured scope and restores the previous scope when closed. */
    public static Scope open(Snapshot snapshot) {
        Snapshot previous = snapshot();
        if (snapshot == null) {
            clear();
        } else {
            set(snapshot.userId(), snapshot.sessionId(), snapshot.request());
            setPolicyRequest(snapshot.policyRequest() == null ? snapshot.request() : snapshot.policyRequest());
            setRoutePlan(snapshot.routePlan());
        }
        return new Scope(previous);
    }

    public static String currentUserId() {
        String id = userIdHolder.get();
        return id != null ? id : "anonymous";
    }

    public static String currentSessionId() {
        String id = sessionIdHolder.get();
        return id != null ? id : "tool";
    }

    /** The current user request, available only during synchronous tool execution. */
    public static String currentRequest() {
        String request = requestHolder.get();
        if (request == null) return "";
        Matcher marker = INTERNAL_WORKFLOW_MARKER.matcher(request);
        int internalContext = marker.find() ? marker.start() : -1;
        return (internalContext < 0 ? request : request.substring(0, internalContext)).strip();
    }

    public static void clear() {
        userIdHolder.remove();
        sessionIdHolder.remove();
        requestHolder.remove();
        policyRequestHolder.remove();
        originalUserRequestHolder.remove();
        routePlanHolder.remove();
        currentImageHashesHolder.remove();
    }

    public record Snapshot(
            String userId,
            String sessionId,
            String request,
            String policyRequest,
            LlmToolRoutePlanner.Plan routePlan
    ) {
        public Snapshot(String userId, String sessionId, String request) {
            this(userId, sessionId, request, request, null);
        }

        public Snapshot(String userId, String sessionId, String request, String policyRequest) {
            this(userId, sessionId, request, policyRequest, null);
        }
    }

    public static final class Scope implements AutoCloseable {
        private final Snapshot previous;
        private boolean closed;

        private Scope(Snapshot previous) {
            this.previous = previous;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            if (previous.userId() == null && previous.sessionId() == null && previous.request() == null
                    && previous.policyRequest() == null && previous.routePlan() == null) {
                clear();
            } else {
                set(previous.userId(), previous.sessionId(), previous.request());
                setPolicyRequest(previous.policyRequest() == null ? previous.request() : previous.policyRequest());
                setRoutePlan(previous.routePlan());
            }
        }
    }
}
