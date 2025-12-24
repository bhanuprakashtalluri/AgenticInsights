package org.example.util;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;

public final class RoleUtils {
    private RoleUtils() {}

    public static String getRole(Authentication auth) {
        if (auth == null || auth.getAuthorities() == null) return "";
        return auth.getAuthorities().stream()
                .findFirst()
                .map(GrantedAuthority::getAuthority)
                .orElse("");
    }

    public static boolean isAdmin(Authentication auth) {
        String r = getRole(auth);
        return r != null && r.toUpperCase().contains("ADMIN");
    }

    public static boolean isManager(Authentication auth) {
        String r = getRole(auth);
        return r != null && r.toUpperCase().contains("MANAGER");
    }

    public static boolean isTeamlead(Authentication auth) {
        String r = getRole(auth);
        return r != null && r.toUpperCase().contains("TEAMLEAD");
    }

    public static boolean isEmployee(Authentication auth) {
        String r = getRole(auth);
        return r != null && r.toUpperCase().contains("EMPLOYEE");
    }
}

