package com.meetmind.meetmind_backend.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

/**
 * Grants the {@code ADMIN} role on {@code /actuator/**} to a request carrying a configured scrape
 * token, so metrics and Prometheus can stay closed to everyone else.
 *
 * <p>The management endpoints are served on the application port. {@code /actuator/health} and
 * {@code /actuator/info} have to stay public for platform health checks, but metrics describe
 * internal behaviour — endpoint latencies, pool usage, error rates — and were previously readable
 * by any authenticated user. They now need either a real ADMIN principal or this token.
 *
 * <p>When {@code meetmind.management.token} is blank the filter disables itself: metrics then stay
 * behind the ADMIN role, which no application user holds, so nothing is exposed by default.
 * The token is compared in constant time and is never logged.
 */
@Component
public class ManagementTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ManagementTokenFilter.class);
    private static final String PREFIX = "/actuator/";

    private final byte[] expectedToken;

    public ManagementTokenFilter(@Value("${meetmind.management.token:}") String token) {
        this.expectedToken = token == null ? new byte[0] : token.trim().getBytes(StandardCharsets.UTF_8);
        if (expectedToken.length == 0) {
            log.info("No management scrape token configured; metrics endpoints remain ADMIN-only");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return expectedToken.length == 0
                || !request.getRequestURI().startsWith(PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            byte[] presented = header.substring(7).trim().getBytes(StandardCharsets.UTF_8);
            if (MessageDigest.isEqual(expectedToken, presented)) {
                // Mark the request so a later JWT attempt cannot replace this principal.
                request.setAttribute("meetmind.management.authenticated", Boolean.TRUE);
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(
                                "management", null, List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            }
        }

        filterChain.doFilter(request, response);
    }
}