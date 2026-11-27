package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.ai.orchestration.AgentToolCatalog;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog.Evidence;
import com.example.ykdsummer.ai.orchestration.AgentToolCatalog.Risk;
import java.util.LinkedHashSet;
import java.util.Set;

/** Backend execution metadata derived only from the validated RoutePlan and tool catalog. */
record AgentRouteMetadata(
        Set<String> selectedTools,
        Risk maximumRisk,
        Set<Evidence> requiredEvidence,
        boolean toolExecutionRequired
) {
    AgentRouteMetadata {
        selectedTools = selectedTools == null ? Set.of() : Set.copyOf(selectedTools);
        maximumRisk = maximumRisk == null ? Risk.READ_ONLY : maximumRisk;
        requiredEvidence = requiredEvidence == null ? Set.of() : Set.copyOf(requiredEvidence);
    }

    static AgentRouteMetadata from(Set<String> selectedTools) {
        Set<String> tools = selectedTools == null ? Set.of() : Set.copyOf(selectedTools);
        Risk maximumRisk = Risk.READ_ONLY;
        Set<Evidence> evidence = new LinkedHashSet<>();
        boolean executionRequired = false;
        for (String name : tools) {
            AgentToolCatalog.Definition definition = AgentToolCatalog.require(name);
            if (definition.risk().ordinal() > maximumRisk.ordinal()) maximumRisk = definition.risk();
            evidence.addAll(definition.requiredEvidence());
            // A validated RoutePlan is already the model's decision to use these
            // tools. For visual evidence tools, require an actual tool call so
            // the answer cannot describe an image from prompt text alone.
            executionRequired |= definition.routeTerminal()
                    || "inspect_image".equals(name)
                    || (definition.domain() == AgentToolCatalog.Domain.IMAGE
                    && definition.requiredEvidence().contains(Evidence.CURRENT_IMAGE));
        }
        return new AgentRouteMetadata(tools, maximumRisk, evidence, executionRequired);
    }
}
