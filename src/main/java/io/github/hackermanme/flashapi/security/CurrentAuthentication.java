package io.github.hackermanme.flashapi.security;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.util.ClassUtils;

/** Reads Spring Security, which is optional, without reflection: a failure must never pass for an anonymous user. */
public final class CurrentAuthentication {

    private static final boolean SECURITY = ClassUtils.isPresent(
            "org.springframework.security.core.context.SecurityContextHolder",
            CurrentAuthentication.class.getClassLoader());

    private CurrentAuthentication() {
    }

    public static boolean isSecurityPresent() {
        return SECURITY;
    }

    /** Null without Spring Security and for anonymous visitors. */
    public static Authentication get() {
        return SECURITY ? Security.authentication() : null;
    }

    /** Null without Spring Security and for anonymous visitors. */
    public static String name() {
        return SECURITY ? Security.name() : null;
    }

    public static boolean hasRole(String role) {
        return SECURITY && Security.hasRole(role);
    }

    public static String bcrypt(String raw) {
        return Security.bcrypt(raw);
    }

    /** Apart: only loaded when Spring Security is there. */
    private static final class Security {

        static Authentication authentication() {
            Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
            boolean known = authentication != null && authentication.isAuthenticated()
                    && !(authentication instanceof AnonymousAuthenticationToken)
                    && !"anonymousUser".equals(authentication.getPrincipal());
            return known ? authentication : null;
        }

        static String name() {
            Authentication authentication = authentication();
            return authentication == null ? null : authentication.getName();
        }

        static boolean hasRole(String role) {
            Authentication authentication = authentication();
            return authentication != null && authentication.getAuthorities().stream()
                    .anyMatch(granted -> ("ROLE_" + role).equals(granted.getAuthority())
                            || role.equals(granted.getAuthority()));
        }

        static String bcrypt(String raw) {
            return new BCryptPasswordEncoder().encode(raw);
        }
    }
}
