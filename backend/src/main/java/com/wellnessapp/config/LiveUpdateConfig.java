package com.wellnessapp.config;

import com.wellnessapp.service.LiveUpdateService;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.*;
import org.springframework.web.servlet.config.annotation.*;

@Configuration @RequiredArgsConstructor
public class LiveUpdateConfig implements WebMvcConfigurer {
    private final LiveUpdateService updates;

    @Override public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override public void postHandle(HttpServletRequest request, HttpServletResponse response,
                                             Object handler, ModelAndView view) {
                // Controller/service transactions have committed before postHandle.
                // Failed writes, reads, camera analysis and presence never invalidate views.
                if (response.getStatus() >= 200 && response.getStatus() < 300
                        && java.util.Set.of("POST", "PUT", "PATCH", "DELETE").contains(request.getMethod())) {
                    updates.changed(tagsFor(request.getRequestURI().substring(request.getContextPath().length())));
                }
            }
        }).addPathPatterns("/api/meal-posts/**", "/api/meals/**", "/api/plans/**", "/api/water", "/api/activities",
                "/api/profile/**", "/api/admin/plans/**", "/api/admin/users/**", "/api/admin/member-access/**",
                "/api/admin/attention/**", "/api/admin/hydration/**", "/api/admin/products/**", "/api/shared-members/**",
                "/api/notifications/**")
                .excludePathPatterns("/api/meals/analyze");
    }

    static java.util.Set<String> tagsFor(String path) {
        var tags = new java.util.HashSet<>(java.util.Set.of("today", "directory", "journal", "shared", "attention", "leaderboard"));
        if (path.equals("/api/water") || path.endsWith("/water-goal")) return tags;
        if (path.startsWith("/api/activities")) { tags.add("activity"); return tags; }
        if (path.startsWith("/api/meal-posts") || path.startsWith("/api/meals")) {
            tags.addAll(java.util.Set.of("meals", "history", "plan")); return tags;
        }
        if (path.startsWith("/api/admin/member-access")) return java.util.Set.of("access", "shared", "journal", "directory", "plan");
        if (path.startsWith("/api/notifications")) return java.util.Set.of("notifications");
        if (path.startsWith("/api/admin/hydration")) return java.util.Set.of("hydration", "attention", "shared");
        if (path.startsWith("/api/admin/attention") || path.contains("/nudge")) return java.util.Set.of("attention", "shared", "journal");
        if (path.startsWith("/api/profile")) { tags.add("profile"); return tags; }
        if (path.startsWith("/api/admin/products")) return java.util.Set.of("products", "plan", "meals");
        if (path.startsWith("/api/plans") || path.startsWith("/api/admin/plans") || path.matches("/api/shared-members/\\d+/plan.*")) {
            tags.addAll(java.util.Set.of("plan", "meals")); return tags;
        }
        return java.util.Set.of("*");
    }
}
