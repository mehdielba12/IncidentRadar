package com.incidentradar.api.demo;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/** Starts a failure on the demo service, through its chaos endpoint on the internal network. */
@Component
public class FailureInjector {

    private final RestClient http;
    private final String url;

    public FailureInjector(DemoProperties properties) {
        var client =
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.http = RestClient.builder().requestFactory(factory).build();
        this.url = properties.chaosUrl();
    }

    /** The demo service stops the failure by itself after {@code duration}. */
    public void start(DemoScenario scenario, Duration duration) {
        http.put()
                .uri(url)
                .body(Map.of(
                        "errorRate", scenario.errorRate,
                        "extraLatencyMs", scenario.extraLatencyMs,
                        "durationSeconds", duration.toSeconds()))
                .retrieve()
                .toBodilessEntity();
    }
}
