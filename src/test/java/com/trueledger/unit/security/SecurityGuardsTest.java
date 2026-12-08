package com.trueledger.unit.security;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.security.core.context.SecurityContextHolder;

import com.trueledger.security.config.JwtCurrentUser;
import com.trueledger.security.repository.UserRepository;
import com.trueledger.security.service.AdminBootstrap;
import com.trueledger.security.service.AuthService;

class SecurityGuardsTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void noAuthenticatedUserIsAProgrammingErrorNotAnAnonymousActor() {
        // Fails closed: an endpoint that forgot to require auth crashes instead of running unattributed.
        assertThatThrownBy(() -> new JwtCurrentUser().get()).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void adminBootstrapIsANoOpWithoutConfiguration() {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);

        new AdminBootstrap(auth, users, "", "").run(new DefaultApplicationArguments());
        new AdminBootstrap(auth, users, "admin@example.com", "").run(new DefaultApplicationArguments());

        verifyNoInteractions(auth, users);
    }

    @Test
    void weakAdminPasswordStopsStartup() {
        AuthService auth = mock(AuthService.class);
        UserRepository users = mock(UserRepository.class);

        assertThatThrownBy(() -> new AdminBootstrap(auth, users, "admin@example.com", "short").run(new DefaultApplicationArguments()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("12");
        verifyNoInteractions(auth, users);
    }
}
