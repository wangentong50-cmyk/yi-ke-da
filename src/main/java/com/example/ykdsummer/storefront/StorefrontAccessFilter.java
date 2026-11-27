package com.example.ykdsummer.storefront;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Prevents the customer surface from being served accidentally or over an insecure public connection. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 21)
public class StorefrontAccessFilter extends OncePerRequestFilter {
    private final StorefrontProperties properties;
    private final String uiVersion = uiVersion();

    /** Read the delivered HTML marker so frontend and backend cannot maintain separate version constants. */
    static String uiVersion() {
        try(var input=StorefrontAccessFilter.class.getResourceAsStream("/static/storefront/index.html")) {
            if(input==null)return "";
            String html=new String(input.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            var matcher=java.util.regex.Pattern.compile("/storefront/storefront\\.js\\?v=([^\"&\\s]+)").matcher(html);
            return matcher.find()?matcher.group(1):"";
        }catch(IOException unavailable){return "";}
    }

    public StorefrontAccessFilter(StorefrontProperties properties) {
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean storefront = path.equals("/storefront") || path.startsWith("/storefront/")
                || path.equals("/api/storefront") || path.startsWith("/api/storefront/");
        if (!storefront) { chain.doFilter(request, response); return; }
        if (!properties.isEnabled()) { response.sendError(HttpServletResponse.SC_NOT_FOUND); return; }
        if (!request.isSecure() && !isLoopback(request.getRemoteAddr())) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN); return;
        }
        response.setHeader("Cache-Control", "no-store");
        if(!uiVersion.isBlank())response.setHeader("X-Storefront-UI-Version",uiVersion);
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; "
                + "img-src 'self' data: blob:; connect-src 'self'; object-src 'none'; frame-ancestors 'none'");
        chain.doFilter(request, response);
    }

    private static boolean isLoopback(String address) {
        try { return address != null && InetAddress.getByName(address).isLoopbackAddress(); }
        catch (UnknownHostException invalid) { return false; }
    }
}
