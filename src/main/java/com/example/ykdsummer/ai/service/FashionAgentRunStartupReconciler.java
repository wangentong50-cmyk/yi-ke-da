package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentRunStore;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/**
 * Closes lifecycle rows belonging to the process that was replaced by this
 * backend startup. It only changes operational state to a recoverable failure;
 * it never replays a write tool or fabricates a business receipt.
 */
@Service
public final class FashionAgentRunStartupReconciler {
    private static final Logger log = LoggerFactory.getLogger(FashionAgentRunStartupReconciler.class);

    private final AgentRunStore runs;

    @Autowired
    public FashionAgentRunStartupReconciler(ObjectProvider<AgentRunStore> stores) {
        this(stores == null ? AgentRunStore.noop() : stores.getIfAvailable(AgentRunStore::noop));
    }

    FashionAgentRunStartupReconciler(AgentRunStore runs) {
        this.runs = runs == null ? AgentRunStore.noop() : runs;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        try {
            int reconciled = runs.reconcileAfterRestart(Instant.now());
            if (reconciled > 0) {
                log.warn("Agent startup reconciled {} orphaned run(s) to FAILED/SERVER_RESTART", reconciled);
            }
        } catch (RuntimeException failure) {
            // The ledger is advisory. A database outage must not prevent the
            // chat service from becoming available; the next startup/recovery
            // attempt can retry the reconciliation.
            log.warn("Agent startup reconciliation unavailable", failure);
        }
    }
}
