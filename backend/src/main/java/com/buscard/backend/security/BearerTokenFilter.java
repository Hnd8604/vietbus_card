package com.buscard.backend.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Chuyển {@code Authorization: Bearer <token>} thành một {@link CurrentUser} đã xác thực. */
class BearerTokenFilter extends OncePerRequestFilter {

    private final AuthService authService;

    BearerTokenFilter(AuthService authService) {
        this.authService = authService;
    }

    static String bearerToken(HttpServletRequest request) {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        return header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7).trim() : null;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = bearerToken(request);
        if (token != null && !token.isEmpty()) {
            authService.authenticate(token).ifPresent(user -> {
                SecurityContext context = SecurityContextHolder.createEmptyContext();
                // Phải đổi mật khẩu: đã xác thực nhưng chưa có vai trò, nên chỉ gọi được các API "mọi tài khoản".
                List<SimpleGrantedAuthority> roles = user.mustChangePassword() ? List.of()
                        : List.of(new SimpleGrantedAuthority("ROLE_" + user.role().name()));
                context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, roles));
                SecurityContextHolder.setContext(context);
            });
        }
        chain.doFilter(request, response);
    }
}
