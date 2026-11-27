package com.example.ykdsummer.ai.service;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;
import java.util.List;
import java.util.ArrayList;
import java.util.Comparator;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Monetary reservations are authoritative and fail closed; UNKNOWN holds its whole ceiling. */
@Component
@ConditionalOnProperty(name="app.ai.cost-ledger.enabled",havingValue="true")
public class AiCostLedger {
    public record Ticket(String callId,String owner,String scopeId,BigDecimal ceiling,String currency) { }
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    @Value("${app.ai.cost-ledger.global-limit:0}") private BigDecimal globalLimit=BigDecimal.ZERO;
    @Value("${app.ai.cost-ledger.global-scope:}") private String globalScope="";
    @Value("${app.ai.cost-ledger.daily-limit:0}") private BigDecimal dailyLimit=BigDecimal.ZERO;
    @Value("${app.ai.cost-ledger.operation-limit:0}") private BigDecimal operationLimit=BigDecimal.ZERO;
    private record BudgetScope(String owner,String scope,BigDecimal limit) { }
    /** Explicit immutable experiment scope: no reset when a new customer or process starts. */
    public void configureLimits(String globalScope,BigDecimal globalLimit,BigDecimal dailyLimit,BigDecimal operationLimit){
        if(globalLimit==null||dailyLimit==null||operationLimit==null||globalLimit.signum()<0||dailyLimit.signum()<0||operationLimit.signum()<0)
            throw new IllegalArgumentException("Invalid monetary limits");
        if(globalLimit.signum()>0)text(globalScope,100);
        this.globalScope=globalScope;this.globalLimit=globalLimit;this.dailyLimit=dailyLimit;this.operationLimit=operationLimit;
    }
    public AiCostLedger(JdbcTemplate jdbc,TransactionTemplate transactions){this.jdbc=jdbc;this.transactions=transactions;}

    public Ticket reserve(String owner,String scopeId,String requestId,String kind,String model,
            String currency,BigDecimal limit,BigDecimal ceiling,String pricingSource) {
        return reserve(owner,scopeId,requestId,kind,model,currency,limit,ceiling,pricingSource,"");
    }
    public Ticket reserve(String owner,String scopeId,String requestId,String kind,String model,
            String currency,BigDecimal limit,BigDecimal ceiling,String pricingSource,String operationKey) {
        text(owner,255);text(scopeId,128);text(requestId,128);text(kind,32);text(model,160);
        text(currency,12);text(pricingSource,240);amount(limit);amount(ceiling);
        if(operationKey==null||!operationKey.isEmpty()&&!operationKey.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid logical provider operation hash");
        var scopes=new ArrayList<BudgetScope>();scopes.add(new BudgetScope(owner,scopeId,limit));
        if(globalLimit.signum()>0){text(globalScope,100);scopes.add(new BudgetScope("__STORE_BUDGET__","global:"+globalScope,globalLimit));}
        if(dailyLimit.signum()>0)scopes.add(new BudgetScope("__STORE_BUDGET__","day:"+LocalDate.now(ZoneId.of("Asia/Shanghai")),dailyLimit));
        if(operationLimit.signum()>0){
            // Hash keeps composite request scope bounded and collision resistant.
            scopes.add(new BudgetScope(owner,"operation:"+org.springframework.util.DigestUtils.md5DigestAsHex((scopeId+":"+requestId).getBytes(java.nio.charset.StandardCharsets.UTF_8)),operationLimit));
        }
        scopes.sort(Comparator.comparing(BudgetScope::owner).thenComparing(BudgetScope::scope));
        return Objects.requireNonNull(transactions.execute(tx -> {
          for(var scope:scopes){
            // INSERT IGNORE can give concurrent duplicate-key callers shared locks, then both
            // deadlock upgrading to FOR UPDATE. The no-op upsert takes the exclusive row lock
            // immediately, in the same sorted scope order used by settlement.
            jdbc.update("INSERT INTO ai_cost_budgets(scoped_user_id,scope_id,currency,limit_amount) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE scope_id=scope_id",scope.owner(),scope.scope(),currency,scope.limit());
            var budget=jdbc.queryForMap("SELECT currency,limit_amount FROM ai_cost_budgets WHERE scoped_user_id=? AND scope_id=? FOR UPDATE",scope.owner(),scope.scope());
            if(!currency.equals(budget.get("currency")) || scope.limit().compareTo((BigDecimal)budget.get("limit_amount"))!=0)
                throw new IllegalStateException("Cost budget contract changed during journey");
            int reserved=jdbc.update("""
                UPDATE ai_cost_budgets SET reserved_amount=reserved_amount+?
                WHERE scoped_user_id=? AND scope_id=? AND blocked=FALSE AND reserved_amount+charged_amount+?<=limit_amount
                """,ceiling,scope.owner(),scope.scope(),ceiling);
            if(reserved!=1)throw new IllegalStateException("Monetary budget exhausted or suspended");
          }
            // All budget rows are locked, so concurrent attempts cannot both pass this unresolved check.
            if(!operationKey.isEmpty()&&jdbc.queryForObject("SELECT COUNT(*) FROM ai_cost_calls WHERE scoped_user_id=? AND scope_id=? AND request_id=? AND operation_key=? AND state IN ('SUBMITTED','UNKNOWN')",Integer.class,owner,scopeId,requestId,operationKey)>0)
                throw new IllegalStateException("Unresolved provider operation cannot be blindly replayed");
            String id=UUID.randomUUID().toString();
            jdbc.update("""
                INSERT INTO ai_cost_calls(call_id,scoped_user_id,scope_id,request_id,call_kind,model,currency,
                    reserved_ceiling,state,pricing_source,operation_key) VALUES (?,?,?,?,?,?,?,?,'RESERVED',?,?)
                """,id,owner,scopeId,requestId,kind,model,currency,ceiling,pricingSource,operationKey);
            for(var scope:scopes)jdbc.update("INSERT INTO ai_cost_call_budget_links(call_id,budget_owner,budget_scope) VALUES (?,?,?)",id,scope.owner(),scope.scope());
            return new Ticket(id,owner,scopeId,ceiling,currency);
        }));
    }
    /** Must succeed before dispatching the provider request. RESERVED can be refunded only before this. */
    public void submitted(Ticket ticket) {
        int changed=jdbc.update("UPDATE ai_cost_calls SET state='SUBMITTED' WHERE call_id=? AND scoped_user_id=? AND scope_id=? AND state='RESERVED'",
            ticket.callId(),ticket.owner(),ticket.scopeId());
        if(changed!=1)throw new IllegalStateException("Cost reservation not dispatchable");
    }
    public void unknown(Ticket ticket,long durationMs) {
        jdbc.update("UPDATE ai_cost_calls SET state='UNKNOWN',duration_ms=? WHERE call_id=? AND scoped_user_id=? AND scope_id=? AND state='SUBMITTED'",
            Math.max(0,durationMs),ticket.callId(),ticket.owner(),ticket.scopeId());
    }
    public void notSubmitted(Ticket ticket) { settle(ticket,BigDecimal.ZERO,null,null,0,"",false,"","",""); }
    public boolean reported(Ticket ticket,BigDecimal actual,long input,long output,long durationMs,String providerRequestId) {
        if(actual==null || actual.signum()<0 || actual.scale()>6 || input<0 || output<0)throw new IllegalArgumentException("Invalid reported usage");
        if(providerRequestId==null||providerRequestId.length()>160)throw new IllegalArgumentException("Invalid provider reference");
        return settle(ticket,actual,input,output,durationMs,providerRequestId,true,"","","");
    }
    /** Receipt-confirmed operator closure; no model tool and no automatic provider replay. */
    public boolean reconcileUnknown(Ticket ticket,BigDecimal actual,String operator,String reason,String receipt) {
        if(actual==null||actual.signum()<0||actual.scale()>6)throw new IllegalArgumentException("Invalid reconciled cost");
        text(operator,128);text(reason,500);text(receipt,240);
        return settle(ticket,actual,null,null,0,"",true,operator,reason,receipt);
    }
    private boolean settle(Ticket ticket,BigDecimal cost,Long input,Long output,long duration,String providerRef,boolean report,
            String operator,String reason,String receipt) {
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var scopes=jdbc.queryForList("SELECT budget_owner,budget_scope FROM ai_cost_call_budget_links WHERE call_id=? ORDER BY budget_owner,budget_scope",ticket.callId());
            if(scopes.isEmpty())scopes=List.of(java.util.Map.of("budget_owner",ticket.owner(),"budget_scope",ticket.scopeId()));
            for(var scope:scopes)jdbc.queryForMap("SELECT currency FROM ai_cost_budgets WHERE scoped_user_id=? AND scope_id=? FOR UPDATE",scope.get("budget_owner"),scope.get("budget_scope"));
            var rows=jdbc.queryForList("SELECT state,reserved_ceiling,currency FROM ai_cost_calls WHERE call_id=? AND scoped_user_id=? AND scope_id=? FOR UPDATE",ticket.callId(),ticket.owner(),ticket.scopeId());
            if(rows.isEmpty())return false;
            var row=rows.getFirst();String state=String.valueOf(row.get("state"));
            // UNKNOWN needs an explicit reconciliation, never gets overwritten by a late response.
            if(!operator.isBlank()? !java.util.Set.of("UNKNOWN","SUBMITTED").contains(state) : report?!"SUBMITTED".equals(state):!"RESERVED".equals(state))return false;
            BigDecimal held=(BigDecimal)row.get("reserved_ceiling");
            if(!ticket.currency().equals(row.get("currency")) || ticket.ceiling().compareTo(held)!=0)throw new IllegalStateException("Cost ticket changed");
            String end=report?(cost.compareTo(held)>0?"BUDGET_BREACH":operator.isBlank()?"REPORTED":"RESOLVED"):"NOT_SUBMITTED";
            jdbc.update("UPDATE ai_cost_calls SET state=?,actual_cost=?,input_tokens=?,output_tokens=?,duration_ms=?,provider_request_id=?,reconciliation_operator=?,reconciliation_reason=?,reconciliation_receipt=? WHERE call_id=?",
                end,cost,input,output,Math.max(0,duration),providerRef,operator,reason,receipt,ticket.callId());
            for(var scope:scopes)jdbc.update("UPDATE ai_cost_budgets SET reserved_amount=reserved_amount-?,charged_amount=charged_amount+?,blocked=(blocked OR ?) WHERE scoped_user_id=? AND scope_id=?",held,cost,cost.compareTo(held)>0,scope.get("budget_owner"),scope.get("budget_scope"));
            return true;
        }));
    }
    public List<java.util.Map<String,Object>> unresolved(int limit){
        return jdbc.queryForList("SELECT call_id,scoped_user_id,scope_id,request_id,call_kind,model,currency,reserved_ceiling,state,provider_request_id,created_at,updated_at FROM ai_cost_calls WHERE state IN ('SUBMITTED','UNKNOWN','BUDGET_BREACH') ORDER BY created_at LIMIT ?",Math.max(1,Math.min(limit,200)));
    }
    public java.util.Optional<Ticket> findTicket(String callId,String owner,String scope){
        text(callId,36);text(owner,255);text(scope,128);
        return jdbc.query("SELECT reserved_ceiling,currency FROM ai_cost_calls WHERE call_id=? AND scoped_user_id=? AND scope_id=?",(rs,n)->new Ticket(callId,owner,scope,rs.getBigDecimal(1),rs.getString(2)),callId,owner,scope).stream().findFirst();
    }
    private static void amount(BigDecimal value){if(value==null||value.signum()<=0||value.scale()>6)throw new IllegalArgumentException("Money must be positive with at most six decimals");}
    private static void text(String value,int max){if(value==null||value.isBlank()||value.length()>max)throw new IllegalArgumentException("Missing cost scope or pricing contract");}
}
