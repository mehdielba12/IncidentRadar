package com.incidentradar.api.auth;

import com.incidentradar.api.ratelimit.RateLimiter;
import com.incidentradar.api.ratelimit.RateLimiter.Limit;
import java.time.Duration;
import java.util.Locale;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Brute-force protection of the login endpoint, shared by every API instance:
 *
 * <ul>
 *   <li>per account: 5 failed attempts, then one more every 3 minutes (a success resets the count);
 *   <li>per client address: 20 attempts per minute, whatever the account (password spraying).
 * </ul>
 *
 * <p>The account check happens before the password is verified, so a locked account cannot be probed,
 * and it applies to unknown emails too, so the answer does not reveal which accounts exist.
 */
@Component
class LoginThrottle {

    static final Limit PER_ACCOUNT = new Limit(5, Duration.ofMinutes(15));
    static final Limit PER_ADDRESS = new Limit(20, Duration.ofMinutes(1));

    private final RateLimiter limiter;

    LoginThrottle(RateLimiter limiter) {
        this.limiter = limiter;
    }

    void beforeAttempt(String email, String clientAddress) {
        var address = limiter.tryAcquire("login:addr:" + clientAddress, PER_ADDRESS);
        if (!address.allowed()) {
            throw tooMany(address.retryAfterSeconds());
        }
        var account = limiter.check(accountKey(email), PER_ACCOUNT);
        if (!account.allowed()) {
            throw tooMany(account.retryAfterSeconds());
        }
    }

    void failed(String email) {
        limiter.tryAcquire(accountKey(email), PER_ACCOUNT);
    }

    void succeeded(String email) {
        limiter.reset(accountKey(email));
    }

    private static String accountKey(String email) {
        return "login:acct:" + email.toLowerCase(Locale.ROOT);
    }

    private static ResponseStatusException tooMany(long retryAfterSeconds) {
        return new ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS,
                "Too many login attempts. Try again in " + Math.max(1, (retryAfterSeconds + 59) / 60) + " min") {
            @Override
            public HttpHeaders getHeaders() {
                var headers = new HttpHeaders();
                headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds));
                return headers;
            }
        };
    }
}
