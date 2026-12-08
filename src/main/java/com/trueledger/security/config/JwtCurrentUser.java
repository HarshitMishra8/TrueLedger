package com.trueledger.security.config;

import java.util.UUID;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import com.trueledger.common.user.Actor;
import com.trueledger.common.user.CurrentUser;
import com.trueledger.common.user.Role;

/**
 * The current request's actor, from the validated JWT: subject = user id, roles[0] = role.
 *
 * <p>Trusts the token's role instead of re-reading the database on every request (that is what
 * makes JWTs stateless). Consequence: a role change takes effect when the token expires (15 min).
 */
@Component
public class JwtCurrentUser implements CurrentUser {

    @Override
    public Actor get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken token)) {
            throw new IllegalStateException("No authenticated user for this request");
        }
        UUID userId = UUID.fromString(token.getToken().getSubject());
        Role role = Role.valueOf(token.getToken().getClaimAsStringList(SecurityConfig.ROLES_CLAIM).getFirst());
        return new Actor(userId, role);
    }
}
