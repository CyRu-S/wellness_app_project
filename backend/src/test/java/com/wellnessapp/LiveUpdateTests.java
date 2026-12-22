package com.wellnessapp;

import com.wellnessapp.config.LiveUpdateConfig;
import com.wellnessapp.service.LiveUpdateService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.HandlerInterceptor;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LiveUpdateTests {
    @Test void committedSuccessfulWritesInvalidateButReadsFailuresAndAnalysisDoNot() throws Exception {
        var updates = mock(LiveUpdateService.class);
        var handlers = new ArrayList<HandlerInterceptor>();
        var registry = new InterceptorRegistry() {
            @Override public org.springframework.web.servlet.config.annotation.InterceptorRegistration addInterceptor(HandlerInterceptor handler) {
                handlers.add(handler); return super.addInterceptor(handler);
            }
        };
        new LiveUpdateConfig(updates).addInterceptors(registry);
        var handler = handlers.getFirst();
        var response = new MockHttpServletResponse();
        handler.postHandle(new MockHttpServletRequest("GET", "/api/meal-posts"), response, new Object(), null);
        verifyNoInteractions(updates);
        response.setStatus(422);
        handler.postHandle(new MockHttpServletRequest("POST", "/api/meal-posts"), response, new Object(), null);
        verifyNoInteractions(updates);
        response.setStatus(201);
        handler.postHandle(new MockHttpServletRequest("POST", "/api/meal-posts"), response, new Object(), null);
        verify(updates).changed(argThat(tags -> tags.containsAll(Set.of("today", "meals", "history", "plan"))));
        clearInvocations(updates);
        handler.postHandle(new MockHttpServletRequest("POST", "/api/water"), response, new Object(), null);
        verify(updates).changed(argThat(tags -> tags.containsAll(Set.of("today", "leaderboard", "shared"))
                && !tags.contains("plan") && !tags.contains("history")));
    }

    @Test void loginBudgetIsCaseInsensitiveAndIndependentOfRecovery() {
        var limit = new com.wellnessapp.security.AuthThrottle();
        for (int i = 0; i < 12; i++) limit.check("login", "member@example.test");
        assertThatThrownBy(() -> limit.check("login", " Member@example.test "))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class).hasMessageContaining("429");
        limit.check("forgot", "member@example.test");
        limit.check("login", "other@example.test");
    }

    @Test void streamsHaveBoundedPerAccountConnectionsAndReleaseThemOnShutdown() {
        try (var updates = new AutoClosingUpdates()) {
            for (int i = 0; i < 5; i++) updates.service.subscribe("member");
            assertThatThrownBy(() -> updates.service.subscribe("member"))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
            assertThatCode(() -> updates.service.subscribe("another-member")).doesNotThrowAnyException();
        }
    }

    private static class AutoClosingUpdates implements AutoCloseable {
        final LiveUpdateService service = new LiveUpdateService();
        public void close() { service.close(); }
    }
}
