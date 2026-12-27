package com.meetmind.meetmind_backend.common;

import com.meetmind.meetmind_backend.auth.UserPrincipal;
import com.meetmind.meetmind_backend.user.User;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.server.ResponseStatusException;

public final class SecurityUtils {

    private SecurityUtils() {}

    public static User extractUser(Authentication authentication) {
        if (authentication == null || authentication.getPrincipal() == null) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unauthenticated user");
        }
        if (authentication.getPrincipal() instanceof User user) {
            return user;
        }
        if (authentication.getPrincipal() instanceof UserPrincipal up) {
            return up.getUser();
        }
        if (authentication.getPrincipal() instanceof org.springframework.security.core.userdetails.UserDetails) {
            // A plain UserDetails carries no account id. JwtAuthenticationFilter always installs the
            // User entity as the principal, so this branch means nothing usable identified the caller.
            // Never fall back to a shared id here: it would serve one account's data to whoever
            // happened to authenticate through the other mechanism.
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Authenticated principal does not map to a user account");
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid user authentication");
    }

    public static Long extractUserId(Authentication authentication) {
        return extractUser(authentication).getId();
    }
}
