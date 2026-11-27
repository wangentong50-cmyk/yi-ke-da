package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class StorefrontPhotoConsentStoreTest {
    @Test
    void consentLookupIsBoundToJourneyTypeAndCurrentNoticeVersion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        StorefrontPhotoConsentStore store = new StorefrontPhotoConsentStore(jdbc);
        String journeyId = UUID.randomUUID().toString();
        when(jdbc.queryForObject(anyString(), eq(Integer.class), any(Object[].class))).thenReturn(1);

        assertThat(store.isGranted(journeyId, "notice-v3")).isTrue();
        org.mockito.Mockito.verify(jdbc).queryForObject(anyString(), eq(Integer.class),
                eq(journeyId), eq(StorefrontPhotoConsentStore.CONSENT_TYPE), eq("notice-v3"));
    }
}
