package com.incidentradar.api.auth;

import com.incidentradar.common.user.UserRepository;
import java.util.List;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.stereotype.Component;

/**
 * Turns a validated JWT into an authentication, after checking against the database
 * that the account is still active and that the token has not been revoked.
 *
 * <p>The role is read from the database rather than from the token, so a role change
 * applies immediately.
 */
@Component
public class TokenVersionAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    private final UserRepository users;

    public TokenVersionAuthenticationConverter(UserRepository users) {
        this.users = users;
    }

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        long userId = Long.parseLong(jwt.getSubject());
        Number tokenVersion = jwt.getClaim(JwtService.VERSION_CLAIM);

        var user = users.findById(userId)
                .filter(u -> u.isActive() && tokenVersion != null && u.getTokenVersion() == tokenVersion.intValue())
                .orElseThrow(() -> new InvalidBearerTokenException("Token revoked or account disabled"));

        var principal = new AuthenticatedUser(user.getId(), user.getOrganizationId(), user.getEmail(), user.getRole());
        var authorities =
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()));
        return UsernamePasswordAuthenticationToken.authenticated(principal, jwt, authorities);
    }
}
