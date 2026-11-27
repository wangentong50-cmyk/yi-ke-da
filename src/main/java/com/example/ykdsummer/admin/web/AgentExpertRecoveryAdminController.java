package com.example.ykdsummer.admin.web;

import com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/admin/agent-recovery")
@ConditionalOnProperty(name={"app.admin.enabled","app.persistence.enabled","app.storefront.enabled"},havingValue="true")
public class AgentExpertRecoveryAdminController {
    private final FashionDecisionEvidenceStore store;
    public AgentExpertRecoveryAdminController(FashionDecisionEvidenceStore store){this.store=store;}
    @GetMapping("/unresolved") public List<Map<String,Object>> unresolved(Principal operator){
        authenticated(operator);
        return store.unresolvedExpertRuns();
    }
    public record Closure(String journey,String owner,String request,String inputHash,String reason,String externalEvidenceRef) { }
    @PostMapping("/{runId}/resolve") public Map<String,Object> resolve(@PathVariable String runId,@RequestBody Closure input,Principal operator){
        authenticated(operator);
        if(!store.resolveExpert(input.journey(),input.owner(),input.request(),runId,input.inputHash(),operator.getName(),input.reason(),input.externalEvidenceRef()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Expert scope, input or state does not match");
        return Map.of("runId",runId,"state","RESOLVED","replayPermitted",false);
    }
    private static void authenticated(Principal operator){if(operator==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Authenticated operator required");}
}
