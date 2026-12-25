package com.zcrag.auth;

import com.zcrag.config.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor
public class OriginCheckFilter extends OncePerRequestFilter {

    private final AppProperties appProperties;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String origin = request.getHeader("Origin");
        if (origin != null && !origin.isBlank()) {
            String allowed = appProperties.getAuth().getAllowedOrigins();
            boolean ok;
            if (allowed != null && !allowed.isBlank()) {
                Set<String> allowedSet = Arrays.stream(allowed.split(","))
                        .map(s -> s.trim().toLowerCase(Locale.ROOT))
                        .filter(s -> !s.isEmpty())
                        .collect(Collectors.toSet());
                ok = allowedSet.contains(origin.toLowerCase(Locale.ROOT));
            } else {
                String host = request.getHeader("Host");
                try {
                    java.net.URI uri = java.net.URI.create(origin);
                    String scheme = uri.getScheme();
                    ok = host != null && uri.getAuthority() != null
                            && ("http".equals(scheme) || "https".equals(scheme))
                            && uri.getAuthority().equalsIgnoreCase(host);
                } catch (IllegalArgumentException e) {
                    ok = false;
                }
            }
            if (!ok) {
                log.warn("Blocked cross-origin request: origin={} host={}", origin, request.getHeader("Host"));
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":403,\"message\":\"跨站请求被拒绝\"}");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
