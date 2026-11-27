package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.orchestration.AgentCapabilityCompiler;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

/** Explicit live probe of provider RoutePlan JSON; never runs in the normal build. */
@EnabledIfEnvironmentVariable(named = "LLM_ROUTE_LIVE_TEST", matches = "true")
@SpringBootTest(properties = {"ilink.enabled=false", "app.reminder.enabled=false"},
        webEnvironment = SpringBootTest.WebEnvironment.NONE)
class LlmToolRoutePlannerLiveProbeTest {
    @Autowired private LlmToolRoutePlanner planner;
    @Autowired private ToolRegistry registry;
    @Autowired private AgentCapabilityCompiler compiler;

    @RepeatedTest(3)
    void plansImageWithCompanionPantsRequest() {
        var state = new AgentCapabilityCompiler.RequestState(
                true, true, false, false, true, true, true, false, false, false, Set.of());
        var candidates = compiler.candidates(registry.allToolCallbacks(), state);
        var plan = planner.plan("刚发的上衣图片，请帮我找配套裤子", List.of(), candidates, 1);
        assertThat(plan).as("The live provider must return a parseable, authorized RoutePlan").isPresent();
    }
}
