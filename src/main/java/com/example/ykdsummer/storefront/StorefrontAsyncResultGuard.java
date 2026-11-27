package com.example.ykdsummer.storefront;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Prevents a completed task from an older member Journey appearing in a newer one. */
@Service
@ConditionalOnProperty(prefix = "app.storefront", name = "enabled", havingValue = "true")
public class StorefrontAsyncResultGuard {
    private com.example.ykdsummer.ai.orchestration.AgentPlanStore plans;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void setPlans(com.example.ykdsummer.ai.orchestration.AgentPlanStore value){plans=value;}
    private final JdbcTemplate jdbc;

    public StorefrontAsyncResultGuard(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public boolean allow(String scopedUserId, String taskId) {
        if (scopedUserId == null || taskId == null || scopedUserId.isBlank() || taskId.isBlank()
                || !scopedUserId.startsWith("storefront:")) return true;
        if(plans!=null&&!plans.allowResult(scopedUserId,taskId))return false;
        return activeJourneyOwnsTask(scopedUserId,taskId);
    }

    public boolean allowCompleted(String scopedUserId,String taskId,String asset,int version) {
        if(scopedUserId==null||taskId==null||!scopedUserId.startsWith("storefront:"))return true;
        if(plans!=null&&!plans.allowCompletedResult(scopedUserId,taskId,asset,version))return false;
        return activeJourneyOwnsTask(scopedUserId,taskId);
    }

    public boolean allowInFlight(String scopedUserId,String taskId) {
        if(scopedUserId==null||taskId==null||!scopedUserId.startsWith("storefront:"))return true;
        if(plans!=null&&!plans.allowInFlightTask(scopedUserId,taskId))return false;
        return activeJourneyOwnsTask(scopedUserId,taskId);
    }
    public boolean allowTaskStatus(String scopedUserId,String taskId) {
        if(scopedUserId==null||taskId==null||!scopedUserId.startsWith("storefront:"))return true;
        return (plans==null||plans.allowTaskStatus(scopedUserId,taskId,true))&&activeJourneyOwnsTask(scopedUserId,taskId);
    }

    private boolean activeJourneyOwnsTask(String scopedUserId,String taskId) {
        Instant journeyStart = jdbc.query("""
                SELECT started_at FROM storefront_journeys
                 WHERE scoped_user_id = ? AND ended_at IS NULL AND expires_at>CURRENT_TIMESTAMP(6)
                 ORDER BY started_at DESC LIMIT 1
                """, rs -> rs.next() ? rs.getTimestamp(1).toInstant() : null, scopedUserId);
        if (journeyStart == null) return false;
        Instant taskStart = taskCreatedAt(scopedUserId, taskId);
        // An unknown task cannot be safely associated with the current Journey.
        return taskStart != null && !taskStart.isBefore(journeyStart);
    }

    private Instant taskCreatedAt(String externalUserId, String taskId) {
        List<Timestamp> values = jdbc.query("""
                SELECT started_at FROM async_tasks WHERE external_user_id = ? AND task_id = ?
                UNION ALL
                SELECT c.created_at FROM fashion_garment_cutout_tasks c
                  JOIN app_users u ON u.id = c.app_user_id
                 WHERE u.external_user_id = ? AND c.id = ?
                UNION ALL
                SELECT t.created_at FROM fashion_virtual_tryon_tasks t
                  JOIN app_users u ON u.id = t.app_user_id
                 WHERE u.external_user_id = ? AND t.id = ?
                UNION ALL
                SELECT r.created_at FROM fashion_outfit_recommendation_runs r
                  JOIN app_users u ON u.id = r.app_user_id
                 WHERE u.external_user_id = ? AND r.id = ?
                """, (rs, row) -> rs.getTimestamp(1), externalUserId, taskId,
                externalUserId, taskId, externalUserId, taskId, externalUserId, taskId);
        return values.stream().filter(java.util.Objects::nonNull).map(Timestamp::toInstant).min(Instant::compareTo)
                .orElse(null);
    }
}
