package com.incidentradar.api.config;

import com.incidentradar.api.apikey.ApiKeyFilter;
import com.incidentradar.api.apikey.ApiKeyService;
import com.incidentradar.api.auth.SessionCookie;
import com.incidentradar.api.auth.TokenVersionAuthenticationConverter;
import com.incidentradar.api.ingest.IngestProperties;
import com.incidentradar.api.ingest.IngestionKeyAuthenticator;
import com.incidentradar.api.ingest.IngestionKeyFilter;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    /** Ingestion endpoints: applications authenticate with an ingestion key, never with a user token. */
    @Bean
    @Order(1)
    SecurityFilterChain ingestionFilterChain(
            HttpSecurity http,
            IngestionKeyAuthenticator authenticator,
            IngestProperties ingest,
            RateLimiter rateLimiter)
            throws Exception {
        // Per key: `burst` batches at once, refilled at `requestsPerSecond`; shared by all API instances.
        var limit = new RateLimiter.Limit(
                ingest.burst(), Duration.ofMillis(Math.round(ingest.burst() / ingest.requestsPerSecond() * 1000)));
        var keyFilter = new IngestionKeyFilter(authenticator, rateLimiter, limit, ingest.maxBodyBytes());
        return http.securityMatcher("/api/ingest/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(keyFilter, AnonymousAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth.anyRequest().hasRole("INGEST"))
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .build();
    }

    /** Everything else: users authenticate with a JWT access token. */
    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            TokenVersionAuthenticationConverter tokenConverter,
            SessionCookie sessionCookie,
            ApiKeyService apiKeys,
            RateLimiter rateLimiter)
            throws Exception {
        return http
                // API keys (irk_…) for scripts and CI; JWTs for people.
                .addFilterBefore(new ApiKeyFilter(apiKeys, rateLimiter), BearerTokenAuthenticationFilter.class)
                // Stateless. The browser's session cookie is protected against CSRF by SameSite=Strict
                // and a required custom header (see SessionCookie); Spring's CSRF tokens are not needed.
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> {})
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.requestMatchers(
                                HttpMethod.POST, "/api/auth/login", "/api/auth/signup")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/options", "/api/invitations/accept/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/invitations/accept")
                        .permitAll()
                        // Public status pages, and Slack's button clicks (authenticated by Slack's signature).
                        .requestMatchers(HttpMethod.GET, "/api/status/**")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/integrations/slack/actions")
                        .permitAll()
                        .requestMatchers("/api/docs", "/api/docs/**", "/api/swagger-ui/**")
                        .permitAll()
                        // Public demo (answers 404 unless DEMO_MODE is on): its status, and a visitor session.
                        .requestMatchers(HttpMethod.GET, "/api/demo")
                        .permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/demo/session")
                        .permitAll()
                        // Prometheus scrapes without a token: in deployments the actuator runs on a private
                        // management port (MANAGEMENT_PORT), never exposed publicly.
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/prometheus", "/error")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(rs -> rs.bearerTokenResolver(sessionCookie)
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(tokenConverter)))
                .build();
    }

    @Bean
    SecretKey jwtSigningKey(SecurityProperties properties) {
        return new SecretKeySpec(properties.jwt().secret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSigningKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSigningKey));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSigningKey) {
        return NimbusJwtDecoder.withSecretKey(jwtSigningKey)
                .macAlgorithm(MacAlgorithm.HS256)
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        // BCrypt by default; hashes are prefixed ({bcrypt}) so the algorithm can evolve later.
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(SecurityProperties properties) {
        var config = new CorsConfiguration();
        config.setAllowedOrigins(properties.corsAllowedOrigins());
        config.setAllowedMethods(List.of("GET", "POST", "PATCH", "PUT", "DELETE"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type", SessionCookie.CSRF_HEADER));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
