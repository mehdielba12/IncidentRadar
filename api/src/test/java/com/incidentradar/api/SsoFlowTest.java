package com.incidentradar.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.util.UriComponentsBuilder;

/** The SSO redirect to the identity provider, with Google configured (no network call: its endpoints are known). */
@TestPropertySource(
        properties = {
            "incidentradar.sso.public-url=https://radar.example.com",
            "incidentradar.sso.providers.google.client-id=test-client-id",
            "incidentradar.sso.providers.google.client-secret=test-secret"
        })
class SsoFlowTest extends IntegrationTest {

    @Test
    void theLoginPageListsTheConfiguredProviders() throws Exception {
        mvc.perform(get("/api/auth/options"))
                .andExpect(jsonPath("$.ssoProviders.length()").value(1))
                .andExpect(jsonPath("$.ssoProviders[0].id").value("google"))
                .andExpect(jsonPath("$.ssoProviders[0].name").value("Google"));
    }

    @Test
    void signInRedirectsToTheProviderWithStateNonceAndPkce() throws Exception {
        var response = mvc.perform(get("/api/auth/oidc/authorize/google"))
                .andExpect(status().isFound())
                .andReturn()
                .getResponse();

        var redirect =
                UriComponentsBuilder.fromUriString(response.getRedirectedUrl()).build();
        assertThat(redirect.getHost()).isEqualTo("accounts.google.com");
        var query = redirect.getQueryParams();
        assertThat(query.getFirst("client_id")).isEqualTo("test-client-id");
        assertThat(query.getFirst("response_type")).isEqualTo("code");
        assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
        assertThat(query.getFirst("code_challenge")).isNotBlank();
        assertThat(query.getFirst("state")).isNotBlank();
        assertThat(query.getFirst("nonce")).isNotBlank();
        assertThat(URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8))
                .isEqualTo("https://radar.example.com/api/auth/oidc/callback/google");

        // The pending request travels in an encrypted cookie, not in a server session.
        String setCookie = String.join("\n", response.getHeaders("Set-Cookie"));
        assertThat(setCookie).contains("ir_oidc=", "HttpOnly", "SameSite=Lax", "Path=/api/auth/oidc");
        assertThat(setCookie).doesNotContain(query.getFirst("state"));
        assertThat(response.getHeader("Set-Cookie")).doesNotContain("JSESSIONID");
    }

    @Test
    void anUnknownProviderIsNotFound() throws Exception {
        mvc.perform(get("/api/auth/oidc/authorize/github")).andExpect(status().isNotFound());
    }

    @Test
    void aCallbackWithoutTheMatchingRequestGoesBackToTheLoginPage() throws Exception {
        mvc.perform(get("/api/auth/oidc/callback/google?code=abc&state=forged")
                        .cookie(new Cookie("ir_oidc", "tampered-value")))
                .andExpect(status().isFound())
                .andExpect(result -> assertThat(result.getResponse().getRedirectedUrl())
                        .isEqualTo("https://radar.example.com/?sso_error=provider_error"));
    }
}
