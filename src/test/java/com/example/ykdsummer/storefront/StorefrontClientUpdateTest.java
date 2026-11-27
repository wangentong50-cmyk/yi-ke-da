package com.example.ykdsummer.storefront;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.localchat.LocalChatEventStore;
import com.example.ykdsummer.storefront.StorefrontIdentityRepository.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class StorefrontClientUpdateTest {
    @Test void originlessOldClientGetsRefreshInstructionsBeforeAnySelectionOrQueueMutation(){
        var contexts=new StorefrontActionContextService(null,new ObjectMapper(),null,null,null,null,null,null);
        assertThatThrownBy(()->contexts.validate("journey","user",new StorefrontAgentController.WorkflowPayload("FIND_COMPANION")))
            .isInstanceOf(StorefrontActionContextService.ClientRefreshRequired.class).hasMessageContaining("刷新页面","会保留");
        var identities=mock(StorefrontIdentityService.class);var turns=mock(StorefrontTurnStore.class);
        var controller=new StorefrontAgentController(identities,mock(LocalChatEventStore.class),mock(LocalImageAssetStore.class),turns,
            mock(StorefrontMessageProcessor.class),mock(StorefrontPhotoDraftService.class),mock(StorefrontPhotoConsentStore.class),new StorefrontProperties());
        controller.setActionContexts(contexts);Instant now=Instant.now();
        var journey=new Journey("journey",1,"device","GUEST","visitor",null,"conversation","user","ACTIVE",1,now,now,now.plusSeconds(600),null,null);
        var session=new Session("hash",1,"store","门店","device","kiosk","GUEST",null,null,"journey","user",now,now,now.plusSeconds(600),journey);
        when(identities.validCsrf("session","csrf")).thenReturn(true);when(identities.current("session","device")).thenReturn(Optional.of(session));
        var request=new MockHttpServletRequest();request.setCookies(new Cookie(StorefrontController.SESSION_COOKIE,"session"),new Cookie(StorefrontController.DEVICE_COOKIE,"device"));
        var response=controller.workflow("csrf","request",new StorefrontAgentController.WorkflowRequest("FIND_COMPANION"),request);
        assertThat(response.getStatusCode().value()).isEqualTo(409);
        assertThat(((StorefrontAgentController.ErrorView)response.getBody()).code()).isEqualTo("CLIENT_REFRESH_REQUIRED");
        verify(turns,never()).enqueue(any(),any(),any(),any(),any(),any());
    }
    @Test void invalidModernProofStillUsesContextProtectionRatherThanClientUpgradeBypass(){
        var contexts=new StorefrontActionContextService(null,new ObjectMapper(),null,null,null,null,null,null);
        try{contexts.validate("journey","user",new StorefrontAgentController.WorkflowPayload("FIND_COMPANION","source","forged",false));fail("Should reject");}
        catch(IllegalArgumentException error){assertThat(StorefrontActionContextService.errorCode(error)).isEqualTo("ACTION_CONTEXT_CHANGED");}
    }
    @Test void responseVersionIsDerivedFromActuallyServedHtmlAndDoesNotRelaxLoopbackProtection()throws Exception{
        var properties=new StorefrontProperties();properties.setEnabled(true);var filter=new StorefrontAccessFilter(properties);
        var request=new MockHttpServletRequest("GET","/api/storefront/session");request.setRemoteAddr("127.0.0.1");var response=new MockHttpServletResponse();
        filter.doFilter(request,response,(r,s)->{});
        assertThat(response.getHeader("X-Storefront-UI-Version")).isEqualTo(StorefrontAccessFilter.uiVersion()).isNotBlank();
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        request=new MockHttpServletRequest("GET","/api/storefront/session");request.setRemoteAddr("192.0.2.1");response=new MockHttpServletResponse();
        filter.doFilter(request,response,(r,s)->fail("Nonlocal insecure request must stay blocked"));assertThat(response.getStatus()).isEqualTo(403);
    }
}
