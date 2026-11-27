package com.example.ykdsummer.admin.web;

import com.example.ykdsummer.ai.service.AiCostLedger;
import java.math.BigDecimal;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

/** Existing isolated admin port, ADMIN authentication and CSRF apply to every mutation. */
@RestController
@RequestMapping("/admin/ai-cost")
@ConditionalOnProperty(name={"app.admin.enabled","app.ai.cost-ledger.enabled"},havingValue="true")
public class AiCostAdminController {
    private final AiCostLedger ledger;
    public AiCostAdminController(AiCostLedger ledger){this.ledger=ledger;}
    @GetMapping("/unresolved") public List<Map<String,Object>> unresolved(Principal operator){authenticated(operator);return ledger.unresolved(100);}
    public record Reconciliation(String owner,String scope,BigDecimal actualCost,String reason,String receipt) { }
    @PostMapping("/{callId}/reconcile")
    public Map<String,Object> reconcile(@PathVariable String callId,@RequestBody Reconciliation input,Principal operator){
        authenticated(operator);
        var ticket=ledger.findTicket(callId,input.owner(),input.scope())
            .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Cost call not found in supplied scope"));
        boolean changed=ledger.reconcileUnknown(ticket,input.actualCost(),operator.getName(),input.reason(),input.receipt());
        if(!changed)throw new ResponseStatusException(HttpStatus.CONFLICT,"Cost state changed or receipt reconciliation is not allowed");
        return Map.of("callId",callId,"reconciled",true,"replayPermitted",false);
    }
    private static void authenticated(Principal operator){if(operator==null)throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Authenticated operator required");}
}
