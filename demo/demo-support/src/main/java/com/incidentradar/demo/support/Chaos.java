package com.incidentradar.demo.support;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Failure injection for the demo: {@code PUT /admin/chaos {"errorRate": 0.3, "extraLatencyMs": 1500}}
 * makes 30 % of {@code /api/**} requests fail with a 500 and adds 1.5 s to every request;
 * {@code DELETE /admin/chaos} restores normal behaviour. With {@code "durationSeconds": 120} the failure
 * stops by itself after two minutes, even if whoever started it never comes back (public demo).
 *
 * <p>Demo only: the endpoint has no authentication and must never be exposed publicly.
 */
@Configuration(proxyBeanMethods = false)
public class Chaos {

    private static final Logger log = LoggerFactory.getLogger(Chaos.class);

    /** @param until when the failure stops by itself; null to keep it until it is reset */
    public record Settings(double errorRate, long extraLatencyMs, Instant until) {
        static final Settings NONE = new Settings(0, 0, null);
    }

    public record Request(double errorRate, long extraLatencyMs, Long durationSeconds) {}

    private volatile Settings settings = Settings.NONE;

    public Settings settings() {
        Settings current = settings;
        return current.until() != null && Instant.now().isAfter(current.until()) ? Settings.NONE : current;
    }

    @Bean
    WebMvcConfigurer chaosInterceptor() {
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(new HandlerInterceptor() {
                            @Override
                            public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler)
                                    throws InterruptedException {
                                Settings current = settings();
                                if (current.extraLatencyMs() > 0) {
                                    Thread.sleep(current.extraLatencyMs());
                                }
                                if (ThreadLocalRandom.current().nextDouble() < current.errorRate()) {
                                    log.error("Simulated failure on {} {}", req.getMethod(), req.getRequestURI());
                                    throw new ResponseStatusException(
                                            HttpStatus.INTERNAL_SERVER_ERROR, "Simulated failure");
                                }
                                return true;
                            }
                        })
                        .addPathPatterns("/api/**");
            }
        };
    }

    /** Registered automatically as a member class of this configuration. */
    @RestController
    @RequestMapping("/admin/chaos")
    public static class ChaosController {

        private final Chaos chaos;

        public ChaosController(Chaos chaos) {
            this.chaos = chaos;
        }

        @GetMapping
        public Settings get() {
            return chaos.settings();
        }

        @PutMapping
        public Settings set(@RequestBody Request requested) {
            double rate = Math.clamp(requested.errorRate(), 0, 1);
            long latency = Math.clamp(requested.extraLatencyMs(), 0, 30_000);
            Instant until = requested.durationSeconds() == null
                    ? null
                    : Instant.now().plusSeconds(Math.clamp(requested.durationSeconds(), 1, 3600));
            chaos.settings = new Settings(rate, latency, until);
            log.warn("Chaos enabled: error rate {}, extra latency {} ms, until {}", rate, latency, until);
            return chaos.settings;
        }

        @DeleteMapping
        public Map<String, String> reset() {
            chaos.settings = Settings.NONE;
            log.warn("Chaos disabled");
            return Map.of("status", "normal");
        }
    }
}
