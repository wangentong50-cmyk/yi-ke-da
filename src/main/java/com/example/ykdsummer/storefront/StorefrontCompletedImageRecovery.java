package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.orchestration.AgentPlanStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Replays a verified durable receipt, never a new supplier request. */
@Service
@ConditionalOnProperty(name={"app.persistence.enabled","app.storefront.enabled","app.ai.plan-enabled"},havingValue="true")
public class StorefrontCompletedImageRecovery {
    private static final Logger log=LoggerFactory.getLogger(StorefrontCompletedImageRecovery.class);
    private final JdbcTemplate jdbc;
    private final AgentPlanStore plans;
    private final StorefrontAsyncResultGuard guard;
    private final LocalImageAssetStore assets;
    private final LocalChatEventStore events;
    public StorefrontCompletedImageRecovery(JdbcTemplate jdbc,AgentPlanStore plans,StorefrontAsyncResultGuard guard,
                                            LocalImageAssetStore assets,LocalChatEventStore events) {
        this.jdbc=jdbc;this.plans=plans;this.guard=guard;this.assets=assets;this.events=events;
    }
    @Scheduled(initialDelay=10000,fixedDelay=5000)
    public void reconcile() {
        try {
            var receipts=jdbc.query("""
                SELECT r.scoped_user_id,r.task_id,r.asset_id,r.asset_version
                FROM agent_plan_receipts r JOIN agent_plans p ON p.plan_id=r.plan_id
                  JOIN storefront_journeys j ON j.id=p.journey_id
                WHERE r.status='SUCCEEDED' AND r.asset_id<>'' AND r.asset_version>0
                  AND r.scoped_user_id=p.scoped_user_id AND r.scoped_user_id=j.scoped_user_id
                  AND r.scoped_user_id LIKE 'storefront:%' AND p.revision>=r.revision
                  AND p.status NOT IN ('CANCELLED','EXPIRED') AND j.ended_at IS NULL
                  AND j.expires_at>CURRENT_TIMESTAMP(6) AND p.expires_at>CURRENT_TIMESTAMP(6)
                  AND NOT EXISTS (SELECT 1 FROM local_chat_events e WHERE e.scoped_user_id=r.scoped_user_id
                      AND e.task_id=r.task_id AND e.event_type='IMAGE')
                ORDER BY r.updated_at DESC LIMIT 20
                """,(rs,n)->new Receipt(rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4)));
            for(var r:receipts) {
                if(!guard.allowCompleted(r.user(),r.task(),r.asset(),r.version())||assets.find(r.user(),r.asset(),r.version()).isEmpty())continue;
                plans.publishCompletedIfOwned(r.user(),r.task(),r.asset(),r.version(),
                    ()->events.completedImage(r.user(),r.task(),r.asset(),r.version(),"图片任务已完成，已恢复完成结果。"),
                    ()->events.completedImage(r.user(),r.task(),r.asset(),r.version(),"此前提交的试穿或图片任务已完成，图片对应当时的选款。"));
            }
        }catch(RuntimeException failure){log.warn("Completed image receipt recovery deferred, causeType={}",failure.getClass().getSimpleName());}
    }
    private record Receipt(String user,String task,String asset,int version) { }
}
