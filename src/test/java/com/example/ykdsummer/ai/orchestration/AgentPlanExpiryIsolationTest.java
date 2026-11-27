package com.example.ykdsummer.ai.orchestration;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import java.util.List;

class AgentPlanExpiryIsolationTest {
    @Test void cleanupNeverUpdatesAnEntireStatusRangeAndDefersBusyRows() {
        var jdbc=mock(JdbcTemplate.class);var store=new AgentPlanStore(jdbc,mock(TransactionTemplate.class),new ObjectMapper());
        when(jdbc.queryForList(startsWith("SELECT plan_id FROM agent_plans"),eq(String.class))).thenReturn(List.of("busy","expired"));
        when(jdbc.update(contains("WHERE plan_id=? AND expires_at"),eq("busy"))).thenThrow(new org.springframework.dao.CannotAcquireLockException("busy"));
        store.expirePlans();
        verify(jdbc).update(contains("WHERE plan_id=? AND expires_at"),eq("expired"));
        verify(jdbc,never()).update(eq("UPDATE agent_plans SET status='EXPIRED' WHERE expires_at<=CURRENT_TIMESTAMP(6) AND status NOT IN ('COMPLETED','CANCELLED','EXPIRED')"));
    }
}
