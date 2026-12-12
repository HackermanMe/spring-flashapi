package io.github.hackermanme.flashapi.security;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

public class SpringSecurityEvaluator extends SecurityEvaluator {

    @Override
    protected Object getCurrentPrincipal() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        if (auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        if (auth.getPrincipal() instanceof String s && "anonymousUser".equals(s)) {
            return null;
        }
        return auth.getPrincipal();
    }

    @Override
    protected String getCurrentPrincipalName() {
        // anonymous visitors have a name too, the same for all of them
        if (getCurrentPrincipal() == null) return null;
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    @Override
    public Runnable asCurrentUser(Runnable task) {
        return new DelegatingSecurityContextRunnable(task, SecurityContextHolder.getContext());
    }

    @Override
    protected Object resolvePrincipalViaResolver(FlashPrincipalResolver resolver) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        if (auth instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return resolver.resolve(auth);
    }

    @Override
    protected Collection<String> getCurrentAuthorities() {
        return permissionsOf(SecurityContextHolder.getContext().getAuthentication());
    }

    @Override
    protected Collection<String> authoritiesOf(java.security.Principal principal) {
        if (!(principal instanceof Authentication auth)) {
            return Set.of();
        }
        return auth.getAuthorities().stream()
                .map(ga -> ga.getAuthority())
                .collect(Collectors.toUnmodifiableSet());
    }
}
