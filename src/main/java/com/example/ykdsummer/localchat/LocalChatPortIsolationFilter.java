package com.example.ykdsummer.localchat;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class LocalChatPortIsolationFilter extends OncePerRequestFilter {
    private final LocalChatProperties properties;

    public LocalChatPortIsolationFilter(LocalChatProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean workbenchPath = path.equals("/local-chat") || path.startsWith("/local-chat/")
                || path.equals("/api/local-chat") || path.startsWith("/api/local-chat/");
        if (!properties.isEnabled()) {
            if (workbenchPath) response.sendError(HttpServletResponse.SC_NOT_FOUND);
            else chain.doFilter(request, response);
            return;
        }
        boolean workbenchPort = request.getLocalPort() == properties.getPort();
        if (workbenchPath != workbenchPort) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        if (workbenchPort) {
            if (!isLoopback(request.getRemoteAddr())) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            response.setHeader("Cache-Control", "no-store");
            response.setHeader("X-Content-Type-Options", "nosniff");
        }
        chain.doFilter(request, response);
    }

    private static boolean isLoopback(String remoteAddress) {
        try {
            return remoteAddress != null && InetAddress.getByName(remoteAddress).isLoopbackAddress();
        } catch (UnknownHostException invalid) {
            return false;
        }
    }
}
