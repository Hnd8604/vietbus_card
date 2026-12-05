package com.buscard.backend.security;

import com.buscard.backend.domain.Role;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Tài khoản đứng sau yêu cầu hiện tại. {@code role} là null với công việc nội bộ (lúc khởi động).
 * {@code routeId} chỉ có với máy quẹt được gán tuyến, {@code passengerId} chỉ có với tài khoản hành khách.
 */
public record CurrentUser(String username, Role role, boolean mustChangePassword, Integer routeId,
                          Long passengerId) {

    private static final CurrentUser SYSTEM = new CurrentUser("system", null);

    public CurrentUser(String username, Role role) {
        this(username, role, false, null, null);
    }

    public static CurrentUser get() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getPrincipal() instanceof CurrentUser user ? user : SYSTEM;
    }

    public boolean is(Role expected) {
        return role == expected;
    }

    public String roleName() {
        return role == null ? "SYSTEM" : role.name();
    }
}
