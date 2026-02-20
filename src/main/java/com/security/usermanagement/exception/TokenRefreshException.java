package com.security.usermanagement.exception;

public class TokenRefreshException extends RuntimeException {

    public TokenRefreshException(String token, String message) {
        super(String.format("Token [%s] failed: %s", token, message));
    }
}
