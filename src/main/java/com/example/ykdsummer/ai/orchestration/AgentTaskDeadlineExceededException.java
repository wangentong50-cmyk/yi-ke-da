package com.example.ykdsummer.ai.orchestration;

/** Raised when a delegated Agent task is no longer allowed to publish a result. */
public class AgentTaskDeadlineExceededException extends RuntimeException {
    public AgentTaskDeadlineExceededException(String taskId) {
        super("Agent task deadline exceeded: " + taskId);
    }
}
