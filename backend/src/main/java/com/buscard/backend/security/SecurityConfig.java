package com.buscard.backend.security;

import com.buscard.backend.service.AuditService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Bảo mật bearer token không trạng thái. Mọi thứ không được liệt kê đều dành cho ADMIN. Tài khoản hành khách chỉ vào
 * được {@code /api/portal/**}; tài khoản phải đổi mật khẩu chỉ gọi được các API "mọi tài khoản".
 */
@Configuration
public class SecurityConfig {

    private static final String ADMIN = "ADMIN";
    private static final String KIOSK = "KIOSK";
    private static final String TERMINAL = "TERMINAL";
    private static final String PASSENGER = "PASSENGER";
    /** Mọi vai trò nhân viên; không gồm hành khách. */
    private static final String[] STAFF = {ADMIN, KIOSK, TERMINAL};

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, AuthService authService, AuditService audit,
                                            ObjectMapper json) throws Exception {
        http
                // Không dùng cookie, nên yêu cầu liên trang không có gì để lợi dụng.
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .headers(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new BearerTokenFilter(authService), UsernamePasswordAuthenticationFilter.class)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((req, resp, ex) ->
                                writeError(json, resp, 401, "Chưa đăng nhập hoặc phiên đã hết hạn"))
                        .accessDeniedHandler((req, resp, ex) -> {
                            audit.record("ACCESS_DENIED", req.getMethod() + " " + req.getRequestURI(), null, false);
                            writeError(json, resp, 403, CurrentUser.get().mustChangePassword()
                                    ? "Cần đổi mật khẩu trước khi tiếp tục"
                                    : "Không đủ quyền thực hiện thao tác này");
                        }))
                .authorizeHttpRequests(a -> a
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login").permitAll()
                        // mọi tài khoản, kể cả khi đang bắt buộc đổi mật khẩu
                        .requestMatchers(HttpMethod.POST, "/api/auth/logout", "/api/auth/change-password")
                        .authenticated()
                        .requestMatchers(HttpMethod.GET, "/api/auth/me").authenticated()

                        .requestMatchers("/api/portal/**").hasRole(PASSENGER)

                        // KIOSK chỉ truy cập từng hành khách một, với phiên chủ thẻ do các controller kiểm tra
                        .requestMatchers(HttpMethod.GET, "/api/passengers/*", "/api/passengers/*/photo")
                        .hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.PUT, "/api/passengers/*", "/api/passengers/*/photo")
                        .hasAnyRole(ADMIN, KIOSK)

                        .requestMatchers(HttpMethod.GET, "/api/cards/*", "/api/cards/*/challenge").hasAnyRole(STAFF)
                        .requestMatchers(HttpMethod.PUT, "/api/cards/*/sync").hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.POST, "/api/cards/*/holder-session").hasAnyRole(ADMIN, KIOSK)
                        // tài khoản hành khách: tạo / đặt lại mật khẩu tại quầy, cần phiên chủ thẻ (controller kiểm tra)
                        .requestMatchers("/api/cards/*/portal-account", "/api/cards/*/portal-account/reset-password")
                        .hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.POST, "/api/cards/*/fraud-report").hasAnyRole(STAFF)

                        .requestMatchers(HttpMethod.GET, "/api/blacklist").hasAnyRole(STAFF)

                        .requestMatchers(HttpMethod.GET, "/api/issuer/public-key").hasAnyRole(ADMIN, KIOSK)
                        // quy tắc theo từng lệnh do IssuerService áp dụng
                        .requestMatchers(HttpMethod.POST, "/api/issuer/sign").hasAnyRole(STAFF)

                        .requestMatchers(HttpMethod.POST, "/api/transactions").hasAnyRole(STAFF)
                        .requestMatchers(HttpMethod.GET, "/api/transactions/card/*").hasAnyRole(ADMIN, KIOSK)

                        .requestMatchers(HttpMethod.GET, "/api/trips").hasAnyRole(ADMIN, KIOSK)
                        .requestMatchers(HttpMethod.GET, "/api/routes", "/api/fares/quote", "/api/passes/pricing")
                        .hasAnyRole(STAFF)

                        .anyRequest().hasRole(ADMIN));
        return http.build();
    }

    private static void writeError(ObjectMapper json, HttpServletResponse resp, int status, String message)
            throws IOException {
        resp.setStatus(status);
        resp.setContentType(MediaType.APPLICATION_JSON_VALUE);
        resp.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(resp.getOutputStream(), Map.of("error", message));
    }
}
