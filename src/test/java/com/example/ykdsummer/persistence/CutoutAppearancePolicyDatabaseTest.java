package com.example.ykdsummer.persistence;

import com.example.ykdsummer.ai.service.OriginalGarmentAppearanceReview;
import com.example.ykdsummer.fashion.application.TemporaryGarmentCutoutAssetPersistence.Asset;
import com.example.ykdsummer.fashion.identity.FashionUserScopeResolver;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="PERSISTENCE_INTEGRATION", matches="true")
class CutoutAppearancePolicyDatabaseTest {
    @Test void migrationAndRepositoryKeepVerifiedPolicyAcrossRestartsWithoutTrustingLegacyRows() {
        try (var db = IsolatedMySqlTestDatabase.openFromEnvironment()) {
            var jdbc = new JdbcTemplate(db.dataSource());
            var scopes = new FashionUserScopeResolver(jdbc, new TransactionTemplate(new DataSourceTransactionManager(db.dataSource())));
            var repo = new JdbcTemporaryGarmentCutoutAssetPersistence(jdbc, scopes);
            String user = "appearance-fixture", hash = "1".repeat(64);
            Instant expires = Instant.now().plusSeconds(300);
            repo.save(user, new Asset(0,"ref","img_source",1,hash,"cutout-owner","img_old",1,expires));
            assertThat(repo.find(user,"ref","img_source",1,hash,Instant.now()).orElseThrow().appearancePolicy()).isEmpty();
            repo.save(user, new Asset(0,"ref","img_source",1,hash,"cutout-owner","img_verified",1,expires,OriginalGarmentAppearanceReview.POLICY));
            var restarted = new JdbcTemporaryGarmentCutoutAssetPersistence(jdbc, scopes);
            var loaded = restarted.find(user,"ref","img_source",1,hash,Instant.now()).orElseThrow();
            assertThat(loaded.appearancePolicy()).isEqualTo(OriginalGarmentAppearanceReview.POLICY);
            assertThat(loaded.resultAssetId()).isEqualTo("img_verified");
            assertThat(restarted.find("another-user","ref","img_source",1,hash,Instant.now())).isEmpty();
            assertThat(restarted.find(user,"ref","img_source",2,hash,Instant.now())).isEmpty();
        }
    }
}
