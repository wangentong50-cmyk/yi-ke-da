package com.example.ykdsummer.admin.web;

import com.example.ykdsummer.ai.orchestration.AgentExperienceStore;
import com.fasterxml.jackson.databind.JsonNode;
import java.security.Principal;
import java.util.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** Admin-port authentication and CSRF apply. No model/customer tool can publish experience. */
@RestController
@RequestMapping("/admin/agent-experiences")
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled","app.storefront.enabled","app.ai.plan-enabled"},havingValue="true")
public class AgentExperienceAdminController {
    private final AgentExperienceStore store;
    public AgentExperienceAdminController(AgentExperienceStore store){this.store=store;}
    @GetMapping public List<Map<String,Object>> queue(){return store.reviewQueue();}
    public record Proposal(int expectedVersion,AgentExperienceStore.Evaluation evaluation,JsonNode replay){}
    public record Version(int expectedVersion){}
    @PostMapping("/{id}/validate") public Map<String,Object> validate(@PathVariable String id,@RequestBody Proposal p,Principal reviewer){
        if(reviewer==null)throw new IllegalArgumentException("Authenticated reviewer is required");
        var e=p.evaluation();
        if(e==null)throw new IllegalArgumentException("Evaluation is required");
        store.validate(id,p.expectedVersion(),new AgentExperienceStore.Evaluation(e.samples(),e.correctActions(),e.duplicateEffects(),e.scopeLeaks(),e.replaySha256(),e.humanReviewed(),reviewer.getName()),p.replay());
        return Map.of("state","VALIDATED");
    }
    @PostMapping("/{id}/activate") public Map<String,Object> activate(@PathVariable String id,@RequestBody Version p){store.activate(id,p.expectedVersion());return Map.of("state","ACTIVE");}
    @PostMapping("/{id}/retire") public Map<String,Object> retire(@PathVariable String id,@RequestBody Version p){store.retire(id,p.expectedVersion());return Map.of("state","RETIRED");}
}
