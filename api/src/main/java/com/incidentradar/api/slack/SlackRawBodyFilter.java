package com.incidentradar.api.slack;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Keeps the exact bytes Slack signed. Spring rebuilds the body of a form post from its decoded parameters (with its
 * own encoding: {@code +} for spaces…), which would no longer match Slack's signature; so the body of the Slack
 * endpoint is read here, before anything parses it, and handed to the controller as a request attribute.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SlackRawBodyFilter extends OncePerRequestFilter {

    static final String ATTRIBUTE = "com.incidentradar.api.slack.rawBody";
    /** Slack's interaction payloads are a few kilobytes. */
    static final int MAX_BYTES = 64 * 1024;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !"POST".equals(request.getMethod()) || !SlackController.PATH.equals(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES) {
            response.sendError(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
            return;
        }
        request.setAttribute(ATTRIBUTE, new String(body, StandardCharsets.UTF_8));
        chain.doFilter(request, response);
    }
}
