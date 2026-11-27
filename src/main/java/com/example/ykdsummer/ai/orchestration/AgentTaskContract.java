package com.example.ykdsummer.ai.orchestration;

import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable contract for a parent Agent or a bounded child task.
 *
 * <p>A child receives the intersection of the parent's tools and its own role
 * policy. This is a capability contract, not a model prompt: a child cannot
 * ask the model to grant itself a write tool or invent an evidence reference.
 * Runtime execution still needs to pass the resulting tool set to the normal
 * route selector and tool-calling manager.</p>
 */
public record AgentTaskContract(
        String taskId,
        String parentTaskId,
        Role role,
        Set<String> allowedTools,
        Set<String> evidenceIds,
        int depth,
        int maxModelRequests,
        int maxToolRounds,
        Instant deadline
) {
    public static final int MAX_CHILD_DEPTH = 1;

    public AgentTaskContract {
        taskId = required(taskId, "taskId");
        role = Objects.requireNonNull(role, "role");
        allowedTools = immutableKnownTools(allowedTools);
        evidenceIds = immutableIds(evidenceIds, "evidenceIds");
        if (depth < 0 || depth > MAX_CHILD_DEPTH) {
            throw new IllegalArgumentException("unsupported Agent task depth: " + depth);
        }
        if (depth == 0 && role != Role.MAIN_AGENT) {
            throw new IllegalArgumentException("only the root Agent task may use MAIN_AGENT role");
        }
        if (depth > 0 && role == Role.MAIN_AGENT) {
            throw new IllegalArgumentException("child Agent task cannot use MAIN_AGENT role");
        }
        if (depth == 0 && parentTaskId != null) {
            throw new IllegalArgumentException("root Agent task cannot have a parentTaskId");
        }
        if (depth > 0) required(parentTaskId, "parentTaskId");
        if (maxModelRequests < 1) throw new IllegalArgumentException("maxModelRequests must be positive");
        if (maxToolRounds < 0) throw new IllegalArgumentException("maxToolRounds must not be negative");
        Objects.requireNonNull(deadline, "deadline");
        validateRoleRisk(role, allowedTools);
    }

    public static AgentTaskContract root(
            String taskId,
            Set<String> allowedTools,
            Set<String> evidenceIds,
            int maxModelRequests,
            int maxToolRounds,
            Instant deadline
    ) {
        return new AgentTaskContract(
                taskId, null, Role.MAIN_AGENT, allowedTools, evidenceIds,
                0, maxModelRequests, maxToolRounds, deadline);
    }

    public static AgentTaskContract child(
            AgentTaskContract parent,
            String taskId,
            Role role,
            Set<String> requestedTools,
            Set<String> requestedEvidenceIds,
            int maxModelRequests,
            int maxToolRounds,
            Instant deadline
    ) {
        Objects.requireNonNull(parent, "parent");
        if (parent.depth() >= MAX_CHILD_DEPTH) {
            throw new IllegalArgumentException("nested child Agent delegation is not allowed");
        }
        Set<String> childTools = immutableKnownTools(requestedTools);
        Set<String> childEvidence = immutableIds(requestedEvidenceIds, "requestedEvidenceIds");
        if (!parent.allowedTools().containsAll(childTools)) {
            throw new IllegalArgumentException("child tools exceed parent authority");
        }
        if (!parent.evidenceIds().containsAll(childEvidence)) {
            throw new IllegalArgumentException("child evidence exceeds parent evidence");
        }
        if (maxModelRequests > parent.maxModelRequests()
                || maxToolRounds > parent.maxToolRounds()) {
            throw new IllegalArgumentException("child budget exceeds parent budget");
        }
        if (deadline == null || deadline.isAfter(parent.deadline())) {
            throw new IllegalArgumentException("child deadline must not exceed parent deadline");
        }
        return new AgentTaskContract(
                taskId, parent.taskId(), role, childTools, childEvidence,
                parent.depth() + 1, maxModelRequests, maxToolRounds, deadline);
    }

    public boolean permitsTool(String toolName) {
        return toolName != null && allowedTools.contains(toolName);
    }

    private static void validateRoleRisk(Role role, Set<String> tools) {
        for (String tool : tools) {
            AgentToolCatalog.Risk risk = AgentToolCatalog.require(tool).risk();
            if (risk.ordinal() > role.maximumRisk.ordinal()) {
                throw new IllegalArgumentException(
                        "role " + role + " cannot receive " + risk + " tool: " + tool);
            }
        }
    }

    private static Set<String> immutableKnownTools(Set<String> values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                String tool = required(value, "toolName");
                AgentToolCatalog.require(tool);
                result.add(tool);
            }
        }
        return Set.copyOf(result);
    }

    private static Set<String> immutableIds(Set<String> values, String field) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) result.add(required(value, field + " item"));
        }
        return Set.copyOf(result);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        return value.strip();
    }

    public enum Role {
        MAIN_AGENT(AgentToolCatalog.Risk.EXTERNAL_SIDE_EFFECT),
        PLANNER(AgentToolCatalog.Risk.READ_ONLY),
        INTENT_ANALYZER(AgentToolCatalog.Risk.READ_ONLY),
        RETRIEVER(AgentToolCatalog.Risk.READ_ONLY),
        STYLIST(AgentToolCatalog.Risk.READ_ONLY),
        CRITIC(AgentToolCatalog.Risk.READ_ONLY);

        private final AgentToolCatalog.Risk maximumRisk;

        Role(AgentToolCatalog.Risk maximumRisk) {
            this.maximumRisk = maximumRisk;
        }
    }
}
