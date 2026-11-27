package com.example.ykdsummer.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Rejects non-loopback access to unauthenticated /api debug/acceptance endpoints by default. */
@Component
public class ApiSecurityFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(ApiSecurityFilter.class);
    private final ApiSecurityProperties properties;

    public ApiSecurityFilter(ApiSecurityProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!properties.isLocalhostOnly() || !isApiPath(request.getRequestURI())
                || isLoopback(request.getRemoteAddr())) {
            chain.doFilter(request, response);
            return;
        }
        log.warn("Rejected non-loopback API request, method={}, path={}, remoteHash={}",
                request.getMethod(), request.getRequestURI(),
                Integer.toHexString(java.util.Objects.hashCode(request.getRemoteAddr())));
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"error\":\"forbidden\",\"message\":\"API is localhost-only\"}");
    }

    private static boolean isApiPath(String value) {
        return value != null && (value.equals("/api") || value.startsWith("/api/"));
    }

    static boolean isLoopback(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            return InetAddress.getByName(value).isLoopbackAddress();
        } catch (UnknownHostException invalid) {
            return false;
        }
    }
}
