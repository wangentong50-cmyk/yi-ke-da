package com.example.ykdsummer.ai.service;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import java.math.BigDecimal;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
class AiCostLedgerDatabaseTest {
    IsolatedMySqlTestDatabase database;JdbcTemplate jdbc;AiCostLedger ledger;
    @BeforeEach void setup(){database=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(database.dataSource());ledger=new AiCostLedger(jdbc,new TransactionTemplate(new DataSourceTransactionManager(database.dataSource())));}
    @AfterEach void close(){if(database!=null)database.close();}
    AiCostLedger.Ticket reserve(){return ledger.reserve("owner","journey","request","GUIDE","model","fixture",BigDecimal.ONE,new BigDecimal("0.6"),"fixture-only");}
    @RepeatedTest(3) void concurrentReservationsCannotOverspend()throws Exception {
        try(var threads=Executors.newFixedThreadPool(4)){
            var tasks=IntStream.range(0,4).<Callable<Boolean>>mapToObj(i->()->{try{reserve();return true;}catch(IllegalStateException denied){return false;}}).toList();
            assertThat(threads.invokeAll(tasks).stream().filter(f->{try{return f.get();}catch(Exception e){throw new RuntimeException(e);}}).count()).isEqualTo(1);
        }
        assertThat(jdbc.queryForObject("SELECT reserved_amount FROM ai_cost_budgets",BigDecimal.class)).isEqualByComparingTo("0.6");
    }
    @Test void concurrentCustomersCannotDeadlockOrOverspendASharedGlobalBudget()throws Exception {
        ledger.configureLimits("concurrent-fixture",BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ONE);
        try(var threads=Executors.newFixedThreadPool(4)) {
            for(int round=0;round<6;round++) {
                int batch=round;var start=new CountDownLatch(1);
                var jobs=IntStream.range(0,4).<Callable<AiCostLedger.Ticket>>mapToObj(i->()->{
                    start.await();
                    try{return ledger.reserve("customer-"+batch+"-"+i,"journey","request","GUIDE","model","fixture",BigDecimal.ONE,new BigDecimal("0.6"),"fixture-only");}
                    catch(IllegalStateException exhausted){return null;}
                }).map(threads::submit).toList();
                start.countDown();var allowed=new java.util.ArrayList<AiCostLedger.Ticket>();
                for(var job:jobs){var ticket=job.get(15,TimeUnit.SECONDS);if(ticket!=null)allowed.add(ticket);}
                assertThat(allowed).hasSize(1);
                assertThat(jdbc.queryForObject("SELECT reserved_amount FROM ai_cost_budgets WHERE scope_id='global:concurrent-fixture'",BigDecimal.class)).isEqualByComparingTo("0.6");
                ledger.notSubmitted(allowed.getFirst());
                assertThat(jdbc.queryForObject("SELECT reserved_amount FROM ai_cost_budgets WHERE scope_id='global:concurrent-fixture'",BigDecimal.class)).isEqualByComparingTo("0");
            }
        }
    }
    @Test void unknownCannotRefundOrBlindlySettleAndStillConsumesBudget(){
        var ticket=reserve();ledger.submitted(ticket);ledger.unknown(ticket,10);ledger.notSubmitted(ticket);
        assertThat(ledger.reported(ticket,new BigDecimal("0.01"),10,10,10,"provider")).isFalse();
        assertThatThrownBy(this::reserve).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT actual_cost FROM ai_cost_calls",BigDecimal.class)).isNull();
    }
    @Test void actualReceiptSettlesExactlyOnceAndRecordsCeilingBreach(){
        var ticket=reserve();ledger.submitted(ticket);
        assertThat(ledger.reported(ticket,new BigDecimal("0.8"),10,10,10,"provider")).isTrue();
        assertThat(ledger.reported(ticket,new BigDecimal("0.8"),10,10,10,"provider")).isFalse();
        assertThat(jdbc.queryForObject("SELECT state FROM ai_cost_calls",String.class)).isEqualTo("BUDGET_BREACH");
        assertThat(jdbc.queryForObject("SELECT charged_amount FROM ai_cost_budgets",BigDecimal.class)).isEqualByComparingTo("0.8");
        assertThat(jdbc.queryForObject("SELECT reserved_amount FROM ai_cost_budgets",BigDecimal.class)).isEqualByComparingTo("0");
    }
    @Test void unknownRequiresReceiptBasedOperatorClosure(){
        var ticket=reserve();ledger.submitted(ticket);ledger.unknown(ticket,10);
        assertThatThrownBy(()->ledger.reconcileUnknown(ticket,BigDecimal.ZERO,"operator","reason",""))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(ledger.reconcileUnknown(ticket,new BigDecimal("0.1"),"fixture-operator","provider confirmed","fixture-receipt")).isTrue();
        assertThat(ledger.reconcileUnknown(ticket,BigDecimal.ZERO,"fixture-operator","duplicate","fixture-receipt")).isFalse();
        assertThat(jdbc.queryForObject("SELECT charged_amount FROM ai_cost_budgets",BigDecimal.class)).isEqualByComparingTo("0.1");
        assertThat(jdbc.queryForObject("SELECT reconciliation_operator FROM ai_cost_calls",String.class)).isEqualTo("fixture-operator");
    }
    @Test void globalBudgetIsSharedAcrossOwnersAndRollsBackPartialReservations(){
        ledger.configureLimits("fixture-experiment",BigDecimal.ONE,BigDecimal.TEN,BigDecimal.ONE);
        var t=reserve();ledger.submitted(t);ledger.unknown(t,10);
        assertThatThrownBy(()->ledger.reserve("other","other-journey","r","GUIDE","model","fixture",BigDecimal.TEN,new BigDecimal("0.6"),"fixture-only"))
            .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_cost_calls",Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT reserved_amount FROM ai_cost_budgets WHERE scope_id='global:fixture-experiment'",BigDecimal.class)).isEqualByComparingTo("0.6");
        assertThat(ledger.reconcileUnknown(t,new BigDecimal("0.1"),"fixture","confirmed","receipt")).isTrue();
        ledger.reserve("other","other-journey","r","GUIDE","model","fixture",BigDecimal.TEN,new BigDecimal("0.6"),"fixture-only");
        assertThat(jdbc.queryForObject("SELECT charged_amount FROM ai_cost_budgets WHERE scope_id='global:fixture-experiment'",BigDecimal.class)).isEqualByComparingTo("0.1");
    }
    @Test void overCeilingReceiptSuspendsLinkedGlobalBudgetEvenWithRemainingMoney(){
        ledger.configureLimits("fixture-experiment",BigDecimal.TEN,BigDecimal.TEN,BigDecimal.ZERO);
        var t=reserve();ledger.submitted(t);ledger.reported(t,new BigDecimal("0.7"),10,10,10,"receipt");
        assertThatThrownBy(()->ledger.reserve("other","j2","r","GUIDE","model","fixture",BigDecimal.TEN,new BigDecimal("0.1"),"fixture-only"))
            .isInstanceOf(IllegalStateException.class);
    }
    @Test void sameUnresolvedLogicalOperationCannotBeSubmittedAgain(){
        String key="a".repeat(64);
        var t=ledger.reserve("owner","journey","request","IMAGE_EDIT","model","fixture",BigDecimal.TEN,BigDecimal.ONE,"fixture",key);
        ledger.submitted(t);ledger.unknown(t,10);
        assertThatThrownBy(()->ledger.reserve("owner","journey","request","IMAGE_EDIT","model","fixture",BigDecimal.TEN,BigDecimal.ONE,"fixture",key))
            .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_cost_calls",Integer.class)).isEqualTo(1);
    }
}
