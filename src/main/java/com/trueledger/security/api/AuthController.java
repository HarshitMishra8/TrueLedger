package com.trueledger.security.api;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.trueledger.common.user.Role;
import com.trueledger.security.domain.User;
import com.trueledger.security.service.AuthService;
import com.trueledger.security.service.TokenService.IssuedToken;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Public endpoints: create a customer login, and exchange email + password for an access token. */
@RestController
public class AuthController {

    private final AuthService auth;

    public AuthController(AuthService auth) {
        this.auth = auth;
    }

    public record RegisterRequest(
            @NotBlank(message = "is required") @Email(message = "must be a valid email address")
            @Size(max = 320, message = "must be at most 320 characters") String email,
            @NotBlank(message = "is required")
            @Size(min = 12, max = 72, message = "must be between 12 and 72 characters") String password) {
    }

    public record LoginRequest(
            @NotBlank(message = "is required") @Size(max = 320, message = "must be at most 320 characters") String email,
            @NotBlank(message = "is required") @Size(max = 72, message = "must be at most 72 characters") String password) {
    }

    public record UserResponse(UUID id, String email, Role role, Instant createdAt) {
    }

    /** OAuth2-style token response. */
    public record TokenResponse(String accessToken, String tokenType, long expiresIn) {
    }

    @PostMapping("/api/v1/auth/register")
    public ResponseEntity<UserResponse> register(@Valid @RequestBody RegisterRequest request) {
        User user = auth.register(request.email(), request.password());
        // 201 without Location: there is no GET /users/{id} in v1.
        return ResponseEntity.status(HttpStatus.CREATED).body(new UserResponse(user.getId(), user.getEmail(), user.getRole(), user.getCreatedAt()));
    }

    @PostMapping("/api/v1/auth/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        IssuedToken token = auth.login(request.email(), request.password());
        return new TokenResponse(token.value(), "Bearer", token.lifetime().toSeconds());
    }
}
