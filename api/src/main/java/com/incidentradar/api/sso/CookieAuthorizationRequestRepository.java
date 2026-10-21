package com.incidentradar.api.sso;

import com.incidentradar.api.config.SecurityProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Optional;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.oauth2.client.web.AuthorizationRequestRepository;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.stereotype.Component;

/**
 * Keeps the pending SSO request (state, nonce, PKCE verifier) in a short-lived cookie instead of a server
 * session, so the API stays stateless and any instance can handle the provider's callback.
 *
 * <p>The cookie is encrypted and authenticated (AES-GCM, key derived from the JWT secret): it cannot be read,
 * forged or altered, and only a value this API wrote is ever deserialized, through a filter allowing the
 * OAuth2 request's own classes only. {@code SameSite=Lax}: the provider's redirect back is a top-level
 * navigation from another site, which a {@code Strict} cookie would not follow.
 */
@Component
class CookieAuthorizationRequestRepository implements AuthorizationRequestRepository<OAuth2AuthorizationRequest> {

    static final String NAME = "ir_oidc";
    private static final String PATH = "/api/auth/oidc";
    private static final Duration MAX_AGE = Duration.ofMinutes(10);
    private static final int IV_BYTES = 12;
    private static final ObjectInputFilter ALLOWED = ObjectInputFilter.Config.createFilter(
            "maxdepth=10;maxbytes=16384;org.springframework.security.oauth2.core.**;java.util.**;java.lang.**;!*");

    private final SecretKey key;
    private final boolean secure;
    private final SecureRandom random = new SecureRandom();

    CookieAuthorizationRequestRepository(SecurityProperties properties) {
        this.key = deriveKey(properties.jwt().secret());
        this.secure = properties.cookieSecure();
    }

    @Override
    public OAuth2AuthorizationRequest loadAuthorizationRequest(HttpServletRequest request) {
        return Optional.ofNullable(request.getCookies()).stream()
                .flatMap(Arrays::stream)
                .filter(c -> NAME.equals(c.getName()))
                .map(Cookie::getValue)
                .findFirst()
                .flatMap(this::decode)
                .orElse(null);
    }

    @Override
    public void saveAuthorizationRequest(
            OAuth2AuthorizationRequest authorizationRequest, HttpServletRequest request, HttpServletResponse response) {
        if (authorizationRequest == null) {
            clear(response);
            return;
        }
        response.addHeader(HttpHeaders.SET_COOKIE, cookie(encode(authorizationRequest), MAX_AGE));
    }

    @Override
    public OAuth2AuthorizationRequest removeAuthorizationRequest(
            HttpServletRequest request, HttpServletResponse response) {
        var stored = loadAuthorizationRequest(request);
        clear(response);
        return stored;
    }

    void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO));
    }

    private String cookie(String value, Duration maxAge) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Lax")
                .path(PATH)
                .maxAge(maxAge)
                .build()
                .toString();
    }

    String encode(OAuth2AuthorizationRequest authorizationRequest) {
        try {
            var bytes = new ByteArrayOutputStream();
            try (var out = new ObjectOutputStream(bytes)) {
                out.writeObject(authorizationRequest);
            }
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
            byte[] sealed = cipher.doFinal(bytes.toByteArray());
            return Base64.getUrlEncoder()
                    .withoutPadding()
                    .encodeToString(ByteBuffer.allocate(iv.length + sealed.length)
                            .put(iv)
                            .put(sealed)
                            .array());
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException("Cannot store the SSO request", e);
        }
    }

    Optional<OAuth2AuthorizationRequest> decode(String value) {
        try {
            byte[] all = Base64.getUrlDecoder().decode(value);
            if (all.length <= IV_BYTES) {
                return Optional.empty();
            }
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, all, 0, IV_BYTES));
            byte[] plain = cipher.doFinal(all, IV_BYTES, all.length - IV_BYTES); // fails if altered
            try (var in = new ObjectInputStream(new ByteArrayInputStream(plain))) {
                in.setObjectInputFilter(ALLOWED);
                return in.readObject() instanceof OAuth2AuthorizationRequest r ? Optional.of(r) : Optional.empty();
            }
        } catch (IllegalArgumentException | IOException | ClassNotFoundException | GeneralSecurityException e) {
            return Optional.empty(); // expired key, tampering, garbage: the sign-in simply fails
        }
    }

    private static SecretKey deriveKey(String jwtSecret) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(("incidentradar-oidc-request:" + jwtSecret).getBytes(StandardCharsets.UTF_8));
            return new SecretKeySpec(digest, "AES");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
