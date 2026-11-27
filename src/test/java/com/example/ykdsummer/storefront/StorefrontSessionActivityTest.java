package com.example.ykdsummer.storefront;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.*;
import java.time.*;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.crypto.password.PasswordEncoder;
import jakarta.servlet.http.Cookie;

class StorefrontSessionActivityTest {
    final Instant now = Instant.parse("2026-10-07T10:30:00Z");
    StorefrontIdentityRepository repository;
    StorefrontIdentityService identities;
    Session session;
    @BeforeEach void setup() {
        repository = mock(StorefrontIdentityRepository.class);
        var beans = new StaticListableBeanFactory(); beans.addBean("repo", repository);
        identities = new StorefrontIdentityService(beans.getBeanProvider(StorefrontIdentityRepository.class),
                new StorefrontProperties(), mock(PasswordEncoder.class), Clock.fixed(now, ZoneOffset.UTC));
        var journey = new Journey("j",1,"d","MEMBER",null,"m","c","u","NEW",0,
                now.minusSeconds(2640),now.minusSeconds(2640),now.plusSeconds(60),null,"");
        session = new Session(StorefrontIdentityService.hash("raw"),1,"store","门店","d","screen","MEMBER","m",
                "会员","j","u",now.minusSeconds(2640),now.minusSeconds(2640),now.plusSeconds(7200),journey);
        when(repository.activeDeviceByTokenHash(anyString(),eq(now)))
                .thenReturn(Optional.of(new Device("d",1,"store","门店","screen","屏幕",now)));
        when(repository.activeSession(session.sessionKeyHash(),now)).thenReturn(Optional.of(session));
    }
    @Test void readAndEventPollingDoNotChangeEitherExpiry() {
        assertThat(identities.current("raw","device")).contains(session);
        verify(repository,never()).touchSession(anyString(),any(),any());
        verify(repository,never()).touchActivity(anyString(),anyString(),any(),any(),any());
    }
    @Test void userActivityRenewsTheOwnedJourneyAndSessionTogether() {
        when(repository.touchActivity(session.sessionKeyHash(),"j",now,now.plusSeconds(28800),now.plusSeconds(2700))).thenReturn(true);
        assertThat(identities.activity("raw","device","j",false)).isEqualTo(session);
        verify(repository).touchActivity(session.sessionKeyHash(),"j",now,now.plusSeconds(28800),now.plusSeconds(2700));
    }
    @Test void waitingForARealTaskRenewsButAnUnsubstantiatedBusyFlagDoesNot() {
        assertThat(identities.activity("raw","device","j",true)).isEqualTo(session);
        verify(repository,never()).touchActivity(anyString(),anyString(),any(),any(),any());
        when(repository.hasPendingWork("j",now)).thenReturn(true);
        when(repository.touchActivity(anyString(),anyString(),any(),any(),any())).thenReturn(true);
        identities.activity("raw","device","j",true);
        verify(repository,times(1)).touchActivity(anyString(),eq("j"),eq(now),any(),any());
    }
    @Test void oldOrForeignJourneyDoesNotRenewTheCurrentCustomer() {
        assertThatThrownBy(()->identities.activity("raw","device","old",false)).hasMessage("JOURNEY_NOT_OWNED");
        verify(repository,never()).touchActivity(anyString(),anyString(),any(),any(),any());
    }
    @Test void revokedDuringRenewalNeverProducesAnAuthenticatedResponse() {
        assertThatThrownBy(()->identities.activity("raw","device","j",false)).hasMessage("SESSION_NOT_ACTIVE");
    }
    @Test void activityRejectsAnAlreadyExpiredJourneyInsteadOfRevivingIt() {
        var j=session.journey();
        var expired = new Journey(j.id(),j.storeId(),j.deviceId(),j.principalType(),j.visitorId(),j.memberId(),
                j.conversationId(),j.scopedUserId(),j.state(),j.revision(),j.startedAt(),j.lastActivityAt(),now.minusSeconds(1),null,"");
        var s=new Session(session.sessionKeyHash(),1,"store","门店","d","screen","MEMBER","m","会员","j","u",
                session.createdAt(),session.lastSeenAt(),session.expiresAt(),expired);
        when(repository.activeSession(session.sessionKeyHash(),now)).thenReturn(Optional.of(s));
        assertThatThrownBy(()->identities.activity("raw","device","j",false)).hasMessage("JOURNEY_NOT_ACTIVE");
        verify(repository,never()).touchActivity(anyString(),anyString(),any(),any(),any());
    }
    @Test void activityResponseRefreshesTheBrowserCookieAndCsrfIsRequired() {
        var service=mock(StorefrontIdentityService.class);
        var controller=new StorefrontController(service,new StorefrontProperties(),null,null,null);
        var request=new MockHttpServletRequest();request.setCookies(new Cookie(StorefrontController.SESSION_COOKIE,"raw"),
                new Cookie(StorefrontController.DEVICE_COOKIE,"device"));
        var response=new MockHttpServletResponse();
        assertThat(controller.activity("bad",new StorefrontController.ActivityRequest("j",false),request,response).getStatusCode().value()).isEqualTo(403);
        verify(service,never()).activity(anyString(),anyString(),anyString(),anyBoolean());
        when(service.validCsrf("raw","csrf")).thenReturn(true);
        when(service.activity("raw","device","j",false)).thenReturn(session);
        assertThat(controller.activity("csrf",new StorefrontController.ActivityRequest("j",false),request,response).getStatusCode().value()).isEqualTo(200);
        assertThat(response.getCookie(StorefrontController.SESSION_COOKIE)).isNotNull();
        assertThat(response.getCookie(StorefrontController.SESSION_COOKIE).getValue()).isEqualTo("raw");
        assertThat(response.getCookie(StorefrontController.SESSION_COOKIE).isHttpOnly()).isTrue();
    }
    @Test void idleExpirationIsBoundToTheDeviceAndOriginalJourney() {
        assertThatThrownBy(()->identities.expireIdle("raw","device","j")).hasMessage("IDLE_NOT_REACHED");
        when(repository.expireIdle(session.sessionKeyHash(),"d","j",now)).thenReturn(true);
        identities.expireIdle("raw","device","j");
        verify(repository,times(2)).expireIdle(session.sessionKeyHash(),"d","j",now);
    }
}
