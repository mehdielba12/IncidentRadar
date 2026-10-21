package com.incidentradar.api.audit;

import com.incidentradar.api.apikey.ApiKeyFilter;
import com.incidentradar.api.apikey.ApiKeyService;
import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Records every successful change (POST, PUT, PATCH, DELETE answered below 400) made by a signed-in user: method,
 * route template and path variables, never the body. Ingestion, chat-like traffic and sign-in are left out. A failure
 * to record never fails the request.
 */
@Component
public class AuditInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(AuditInterceptor.class);
    private static final Set<String> METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");
    /** Not changes worth auditing, or no signed-in user behind them. */
    static final List<String> IGNORED = List.of(
            "/api/ingest",
            "/api/demo",
            "/api/assistant",
            "/api/integrations",
            "/api/auth/login",
            "/api/auth/signup",
            "/api/auth/logout",
            "/api/invitations/accept",
            "/api/incidents/{id}/war-room/messages");

    private final AuditService audit;

    public AuditInterceptor(AuditService audit) {
        this.audit = audit;
    }

    @Override
    public void afterCompletion(
            HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        if (!(handler instanceof HandlerMethod)
                || !METHODS.contains(request.getMethod())
                || response.getStatus() >= 400) {
            return;
        }
        var route = (String) request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (route == null || IGNORED.stream().anyMatch(route::startsWith)) {
            return;
        }
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !(authentication.getPrincipal() instanceof AuthenticatedUser user)) {
            return;
        }
        var key = (ApiKeyService.KeyPrincipal) request.getAttribute(ApiKeyFilter.ATTRIBUTE);
        @SuppressWarnings("unchecked")
        var variables = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        try {
            audit.record(
                    user,
                    key,
                    new AuditService.Change(
                            request.getMethod(), route, variables, response.getStatus(), request.getRemoteAddr()));
        } catch (RuntimeException e) {
            log.warn("Audit entry not recorded for {} {}: {}", request.getMethod(), route, e.getMessage());
        }
    }

    /** Registers the interceptor on the API. */
    @Configuration(proxyBeanMethods = false)
    static class Registration implements WebMvcConfigurer {
        private final AuditInterceptor interceptor;

        Registration(AuditInterceptor interceptor) {
            this.interceptor = interceptor;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            registry.addInterceptor(interceptor).addPathPatterns("/api/**");
        }
    }
}
