package io.github.hackermanme.flashapi.controller;

import io.github.hackermanme.flashapi.audit.AuditChain;
import io.github.hackermanme.flashapi.exception.ErrorCode;
import io.github.hackermanme.flashapi.exception.FlashApiException;
import io.github.hackermanme.flashapi.security.SecurityEvaluator;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

/** Checks the seals of the audit table. It covers every tenant, so it is for administrators. */
public final class AuditEndpoint {

    private final AuditChain chain;
    private final SecurityEvaluator securityEvaluator;
    private final String permission;

    public AuditEndpoint(AuditChain chain, SecurityEvaluator securityEvaluator, String permission) {
        this.chain = chain;
        this.securityEvaluator = securityEvaluator;
        this.permission = permission;
    }

    public ResponseEntity<AuditChain.Report> verify() {
        return switch (securityEvaluator.evaluateRoles(permission)) {
            case UNAUTHENTICATED -> throw new FlashApiException(ErrorCode.AUTHENTICATION_REQUIRED);
            case FORBIDDEN -> throw new FlashApiException(ErrorCode.ACCESS_DENIED);
            case ALLOWED -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(chain.verify());
        };
    }
}
