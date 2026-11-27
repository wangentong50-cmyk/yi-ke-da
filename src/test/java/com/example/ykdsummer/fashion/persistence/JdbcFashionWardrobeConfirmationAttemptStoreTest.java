package com.example.ykdsummer.fashion.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.fashion.application.WardrobeConfirmationRequest;
import com.example.ykdsummer.fashion.identity.FashionUserScope;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import java.time.Instant;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class JdbcFashionWardrobeConfirmationAttemptStoreTest {

    @Test
    void persistsRequestBindingAndCanFindTheHintAfterRestartBoundary() {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:confirmation_attempt_store;MODE=MySQL;DB_CLOSE_DELAY=-1");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("""
                CREATE TABLE fashion_wardrobe_confirmation_attempts (
                    operation_id VARCHAR(64) PRIMARY KEY,
                    app_user_id BIGINT NOT NULL,
                    instance_id VARCHAR(36),
                    request_id VARCHAR(36),
                    candidate_id VARCHAR(36) NOT NULL,
                    requested_version INT,
                    attempt_status VARCHAR(16),
                    created_at TIMESTAMP,
                    updated_at TIMESTAMP
                )
                """);

        FashionUserScopeResolver scopes = mock(FashionUserScopeResolver.class);
        when(scopes.resolve("alice"))
                .thenReturn(new FashionUserScope(7L, "alice", "instance-1", null));
        JdbcFashionWardrobeConfirmationAttemptStore store =
                new JdbcFashionWardrobeConfirmationAttemptStore(jdbc, scopes);

        store.recordPending("alice", new WardrobeConfirmationRequest.Attempt(
                "operation-1", "candidate-1", 2, "request-1"));

        assertThat(jdbc.queryForObject(
                "SELECT request_id FROM fashion_wardrobe_confirmation_attempts WHERE operation_id = ?",
                String.class, "operation-1")).isEqualTo("request-1");
        assertThat(store.findRecent("alice", Instant.now().minusSeconds(10), 8))
                .extracting(WardrobeConfirmationRequest.Attempt::requestId)
                .containsExactly("request-1");
    }
}
