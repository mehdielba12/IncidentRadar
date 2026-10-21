package com.incidentradar.client.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.incidentradar.client.IncidentRadarClient;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

class RequestMetricsFilterTest {

    private IncidentRadarClient client;
    private RequestMetricsFilter filter;

    @BeforeEach
    void setUp() {
        // Nothing listens on port 9 and nothing is flushed during the test: events stay buffered.
        client = IncidentRadarClient.builder("http://127.0.0.1:9", "ir_abcdefgh_" + "s".repeat(43))
                .flushInterval(Duration.ofHours(1))
                .maxAttempts(1)
                .build();
        filter = new RequestMetricsFilter(client);
    }

    @AfterEach
    void tearDown() {
        client.close();
    }

    private static MockHttpServletRequest request(String path, String pattern) {
        var request = new MockHttpServletRequest("GET", path);
        if (pattern != null) {
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, pattern);
        }
        return request;
    }

    @Test
    void recordsEveryRequestUnderItsNormalisedRoute() throws Exception {
        filter.doFilter(
                request("/api/orders/42", "/api/orders/{id}"), new MockHttpServletResponse(), new MockFilterChain());

        assertThat(client.stats().buffered()).isEqualTo(1);
        assertThat(RequestMetricsFilter.route(request("/api/orders/42", "/api/orders/{id}")))
                .isEqualTo("/api/orders/{id}");
        assertThat(RequestMetricsFilter.route(request("/nothing/here", null))).isEqualTo("/unmatched");
    }

    @Test
    void givesEachRequestAnIdAvailableInTheLogsDuringTheRequest() throws Exception {
        var seenInMdc = new AtomicReference<String>();
        var response = new MockHttpServletResponse();

        filter.doFilter(
                request("/api/products", "/api/products"),
                response,
                new MockFilterChain(
                        new HttpServlet() {},
                        (req, res, chain) -> seenInMdc.set(MDC.get(RequestMetricsFilter.MDC_KEY))));

        String id = response.getHeader(RequestMetricsFilter.REQUEST_ID_HEADER);
        assertThat(id).isNotBlank().isEqualTo(seenInMdc.get());
        assertThat(MDC.get(RequestMetricsFilter.MDC_KEY)).isNull(); // cleared after the request
    }

    @Test
    void reusesAValidIncomingRequestIdButReplacesAnUnsafeOne() throws Exception {
        var valid = request("/api/products", "/api/products");
        valid.addHeader(RequestMetricsFilter.REQUEST_ID_HEADER, "upstream-123");
        var validResponse = new MockHttpServletResponse();
        filter.doFilter(valid, validResponse, new MockFilterChain());

        var unsafe = request("/api/products", "/api/products");
        unsafe.addHeader(RequestMetricsFilter.REQUEST_ID_HEADER, "bad\nid injected");
        var unsafeResponse = new MockHttpServletResponse();
        filter.doFilter(unsafe, unsafeResponse, new MockFilterChain());

        assertThat(validResponse.getHeader(RequestMetricsFilter.REQUEST_ID_HEADER))
                .isEqualTo("upstream-123");
        assertThat(unsafeResponse.getHeader(RequestMetricsFilter.REQUEST_ID_HEADER))
                .doesNotContain("\n", "injected");
    }

    @Test
    void stillRecordsTheRequestWhenTheApplicationThrows() {
        var failing = new MockFilterChain(new HttpServlet() {}, (req, res, chain) -> {
            throw new ServletException("boom");
        });

        assertThatThrownBy(() ->
                        filter.doFilter(request("/api/orders", "/api/orders"), new MockHttpServletResponse(), failing))
                .isInstanceOf(ServletException.class);
        assertThat(client.stats().buffered()).isEqualTo(1);
        assertThat(MDC.get(RequestMetricsFilter.MDC_KEY)).isNull();
    }
}
