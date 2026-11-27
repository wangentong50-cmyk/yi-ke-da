package com.example.ykdsummer.ai.model;

/** Structured proof that a tool created or queried durable state during the current Agent turn. */
public record ToolExecutionEvidence(String kind, String toolName, String state, int count) {
    public ToolExecutionEvidence {
        kind = safe(kind);
        toolName = safe(toolName);
        state = safe(state);
        count = Math.max(0, count);
    }

    public boolean provesTask() {
        // A status lookup with zero rows is still a valid, truthful read: it
        // proves that no matching task exists. Only creation requires a
        // positive count.
        return "TASK_STATUS_READ".equals(kind)
                || (count > 0 && "TASK_CREATED".equals(kind));
    }

    public boolean provesRetrieval() {
        // A completed search with zero hits is still proof that the data source
        // was queried. count represents result size, not execution success.
        return "RETRIEVAL_COMPLETED".equals(kind);
    }

    public boolean provesStateChange() {
        return count > 0 && "STATE_CHANGED".equals(kind);
    }

    public boolean provesReview() {
        return count > 0 && "REVIEW_COMPLETED".equals(kind);
    }

    public static ToolExecutionEvidence taskCreated(String toolName, String state, int count) {
        return new ToolExecutionEvidence("TASK_CREATED", toolName, state, count);
    }
    public static ToolExecutionEvidence taskRejected(String toolName,String code){return new ToolExecutionEvidence("TASK_REJECTED",toolName,code,0);}

    public static ToolExecutionEvidence taskStatusRead(String toolName, String state, int count) {
        return new ToolExecutionEvidence("TASK_STATUS_READ", toolName, state, count);
    }

    public static ToolExecutionEvidence retrievalCompleted(String toolName, String state, int count) {
        return new ToolExecutionEvidence("RETRIEVAL_COMPLETED", toolName, state, count);
    }

    /** Source comes from server-owned selected garments, never the model's requested source. */
    public static ToolExecutionEvidence sourceVerified(String toolName,String source,int count){
        return new ToolExecutionEvidence("SOURCE_VERIFIED",toolName,source,count);
    }
    public static ToolExecutionEvidence stateChanged(String toolName, String state, int count) {
        return new ToolExecutionEvidence("STATE_CHANGED", toolName, state, count);
    }

    public static ToolExecutionEvidence imageInspected(String toolName) {
        return new ToolExecutionEvidence("IMAGE_INSPECTED", toolName, "SUCCEEDED", 1);
    }

    public static ToolExecutionEvidence reviewCompleted(String toolName) {
        return new ToolExecutionEvidence("REVIEW_COMPLETED", toolName, "SUCCEEDED", 1);
    }

    public static ToolExecutionEvidence reviewCompleted(String toolName, String state) {
        return new ToolExecutionEvidence("REVIEW_COMPLETED", toolName,
                state == null || state.isBlank() ? "SUCCEEDED" : state, 1);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }
}
