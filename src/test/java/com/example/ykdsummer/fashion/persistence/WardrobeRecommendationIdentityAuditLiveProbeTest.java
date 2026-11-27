package com.example.ykdsummer.fashion.persistence;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;

/** Read-only live audit for the wardrobe/recommendation identity mismatch reported by iLink. */
@EnabledIfEnvironmentVariable(named = "PERSISTENCE_INTEGRATION", matches = "true")
class WardrobeRecommendationIdentityAuditLiveProbeTest {
    @Test
    void printsUserWardrobeAndRecommendationIdentityChainWithoutWrites() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(System.getenv().getOrDefault("PERSISTENCE_JDBC_URL",
                "jdbc:mysql://127.0.0.1:3306/ykd_summer?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai"));
        config.setUsername(System.getenv().getOrDefault("PERSISTENCE_USERNAME", "root"));
        config.setPassword(requiredEnvironment("PERSISTENCE_PASSWORD"));
        try (HikariDataSource dataSource = new HikariDataSource(config)) {
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            String external = System.getenv().getOrDefault("WARDROBE_AUDIT_USER", "3bf46c3");
            List<Map<String, Object>> users = jdbc.queryForList("""
                    SELECT id, external_user_id, instance_id, platform_user_id, created_at, last_seen_at
                    FROM app_users WHERE external_user_id = ?
                    """, external);
            System.out.println("WARDROBE_AUDIT externalUserId=" + external + " appUsers=" + users);
            for (Map<String, Object> user : users) {
                Number appUserId = (Number) user.get("id");
                List<Map<String, Object>> items = jdbc.queryForList("""
                        SELECT item.id, item.app_user_id, item.display_name, item.parent_category_code,
                            item.category_code, item.color_primary, item.item_status, item.source,
                            item.updated_at, link.asset_version_id, asset.asset_id, asset.version,
                            asset.external_user_id AS asset_external_user_id
                        FROM fashion_wardrobe_items item
                        LEFT JOIN fashion_wardrobe_item_assets link
                            ON link.wardrobe_item_id = item.id AND link.is_primary = TRUE
                        LEFT JOIN asset_versions asset ON asset.id = link.asset_version_id
                        WHERE item.app_user_id = ?
                        ORDER BY item.updated_at DESC, item.id DESC
                        """, appUserId.longValue());
                System.out.println("WARDROBE_AUDIT appUserId=" + appUserId + " items=" + items);
                List<Map<String, Object>> runs = jdbc.queryForList("""
                        SELECT run_record.id, run_record.app_user_id, run_record.created_at,
                            run_record.requested_limit, run_record.request_context_json,
                            option_record.option_rank, option_record.display_summary,
                            item.wardrobe_item_id, item.item_role, item.source_asset_version_id,
                            asset.asset_id, asset.version
                        FROM fashion_outfit_recommendation_runs run_record
                        JOIN fashion_outfit_recommendation_options option_record
                            ON option_record.recommendation_run_id = run_record.id
                        LEFT JOIN fashion_outfit_recommendation_items item
                            ON item.recommendation_option_id = option_record.id
                        LEFT JOIN asset_versions asset ON asset.id = item.source_asset_version_id
                        WHERE run_record.app_user_id = ?
                        ORDER BY run_record.created_at DESC, option_record.option_rank, item.item_role
                        LIMIT 100
                        """, appUserId.longValue());
                System.out.println("WARDROBE_AUDIT appUserId=" + appUserId + " recommendations=" + runs);
            }
            List<Map<String, Object>> owners = jdbc.queryForList("""
                    SELECT user_record.id AS app_user_id, user_record.external_user_id,
                        COUNT(*) AS active_item_count,
                        MIN(item.created_at) AS first_item_at, MAX(item.updated_at) AS last_item_at
                    FROM fashion_wardrobe_items item
                    JOIN app_users user_record ON user_record.id = item.app_user_id
                    WHERE item.item_status = 'ACTIVE'
                    GROUP BY user_record.id, user_record.external_user_id
                    ORDER BY active_item_count DESC, user_record.id
                    """);
            System.out.println("WARDROBE_AUDIT allActiveOwners=" + owners);
            List<Map<String, Object>> matchingNames = jdbc.queryForList("""
                    SELECT item.id, item.app_user_id, user_record.external_user_id, item.display_name,
                        item.item_status, item.source, item.created_at, item.updated_at
                    FROM fashion_wardrobe_items item
                    JOIN app_users user_record ON user_record.id = item.app_user_id
                    WHERE item.display_name LIKE '%灰色短袖%'
                       OR item.display_name LIKE '%黑色印花%牛仔裤%'
                    ORDER BY item.updated_at DESC, item.id DESC
                    """);
            System.out.println("WARDROBE_AUDIT matchingNames=" + matchingNames);
            List<Map<String, Object>> recentRuns = jdbc.queryForList("""
                    SELECT run_record.id, run_record.app_user_id, user_record.external_user_id,
                        run_record.created_at, run_record.recommendation_status,
                        option_record.option_rank, option_record.display_summary
                    FROM fashion_outfit_recommendation_runs run_record
                    JOIN app_users user_record ON user_record.id = run_record.app_user_id
                    LEFT JOIN fashion_outfit_recommendation_options option_record
                        ON option_record.recommendation_run_id = run_record.id
                    ORDER BY run_record.created_at DESC, option_record.option_rank
                    LIMIT 100
                    """);
            System.out.println("WARDROBE_AUDIT recentRunsAllUsers=" + recentRuns);
        }
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException(name + " is required");
        return value;
    }
}
