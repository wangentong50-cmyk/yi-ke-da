package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Journey;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.Session;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockMultipartFile;

class StorefrontPhotoUploadConsentTest {
    @Test
    void imageUploadRequiresTheCurrentJourneyPhotoConsentBeforeQueueing() {
        StorefrontIdentityService identities = mock(StorefrontIdentityService.class);
        StorefrontPhotoConsentStore consents = mock(StorefrontPhotoConsentStore.class);
        StorefrontMessageProcessor messages = mock(StorefrontMessageProcessor.class);
        StorefrontAgentController controller = new StorefrontAgentController(identities,
                mock(LocalChatEventStore.class), mock(LocalImageAssetStore.class), mock(StorefrontTurnStore.class),
                messages, mock(StorefrontPhotoDraftService.class), consents, new StorefrontProperties());

        Instant now = Instant.now();
        Journey journey = new Journey("journey-1", 1, "device-1", "GUEST", "visitor-1", null,
                "conversation-1", "guest:visitor-1", "ACTIVE", 1, now, now, now.plusSeconds(600), null, null);
        Session session = new Session("session-hash", 1, "store", "门店", "device-1", "kiosk-1",
                "GUEST", null, null, "journey-1", "guest:visitor-1", now, now,
                now.plusSeconds(600), journey);
        when(identities.validCsrf("session-token", "csrf-token")).thenReturn(true);
        when(identities.current("session-token", "device-token")).thenReturn(Optional.of(session));
        when(consents.isGranted("journey-1", "LOCAL-TEST-v1")).thenReturn(false);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setCookies(new Cookie(StorefrontController.SESSION_COOKIE, "session-token"),
                new Cookie(StorefrontController.DEVICE_COOKIE, "device-token"));
        MockMultipartFile photo = new MockMultipartFile("images", "top.jpg", "image/jpeg", new byte[]{1, 2, 3});

        var response = controller.send("csrf-token", "request-1", "帮我搭配", null, List.of(photo), null, null, request);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PRECONDITION_REQUIRED);
        assertThat(response.getBody()).isInstanceOf(StorefrontAgentController.ErrorView.class);
        assertThat(((StorefrontAgentController.ErrorView) response.getBody()).code())
                .isEqualTo("PHOTO_CONSENT_REQUIRED");
        verify(messages, never()).enqueue(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }
}
