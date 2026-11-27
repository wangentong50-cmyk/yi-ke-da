package com.example.ykdsummer.fashion.application;

import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** Commits task creation and its server-owned billing scope together, before a scheduler can claim it. */
@Component
@ConditionalOnProperty(name={"app.persistence.enabled","app.ai.cost-ledger.enabled",
        "app.ai.cost-ledger.transport-enabled"},havingValue="true")
public class DurableProviderTaskScope {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    public DurableProviderTaskScope(JdbcTemplate jdbc,TransactionTemplate transactions) {
        this.jdbc=jdbc;this.transactions=transactions;
    }
    public <T> T submit(String user,String kind,Supplier<T> create,Function<T,List<String>> ids) {
        var scope=RecommendationPreferenceContext.current();
        if(scope==null||!user.equals(scope.userId())||scope.journeyId().isBlank()||scope.requestId().isBlank())
            throw new IllegalStateException("Paid task requires original server-owned request scope");
        return transactions.execute(status->{
            T result=create.get();
            for(String id:ids.apply(result)) {
                jdbc.update("""
                    INSERT IGNORE INTO fashion_provider_task_scopes(task_kind,task_id,scoped_user_id,journey_id,request_id)
                    VALUES (?,?,?,?,?)
                    """,kind,id,user,scope.journeyId(),scope.requestId());
                var persisted=load(kind,id,user);
                if(!scope.journeyId().equals(persisted.journeyId()))
                    throw new IllegalStateException("Task already belongs to another experience");
            }
            return result;
        });
    }
    public RecommendationPreferenceContext restore(String user,String kind,String id) {
        return RecommendationPreferenceContext.restore(load(kind,id,user));
    }
    private RecommendationPreferenceContext.Scope load(String kind,String id,String user) {
        var rows=jdbc.query("""
            SELECT journey_id,request_id FROM fashion_provider_task_scopes
            WHERE task_kind=? AND task_id=? AND scoped_user_id=?
            """,(rs,n)->new RecommendationPreferenceContext.Scope(user,rs.getString(1),rs.getString(2)),kind,id,user);
        if(rows.size()!=1)throw new IllegalStateException("Paid task has no durable owned request binding");
        return rows.getFirst();
    }
}
