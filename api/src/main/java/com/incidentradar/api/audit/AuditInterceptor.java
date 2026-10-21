package com.incidentradar.api.audit;

import com.incidentradar.api.auth.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import tools.jackson.databind.json.JsonMapper;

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

    private final NamedParameterJdbcTemplate jdbc;
    private final JsonMapper json;

    public AuditInterceptor(NamedParameterJdbcTemplate jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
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
        @SuppressWarnings("unchecked")
        var variables = (Map<String, String>) request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        try {
            jdbc.update(
                    """
                    INSERT INTO audit_log (organization_id, actor_kind, actor_id, actor_name, method, route, path_variables,
                                           status, address)
                    SELECT :org, 'USER', :actor, u.full_name, :method, :route, CAST(:variables AS jsonb), :status, :address
                    FROM users u WHERE u.id = :actor
                    """,
                    new MapSqlParameterSource("org", user.organizationId())
                            .addValue("actor", user.id())
                            .addValue("method", request.getMethod())
                            .addValue("route", route)
                            .addValue("variables", json.writeValueAsString(variables == null ? Map.of() : variables))
                            .addValue("status", response.getStatus())
                            .addValue("address", request.getRemoteAddr()));
        } catch (RuntimeException e) {
            log.warn("Audit entry not recorded for {} {}: {}", request.getMethod(), route, e.getMessage());
        }
    }
}
