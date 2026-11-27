package com.example.ykdsummer.admin.web;

import com.example.ykdsummer.admin.config.AdminSecurityConfiguration;
import com.example.ykdsummer.admin.config.AdminWebProperties;
import com.example.ykdsummer.ai.service.AiCostLedger;
import com.example.ykdsummer.fashion.application.FashionDecisionEvidenceStore;
import jakarta.servlet.Filter;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.*;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

/** Runs the real security chain and port filter; provider and database adapters are isolated mocks. */
class AdminRecoverySecurityTest {
    AnnotationConfigWebApplicationContext context;MockMvc mvc;AiCostLedger ledger;
    @Configuration @EnableWebMvc @EnableWebSecurity
    @Import({AdminSecurityConfiguration.class,AiCostAdminController.class,AgentExpertRecoveryAdminController.class,com.example.ykdsummer.fashion.web.FashionColorReviewController.class})
    static class Config {
        @Bean AdminWebProperties properties(){var p=new AdminWebProperties();p.setEnabled(true);p.setPort(8081);p.setPassword("isolated-fixture-password");return p;}
        @Bean com.example.ykdsummer.fashion.application.FashionColorReviewService colorReview(){return mock(com.example.ykdsummer.fashion.application.FashionColorReviewService.class);}
        @Bean AiCostLedger ledger(){return mock(AiCostLedger.class);}
        @Bean FashionDecisionEvidenceStore evidence(){return mock(FashionDecisionEvidenceStore.class);}
    }
    @BeforeEach void setup() {
        context=new AnnotationConfigWebApplicationContext();context.setServletContext(new MockServletContext());
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("fixture",Map.of(
            "app.admin.enabled","true","app.ai.cost-ledger.enabled","true","app.persistence.enabled","true","app.storefront.enabled","true")));
        context.register(Config.class);context.refresh();
        ledger=context.getBean(AiCostLedger.class);
        mvc=MockMvcBuilders.webAppContextSetup(context).addFilters(context.getBean("springSecurityFilterChain",Filter.class)).build();
    }
    @AfterEach void close(){SecurityContextHolder.clearContext();if(context!=null)context.close();}
    MockHttpSession session(String role) {
        var auth=SecurityContextHolder.createEmptyContext();auth.setAuthentication(new TestingAuthenticationToken("operator-from-session","",role));
        var session=new MockHttpSession();session.setAttribute(HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,auth);return session;
    }
    MockHttpServletRequestBuilder admin(MockHttpServletRequestBuilder request){return request.with(r->{r.setLocalPort(8081);return r;});}
    String closure(){return "{\"owner\":\"owner\",\"scope\":\"journey\",\"actualCost\":0.5,\"reason\":\"receipt verified\",\"receipt\":\"fixture-receipt\"}";}
    @Test void colorReviewRequiresAdminAndCsrfAndPrivatePort()throws Exception {
        mvc.perform(get("/admin/color-review/queue").session(session("ROLE_ADMIN")).with(r->{r.setLocalPort(8092);return r;})).andExpect(status().isNotFound());
        mvc.perform(admin(get("/admin/color-review/queue").session(session("ROLE_USER")))).andExpect(status().isForbidden());
        mvc.perform(admin(post("/admin/color-review/1/publish").session(session("ROLE_ADMIN")).contentType("application/json").content("{}"))).andExpect(status().isForbidden());
        verifyNoInteractions(context.getBean(com.example.ykdsummer.fashion.application.FashionColorReviewService.class));
    }
    @Test void publicApplicationPortCannotReadOrMutateAdminLedger()throws Exception {
        mvc.perform(get("/admin/ai-cost/unresolved").session(session("ROLE_ADMIN")).with(r->{r.setLocalPort(8092);return r;}))
            .andExpect(status().isNotFound());verifyNoInteractions(ledger);
    }
    @Test void ordinaryUserCannotReadAdminRecovery()throws Exception {
        mvc.perform(admin(get("/admin/ai-cost/unresolved").session(session("ROLE_USER"))))
            .andExpect(status().isForbidden());verifyNoInteractions(ledger);
    }
    @Test void anonymousUserIsSentToAuthentication()throws Exception {
        mvc.perform(admin(get("/admin/ai-cost/unresolved"))).andExpect(status().is3xxRedirection());verifyNoInteractions(ledger);
    }
    @Test void authenticatedAdminStillRequiresCsrfForSettlement()throws Exception {
        mvc.perform(admin(post("/admin/ai-cost/call/reconcile").session(session("ROLE_ADMIN"))
            .contentType("application/json").content(closure()))).andExpect(status().isForbidden());verifyNoInteractions(ledger);
    }
    @Test void validSettlementUsesAuthenticatedOperatorAndDoesNotPermitReplay()throws Exception {
        var session=session("ROLE_ADMIN");var tokenRequest=new MockHttpServletRequest();tokenRequest.setSession(session);
        var repository=new HttpSessionCsrfTokenRepository();var token=repository.generateToken(tokenRequest);
        repository.saveToken(token,tokenRequest,new MockHttpServletResponse());
        new XorCsrfTokenRequestAttributeHandler().handle(tokenRequest,new MockHttpServletResponse(),()->token);
        String masked=((CsrfToken)tokenRequest.getAttribute(CsrfToken.class.getName())).getToken();
        var ticket=new AiCostLedger.Ticket("call","owner","journey",BigDecimal.ONE,"SIM_CNY");
        when(ledger.findTicket("call","owner","journey")).thenReturn(Optional.of(ticket));
        when(ledger.reconcileUnknown(eq(ticket),any(),anyString(),anyString(),anyString())).thenReturn(true);
        mvc.perform(admin(post("/admin/ai-cost/call/reconcile").session(session).header(token.getHeaderName(),masked)
            .contentType("application/json").content(closure()))).andExpect(status().isOk())
            .andExpect(jsonPath("$.replayPermitted").value(false));
        verify(ledger).reconcileUnknown(ticket,new BigDecimal("0.5"),"operator-from-session","receipt verified","fixture-receipt");
    }
}
