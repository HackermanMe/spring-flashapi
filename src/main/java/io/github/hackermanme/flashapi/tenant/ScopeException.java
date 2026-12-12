package io.github.hackermanme.flashapi.tenant;

/** A write aimed outside the user's data scope. Answered with 403. */
public class ScopeException extends SecurityException {

    public ScopeException(String message) {
        super(message);
    }
}
