package com.example.ykdsummer.common.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiSecurityFilterTest {

    @Test
    void blocksRemoteDebugApiButAllowsLoopbackAndNonApiRoutes() throws Exception {
        ApiSecurityProperties properties = new ApiSecurityProperties();
        ApiSecurityFilter filter = new ApiSecurityFilter(properties);

        MockHttpServletRequest remote = new MockHttpServletRequest("POST", "/api/ilink/send");
        remote.setRemoteAddr("192.168.1.20");
        MockHttpServletResponse denied = new MockHttpServletResponse();
        filter.doFilter(remote, denied, new MockFilterChain());
        assertThat(denied.getStatus()).isEqualTo(403);
        assertThat(denied.getContentAsString()).contains("localhost-only");

        MockHttpServletRequest local = new MockHttpServletRequest("GET", "/api/ilink/status");
        local.setRemoteAddr("127.0.0.1");
        MockHttpServletResponse allowed = new MockHttpServletResponse();
        filter.doFilter(local, allowed, new MockFilterChain());
        assertThat(allowed.getStatus()).isEqualTo(200);

        MockHttpServletRequest publicRoute = new MockHttpServletRequest("GET", "/actuator/health");
        publicRoute.setRemoteAddr("192.168.1.20");
        MockHttpServletResponse publicResponse = new MockHttpServletResponse();
        filter.doFilter(publicRoute, publicResponse, new MockFilterChain());
        assertThat(publicResponse.getStatus()).isEqualTo(200);
    }
}
