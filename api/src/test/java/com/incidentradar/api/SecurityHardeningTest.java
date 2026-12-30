package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.incidentradar.api.auth.SessionCookie;
import com.incidentradar.api.config.SecurityProperties;
import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.api.ratelimit.RateLimiter.Limit;
import com.incidentradar.common.user.Role;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** Brute-force protection, the shared rate limiter, the session cookie and the API documentation. */
class SecurityHardeningTest extends IntegrationTest {

    @Autowired
    private RateLimiter limiter;

    private org.springframework.test.web.servlet.ResultActions attempt(String email, String password) throws Exception {
        return mvc.perform(
                post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(credentials(email, password)));
    }

    // --- login brute force ---------------------------------------------------------------------

    @Test
    void anAccountIsLockedAfterFiveFailedAttemptsEvenWithTheRightPassword() throws Exception {
        var user = createUser(Role.DEVELOPER);
        for (int i = 0; i < 5; i++) {
            attempt(user.getEmail(), "wrong-password-" + i).andExpect(status().isUnauthorized());
        }

        attempt(user.getEmail(), PASSWORD)
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.startsWith("Too many login attempts")));
    }

    @Test
    void unknownAccountsAreThrottledTheSameWaySoTheyCannotBeDistinguished() throws Exception {
        for (int i = 0; i < 5; i++) {
            attempt("nobody@example.com", "wrong-password").andExpect(status().isUnauthorized());
        }
        attempt("nobody@example.com", "wrong-password").andExpect(status().isTooManyRequests());
    }

    @Test
    void aSuccessfulLoginResetsTheFailureCount() throws Exception {
        var user = createUser(Role.DEVELOPER);
        for (int i = 0; i < 4; i++) {
            attempt(user.getEmail(), "wrong-password").andExpect(status().isUnauthorized());
        }
        attempt(user.getEmail(), PASSWORD).andExpect(status().isOk());

        for (int i = 0; i < 4; i++) {
            attempt(user.getEmail(), "wrong-password").andExpect(status().isUnauthorized());
        }
        attempt(user.getEmail(), PASSWORD).andExpect(status().isOk());
    }

    @Test
    void oneAddressCannotTryManyAccounts() throws Exception {
        for (int i = 0; i < 20; i++) {
            attempt("user" + i + "@example.com", "wrong-password").andExpect(status().isUnauthorized());
        }
        attempt("user99@example.com", "wrong-password").andExpect(status().isTooManyRequests());
    }

    // --- shared rate limiter -----------------------------------------------------------------

    @Test
    void theLimiterConsumesChecksAndResetsTokens() {
        var limit = new Limit(3, Duration.ofHours(1));

        assertThat(limiter.check("t:a", limit).allowed()).isTrue();
        for (int i = 0; i < 3; i++) {
            assertThat(limiter.tryAcquire("t:a", limit).allowed()).isTrue();
        }
        var denied = limiter.tryAcquire("t:a", limit);
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.retryAfterSeconds()).isBetween(1000L, 1200L); // one token every 20 min
        assertThat(limiter.check("t:a", limit).allowed()).isFalse();

        limiter.reset("t:a");
        assertThat(limiter.tryAcquire("t:a", limit).allowed()).isTrue();
    }

    @Test
    void concurrentRequestsNeverExceedTheLimit() throws Exception {
        var limit = new Limit(10, Duration.ofHours(1));
        var allowed = new AtomicInteger();
        var calls = new ArrayList<Callable<Void>>();
        for (int i = 0; i < 40; i++) {
            calls.add(() -> {
                if (limiter.tryAcquire("t:concurrent", limit).allowed()) {
                    allowed.incrementAndGet();
                }
                return null;
            });
        }
        try (var pool = Executors.newFixedThreadPool(8)) {
            for (var f : pool.invokeAll(calls)) {
                f.get();
            }
        }

        assertThat(allowed).hasValue(10);
    }

    // --- session cookie ------------------------------------------------------------------------

    private Cookie sessionCookie(String setCookie) {
        String value = setCookie.substring(SessionCookie.NAME.length() + 1, setCookie.indexOf(';'));
        return new Cookie(SessionCookie.NAME, value);
    }

    @Test
    void loginSetsAnHttpOnlyStrictCookieThatAuthenticatesTheBrowser() throws Exception {
        var user = createUser(Role.VIEWER);
        String setCookie = attempt(user.getEmail(), PASSWORD)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getHeader("Set-Cookie");

        assertThat(setCookie).startsWith(SessionCookie.NAME + "=").contains("HttpOnly", "SameSite=Strict", "Path=/api");
        mvc.perform(get("/api/auth/me").cookie(sessionCookie(setCookie)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value(user.getEmail()));
    }

    @Test
    void stateChangingRequestsWithTheCookieNeedTheAntiCsrfHeader() throws Exception {
        var user = createUser(Role.ADMIN);
        Cookie cookie = sessionCookie(
                attempt(user.getEmail(), PASSWORD).andReturn().getResponse().getHeader("Set-Cookie"));
        String body = "{\"name\": \"csrf-check\", \"environment\": \"STAGING\"}";

        // What a forged cross-site form or fetch would send: the cookie only.
        mvc.perform(post("/api/services")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/services")
                        .cookie(cookie)
                        .header(SessionCookie.CSRF_HEADER, SessionCookie.CSRF_VALUE)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void logoutClearsTheCookieAndAStaleCookieDoesNotBlockTheNextLogin() throws Exception {
        var user = createUser(Role.DEVELOPER);
        Cookie cookie = sessionCookie(
                attempt(user.getEmail(), PASSWORD).andReturn().getResponse().getHeader("Set-Cookie"));

        String cleared = mvc.perform(post("/api/auth/logout")
                        .cookie(cookie)
                        .header(SessionCookie.CSRF_HEADER, SessionCookie.CSRF_VALUE))
                .andExpect(status().isNoContent())
                .andReturn()
                .getResponse()
                .getHeader("Set-Cookie");
        assertThat(cleared).contains("Max-Age=0");

        mvc.perform(get("/api/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/login")
                        .cookie(cookie)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(credentials(user.getEmail(), PASSWORD)))
                .andExpect(status().isOk());
    }

    // --- documentation ---------------------------------------------------------------------------

    @Test
    void theOpenApiDescriptionIsPublishedWithBothCredentialTypes() throws Exception {
        mvc.perform(get("/api/docs/openapi.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("IncidentRadar API"))
                .andExpect(jsonPath("$.paths['/api/ingest/batch'].post.security[0].ingestionKey")
                        .exists())
                .andExpect(jsonPath("$.paths['/api/incidents/{id}/analysis']").exists())
                .andExpect(jsonPath("$.components.securitySchemes.userToken.scheme")
                        .value("bearer"));
    }

    @Test
    void aPasswordTooLongForBcryptIsRefusedInsteadOfFailing() throws Exception {
        String admin = login(createUser(Role.ADMIN));
        for (String password : java.util.List.of("a".repeat(73), "é".repeat(37))) {
            mvc.perform(post("/api/users")
                            .header(AUTHORIZATION, admin)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(
                                    "{\"email\": \"long@example.com\", \"fullName\": \"Long\", \"role\": \"VIEWER\", \"password\": \"%s\"}"
                                            .formatted(password)))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void theExampleSigningKeyIsRefusedOverHttps() {
        var example = new SecurityProperties.Jwt(
                "replace-with-a-random-string-of-at-least-32-characters", java.time.Duration.ofHours(1));
        assertThatThrownBy(() -> new SecurityProperties(example, null, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new SecurityProperties(example, null, false).cookieSecure()).isFalse();
    }
}
