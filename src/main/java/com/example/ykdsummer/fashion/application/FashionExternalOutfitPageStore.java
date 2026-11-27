package com.example.ykdsummer.fashion.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Immutable, user-owned options behind the displayed outfit buttons, including across restarts. */
@Component
public class FashionExternalOutfitPageStore {
    private static final ObjectMapper IDENTITIES = new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final com.github.benmanes.caffeine.cache.Cache<List<String>,List<FashionSelectedOutfitStore.Option>> transientPages =
            com.github.benmanes.caffeine.cache.Caffeine.newBuilder().maximumSize(10_000)
                    .expireAfterWrite(java.time.Duration.ofHours(2)).build();

    @org.springframework.beans.factory.annotation.Autowired
    public FashionExternalOutfitPageStore(org.springframework.beans.factory.ObjectProvider<JdbcTemplate> jdbc,ObjectMapper json) {
        this(jdbc.getIfAvailable(),json);
    }

    public FashionExternalOutfitPageStore(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Include the exact assets and versions; catalog item codes alone are not sufficient. */
    public static String optionKey(FashionSelectedOutfitStore.Option option) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(IDENTITIES.writeValueAsBytes(option.garments())));
        } catch (JsonProcessingException | java.security.NoSuchAlgorithmException invalid) {
            throw new IllegalStateException("Cannot identify outfit images", invalid);
        }
    }

    public void save(String user, String recommendation, List<FashionSelectedOutfitStore.Option> options) {
        if(jdbc==null){transientPages.put(List.of(user,recommendation),List.copyOf(options));return;}
        try {
            jdbc.update("DELETE FROM fashion_external_outfit_pages WHERE scoped_user_id=? AND expires_at<=CURRENT_TIMESTAMP(6)", user);
            jdbc.update("""
                INSERT INTO fashion_external_outfit_pages(scoped_user_id,recommendation_id,options_json,expires_at)
                VALUES(?,?,?,TIMESTAMPADD(HOUR,2,CURRENT_TIMESTAMP(6)))
                """, user, recommendation, json.writeValueAsString(options));
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot save outfit options", invalid);
        }
    }

    public List<FashionSelectedOutfitStore.Option> find(String user, String recommendation) {
        if(jdbc==null){var values=transientPages.getIfPresent(List.of(user,recommendation));return values==null?List.of():values;}
        var rows = jdbc.query("""
            SELECT options_json FROM fashion_external_outfit_pages
            WHERE scoped_user_id=? AND recommendation_id=? AND expires_at>CURRENT_TIMESTAMP(6)
            """, (rs, n) -> rs.getString(1), user, recommendation);
        if (rows.isEmpty()) return List.of();
        try {
            return json.readValue(rows.getFirst(), new TypeReference<List<FashionSelectedOutfitStore.Option>>() { });
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Stored outfit options invalid", invalid);
        }
    }
}
