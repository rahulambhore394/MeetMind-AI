package com.meetmind.meetmind_backend.config;

import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class RateLimitingFilter implements Filter {

    private final RateLimiterService rateLimiterService;
    private final int authLimit;
    private final int authWindowSeconds;
    private final boolean trustForwardedFor;

    public RateLimitingFilter(
            RateLimiterService rateLimiterService,
            @Value("${ratelimit.auth.limit:5}") int authLimit,
            @Value("${ratelimit.auth.window-seconds:60}") int authWindowSeconds,
            @Value("${security.trust-forwarded-for:false}") boolean trustForwardedFor
    ) {
        this.rateLimiterService = rateLimiterService;
        this.authLimit = authLimit;
        this.authWindowSeconds = authWindowSeconds;
        this.trustForwardedFor = trustForwardedFor;
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        
        if (request instanceof HttpServletRequest httpRequest && response instanceof HttpServletResponse httpResponse) {
            String path = httpRequest.getRequestURI();
            String clientIp = getClientIp(httpRequest);
            
            boolean allowed = true;
            if (path.startsWith("/api/auth/login") || path.startsWith("/api/auth/register")) {
                allowed = rateLimiterService.isAllowed(clientIp, "auth", authLimit, authWindowSeconds);
            } else if (isMeetingCreate(httpRequest, path)) {
                allowed = rateLimiterService.isAllowed(clientIp, "meeting_create", 10, 60);
            } else if (isAiTrigger(httpRequest, path)) {
                // Each call costs a provider request, so they need their own bucket. Matching all of
                // /api/meetings used to lump uploads, chat posts and AI triggers into the
                // meeting-creation allowance and throttled ordinary use after ten calls a minute.
                allowed = rateLimiterService.isAllowed(clientIp, "ai_generate", 10, 60);
            } else if (path.startsWith("/api/chat") && httpRequest.getMethod().equals("POST")) {
                allowed = rateLimiterService.isAllowed(clientIp, "chat_send", 60, 60);
            }
            
            if (!allowed) {
                httpResponse.setStatus(429);
                httpResponse.setContentType("application/json");
                // Tell well-behaved clients when the window frees up, which is also what a proxy
                // or a mobile retry policy needs to back off instead of hammering the endpoint.
                httpResponse.setHeader("Retry-After", RateLimiterService.retryAfterSeconds(windowSecondsFor(path)));
                httpResponse.getWriter().write("{\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded. Please try again later.\"}");
                return;
            }
        }
        
        chain.doFilter(request, response);
    }

    /** The window that governs the bucket this path falls into; used for the Retry-After header. */
    private int windowSecondsFor(String path) {
        return path.startsWith("/api/auth/login") || path.startsWith("/api/auth/register")
                ? authWindowSeconds
                : 60;
    }

    /** Only the collection endpoint creates a meeting; everything below it is normal usage. */
    private boolean isMeetingCreate(HttpServletRequest request, String path) {
        return "POST".equalsIgnoreCase(request.getMethod()) && "/api/meetings".equals(trimTrailingSlash(path));
    }

    private boolean isAiTrigger(HttpServletRequest request, String path) {
        return "POST".equalsIgnoreCase(request.getMethod())
                && trimTrailingSlash(path).matches("/api/meetings/[^/]+/intelligence/(generate|analyze)");
    }

    private String trimTrailingSlash(String path) {
        return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
    }

    private String getClientIp(HttpServletRequest request) {
        // Only trust X-Forwarded-For when explicitly deployed behind a trusted proxy.
        // Reading it unconditionally lets any client spoof its IP and bypass limits.
        if (trustForwardedFor) {
            String xfHeader = request.getHeader("X-Forwarded-For");
            if (xfHeader != null && !xfHeader.isBlank()) {
                return xfHeader.split(",")[0].trim();
            }
        }
        return request.getRemoteAddr();
    }
}
