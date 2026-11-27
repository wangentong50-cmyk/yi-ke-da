package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import java.util.List;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION",matches="true")
class DurableProviderTaskScopeDatabaseTest {
    IsolatedMySqlTestDatabase database;
    JdbcTemplate jdbc;
    DurableProviderTaskScope scopes;
    @BeforeEach void setup() {
        database=IsolatedMySqlTestDatabase.openFromEnvironment();jdbc=new JdbcTemplate(database.dataSource());
        scopes=new DurableProviderTaskScope(jdbc,new TransactionTemplate(new DataSourceTransactionManager(database.dataSource())));
        jdbc.execute("CREATE TABLE fixture_tasks(id VARCHAR(64) PRIMARY KEY)");
    }
    @AfterEach void close(){if(database!=null)database.close();}
    String create(String id){jdbc.update("INSERT INTO fixture_tasks(id) VALUES (?)",id);return id;}
    @Test void restartedSchedulerRestoresOriginalRequestAndCleansWorkerThread() {
        try(var scope=RecommendationPreferenceContext.open("alice","journey-1","request-1")) {
            scopes.submit("alice","TRYON",()->create("task-1"),List::of);
        }
        assertThat(RecommendationPreferenceContext.current()).isNull();
        var restarted=new DurableProviderTaskScope(jdbc,new TransactionTemplate(new DataSourceTransactionManager(database.dataSource())));
        try(var scope=restarted.restore("alice","TRYON","task-1")) {
            assertThat(RecommendationPreferenceContext.current()).isEqualTo(
                new RecommendationPreferenceContext.Scope("alice","journey-1","request-1"));
        }
        assertThat(RecommendationPreferenceContext.current()).isNull();
        assertThatThrownBy(()->restarted.restore("bob","TRYON","task-1")).isInstanceOf(IllegalStateException.class);
    }
    @Test void scopeFailureRollsBackTaskCreationRatherThanLeavingUnbillableWork() {
        try(var scope=RecommendationPreferenceContext.open("alice","journey-1","request-1")) {
            scopes.submit("alice","TRYON",()->create("task-1"),List::of);
        }
        try(var scope=RecommendationPreferenceContext.open("alice","journey-2","request-2")) {
            assertThatThrownBy(()->scopes.submit("alice","TRYON",()->create("task-2"),ignored->List.of("task-1")))
                .isInstanceOf(IllegalStateException.class);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fixture_tasks WHERE id='task-2'",Integer.class)).isZero();
    }
    @Test void absentRequestScopeNeverCreatesTask() {
        assertThatThrownBy(()->scopes.submit("alice","TRYON",()->create("task-1"),List::of))
            .isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fixture_tasks",Integer.class)).isZero();
    }
}
