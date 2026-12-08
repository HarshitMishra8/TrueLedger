package com.trueledger.security.service;

import com.trueledger.common.error.ApiException;
import com.trueledger.common.error.ErrorCode;

/** Errors of registration and login. */
public final class AuthExceptions {

    private AuthExceptions() {
    }

    /** Same response for unknown email and wrong password: no hint which one was wrong. */
    public static class InvalidCredentials extends ApiException {
        public InvalidCredentials() {
            super(ErrorCode.INVALID_CREDENTIALS, "Email or password is incorrect");
        }
    }

    public static class EmailAlreadyRegistered extends ApiException {
        public EmailAlreadyRegistered() {
            super(ErrorCode.EMAIL_ALREADY_REGISTERED, "An account with this email already exists");
        }
    }

    /** BCrypt only uses the first 72 bytes; Spring Security 7 rejects longer input (verified). */
    public static class PasswordTooLong extends ApiException {
        public PasswordTooLong() {
            super(ErrorCode.VALIDATION_FAILED, "Password must be at most 72 bytes in UTF-8");
        }
    }
}
