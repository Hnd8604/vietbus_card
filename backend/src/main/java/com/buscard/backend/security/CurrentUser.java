package com.buscard.backend.security;

import com.buscard.backend.domain.Role;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Người vận hành đứng sau yêu cầu hiện tại. {@code role} là null với công việc nội bộ (lúc khởi động). */
public record CurrentUser(String username, Role role) {

    private static final CurrentUser SYSTEM = new CurrentUser("system", null);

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
