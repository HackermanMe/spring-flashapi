package io.github.hackermanme.flashapi.exception;

/** The current user tried to act on, or create, a resource owned by someone else (HTTP 403). */
public class OwnershipException extends RuntimeException {
    public OwnershipException(String message) {
        super(message);
    }
}
