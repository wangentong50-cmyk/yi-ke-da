package com.example.ykdsummer.fashion.persistence;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Reads only successful, image-backed try-on records owned by the requesting chat identity. */
@Repository
@ConditionalOnProperty(prefix = "app.persistence", name = "enabled", havingValue = "true")
public class JdbcFashionHistoryRepository implements FashionHistoryRepository {
    private final JdbcTemplate jdbc;

    public JdbcFashionHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Entry> successfulMultiImageEdits(String userId, Instant from, Instant to, int limit) {
        if (blank(userId)) return List.of();
        List<Object> parameters = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT t.finished_at, t.retry_prompt, result.prompt AS result_prompt, result.tags AS result_tags,
                       t.result_asset_id, t.result_version
                FROM async_tasks t
                JOIN asset_versions result
                  ON result.external_user_id = t.external_user_id
                 AND result.asset_id = t.result_asset_id
                 AND result.version = t.result_version
                 AND result.asset_kind = 'IMAGE'
                WHERE t.external_user_id = ?
                  AND t.task_type = 'MULTI_REVISION'
                  AND t.status = 'SUCCEEDED'
                  AND t.result_asset_id <> ''
                  AND t.result_version > 0
                """);
        parameters.add(userId);
        appendRange(sql, parameters, "t.finished_at", from, to);
        sql.append(" ORDER BY t.finished_at DESC, t.task_id DESC LIMIT ?");
        parameters.add(boundedLimit(limit));
        return jdbc.query(sql.toString(), (rs, row) -> new Entry(
                Kind.MULTI_IMAGE_EDIT,
                instant(rs.getTimestamp("finished_at")),
                join(rs.getString("retry_prompt"), rs.getString("result_prompt"), rs.getString("result_tags")),
                rs.getString("result_asset_id"),
                rs.getInt("result_version")
        ), parameters.toArray());
    }

    @Override
    public List<Entry> successfulWardrobeTryOns(String userId, Instant from, Instant to, int limit) {
        if (blank(userId)) return List.of();
        List<Object> parameters = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT COALESCE(t.completed_at, t.created_at) AS completed_at,
                       CONCAT_WS(' ', NULLIF(item.display_name, ''), category.name,
                           NULLIF(item.color_primary, ''), NULLIF(item.material, ''),
                           NULLIF(item.fit_code, ''), NULLIF(item.pattern_code, ''),
                           NULLIF(item.notes, ''), NULLIF(garment.tags, ''), NULLIF(garment.prompt, '')) AS description,
                       result.asset_id AS result_asset_id, result.version AS result_version
                FROM fashion_virtual_tryon_tasks t
                JOIN app_users owner ON owner.id = t.app_user_id
                JOIN fashion_wardrobe_items item
                  ON item.id = t.wardrobe_item_id AND item.app_user_id = t.app_user_id
                LEFT JOIN fashion_taxonomy_nodes category ON category.code = item.category_code
                JOIN asset_versions garment ON garment.id = t.garment_asset_version_id
                JOIN asset_versions result ON result.id = t.output_asset_version_id
                WHERE owner.external_user_id = ?
                  AND t.task_status = 'SUCCEEDED'
                  AND t.output_asset_version_id IS NOT NULL
                  AND result.asset_kind = 'IMAGE'
                """);
        parameters.add(userId);
        appendRange(sql, parameters, "COALESCE(t.completed_at, t.created_at)", from, to);
        sql.append(" ORDER BY COALESCE(t.completed_at, t.created_at) DESC, t.id DESC LIMIT ?");
        parameters.add(boundedLimit(limit));
        return jdbc.query(sql.toString(), (rs, row) -> new Entry(
                Kind.WARDROBE_TRY_ON,
                instant(rs.getTimestamp("completed_at")),
                rs.getString("description"),
                rs.getString("result_asset_id"),
                rs.getInt("result_version")
        ), parameters.toArray());
    }

    private static void appendRange(StringBuilder sql, List<Object> parameters, String column,
                                    Instant from, Instant to) {
        if (from != null) {
            sql.append(" AND ").append(column).append(" >= ?");
            parameters.add(Timestamp.from(from));
        }
        if (to != null) {
            sql.append(" AND ").append(column).append(" < ?");
            parameters.add(Timestamp.from(to));
        }
    }

    private static String join(String... values) {
        StringBuilder result = new StringBuilder();
        for (String value : values) {
            if (value == null || value.isBlank()) continue;
            if (!result.isEmpty()) result.append(' ');
            result.append(value);
        }
        return result.toString();
    }

    private static int boundedLimit(int limit) {
        return Math.max(1, Math.min(limit, 300));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? Instant.EPOCH : value.toInstant();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
