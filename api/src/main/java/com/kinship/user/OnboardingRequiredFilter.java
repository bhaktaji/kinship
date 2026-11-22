package com.kinship.user;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kinship.common.security.UserPrincipal;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Blocks discovery, groups, events, messaging and matching until the signed-in
 * user has a complete profile. Profile editing, notifications, interests,
 * images and auth stay reachable so onboarding can finish and be resumed.
 */
@Component
public class OnboardingRequiredFilter extends OncePerRequestFilter {

    /** Paths a user with an incomplete profile may still call. */
    private static final List<String> ALLOWED_PREFIXES = List.of(
            "/v1/auth/", "/v1/users/me", "/v1/interests", "/v1/notifications",
            "/v1/images", "/v1/ws", "/healthz", "/readyz", "/error");

    private final UserRepository users;
    private final ObjectMapper objectMapper;

    public OnboardingRequiredFilter(UserRepository users, ObjectMapper objectMapper) {
        this.users = users;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            chain.doFilter(request, response);
            return;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith("/v1/") || allowed(path)) {
            chain.doFilter(request, response);
            return;
        }
        boolean completed = users.findById(principal.id())
                .map(UserRecord::onboardingCompleted)
                .orElse(true);
        if (completed) {
            chain.doFilter(request, response);
            return;
        }
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        objectMapper.writeValue(response.getWriter(), Map.of("error", Map.of(
                "code", "ONBOARDING_REQUIRED",
                "message", "Complete your profile before using this part of Kinship")));
    }

    private boolean allowed(String path) {
        for (String prefix : ALLOWED_PREFIXES) {
            if (path.equals(prefix) || path.startsWith(prefix.endsWith("/") ? prefix : prefix + "/")) {
                return true;
            }
        }
        return false;
    }
}
