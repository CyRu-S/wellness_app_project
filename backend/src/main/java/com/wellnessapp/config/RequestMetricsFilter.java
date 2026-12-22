package com.wellnessapp.config;

import com.wellnessapp.security.AuthThrottle;
import com.wellnessapp.service.OperationMetrics;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

@Component
@Order(-101)
@RequiredArgsConstructor
public class RequestMetricsFilter extends OncePerRequestFilter {
    private final OperationMetrics metrics;
    private final AuthThrottle throttle;

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                               FilterChain chain) throws IOException, ServletException {
        long start = System.nanoTime();
        String id = UUID.randomUUID().toString();
        response.setHeader("X-Request-Id", id);
        boolean completed = false;
        try (var ignored = MDC.putCloseable("requestId", id)) {
            if ("POST".equals(request.getMethod()) && request.getRequestURI().startsWith(request.getContextPath() + "/api/auth/")
                    && !throttle.admitPeer(request.getRemoteAddr())) {
                response.setStatus(429);
                response.setHeader("Retry-After", "60");
                response.setContentType("application/json");
                response.getWriter().write("{\"message\":\"Try again in one minute\"}");
            } else chain.doFilter(request, response);
            completed = true;
        } finally {
            Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
            String route = pattern != null && pattern.toString().startsWith("/api/") ? pattern.toString() : "unmapped";
            int status = completed ? response.getStatus() : 500;
            metrics.record("http." + route + "." + status / 100 + "xx", start, status >= 400, 0);
        }
    }
}
