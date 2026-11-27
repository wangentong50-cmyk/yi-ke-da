package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StorefrontMediaRetentionServiceTest {
    @TempDir Path temporaryDirectory;

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void deletesAllJourneyAssetVersionsBeforeRedactingTimelineRows() {
        String journeyId = "4c9ebaa9-b4f9-4bd4-bd6e-3ccac32872c4";
        String owner = "storefront-timeline:" + journeyId;
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        LocalImageAssetStore assets = new LocalImageAssetStore(temporaryDirectory);
        StorefrontProperties properties = new StorefrontProperties();
        properties.setMediaRetention(Duration.ofDays(2));
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of(journeyId));
        var first = assets.saveIncoming(owner, "shirt", new byte[]{1, 2, 3}, "image/png");
        assets.saveRevision(owner, first.assetId(), "shirt revision", new byte[]{4, 5, 6}, null);

        new StorefrontMediaRetentionService(jdbc, assets, properties).purgeExpiredJourneys();

        assertThat(assets.recent(owner, 10)).isEmpty();
        verify(jdbc).update(contains("DELETE FROM storefront_photo_drafts"), eq(journeyId));
        verify(jdbc).update(contains("DELETE FROM storefront_web_timeline"), eq(journeyId));
        verify(jdbc).update(contains("DELETE FROM storefront_web_request"), eq(journeyId));
        verify(jdbc).update(contains("DELETE FROM storefront_journey_consents"), eq(journeyId));
        verify(jdbc).update(contains("SET media_purged_at"), eq(journeyId));
    }
}
